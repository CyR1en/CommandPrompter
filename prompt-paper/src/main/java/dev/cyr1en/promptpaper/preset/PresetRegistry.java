package dev.cyr1en.promptpaper.preset;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.MalformedJsonException;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * In-memory cache for the prompt and post-command definitions loaded from {@code presets.json}.
 *
 * <p>The registry is the <i>single source of truth</i> for preset lookups at runtime: {@code
 * <@id>}, {@code <!@id>}, and {@code <#@id>} tag resolution all go through the active {@link
 * PresetSnapshot}. It is loaded once during plugin enable, refreshed in place by {@link #reload()},
 * and safe to query concurrently from any thread.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Preset definitions across all four categories (prompts, post commands, approval gates,
 * conditional post commands) are loaded and validated locally and atomically published via a single
 * {@code volatile PresetSnapshot} reference. Readers always see a consistent generation, and a
 * failed reload leaves the previous snapshot intact.
 *
 * <h2>Disk layout & limits</h2>
 *
 * <p>The file is {@code <plugin.getDataFolder()>/presets.json}. Maximum allowed file size is 1 MiB,
 * and each category permits at most 256 definitions. Duplicate IDs within a category and cross-kind
 * ID collisions across categories are strictly rejected.
 */
public class PresetRegistry {

  /** Name of the JSON file on disk and as a bundled resource. */
  public static final String FILE_NAME = "presets.json";

  /** Maximum allowed file size in bytes (1 MiB) before parsing. */
  public static final long MAX_FILE_SIZE_BYTES = 1024 * 1024;

  /** Maximum allowed definitions per array/kind. */
  public static final int MAX_ENTRIES_PER_KIND = 256;

  private static final java.util.logging.Logger LOGGER =
      java.util.logging.Logger.getLogger(PresetRegistry.class.getName());

  private final JavaPlugin plugin;
  private final java.util.function.Supplier<InputStream> defaultResource;
  private final java.util.function.Supplier<TemplateSyntax> syntaxSupplier;
  private final File promptsFile;
  private volatile PresetSnapshot snapshot = PresetSnapshot.empty();

  /**
   * Builds a registry that reads from {@code <plugin.getDataFolder()>/presets.json} and uses {@link
   * PresetGson#presetGson()} for parsing.
   */
  public PresetRegistry(JavaPlugin plugin) {
    this(
        plugin,
        () -> {
          if (plugin instanceof CommandPrompter cp
              && cp.getConfigLoader() != null
              && cp.getConfigLoader().getConfig() != null) {
            return cp.getConfigLoader().getConfig().templateSyntax();
          }
          return TemplateSyntax.DEFAULT;
        });
  }

  public PresetRegistry(
      JavaPlugin plugin, java.util.function.Supplier<TemplateSyntax> syntaxSupplier) {
    this.plugin = plugin;
    this.defaultResource = null;
    this.syntaxSupplier = syntaxSupplier != null ? syntaxSupplier : () -> TemplateSyntax.DEFAULT;
    this.promptsFile = new File(plugin.getDataFolder(), FILE_NAME);
  }

  /**
   * Convenience constructor for tests and non-Bukkit embedding: lets the caller specify the file
   * path and the default-resource supplier directly.
   *
   * @param promptsFile the on-disk JSON file
   * @param defaultResource supplier for the bundled default (may return {@code null} to skip
   *     extraction when the file is missing)
   */
  public PresetRegistry(
      File promptsFile, java.util.function.Supplier<InputStream> defaultResource) {
    this(promptsFile, defaultResource, () -> TemplateSyntax.DEFAULT);
  }

  public PresetRegistry(
      File promptsFile,
      java.util.function.Supplier<InputStream> defaultResource,
      java.util.function.Supplier<TemplateSyntax> syntaxSupplier) {
    this.plugin = null;
    this.defaultResource = defaultResource;
    this.syntaxSupplier = syntaxSupplier != null ? syntaxSupplier : () -> TemplateSyntax.DEFAULT;
    this.promptsFile = promptsFile;
  }

  /**
   * Loads (or reloads) the registry from disk atomically.
   *
   * <p>Steps:
   *
   * <ol>
   *   <li>If missing, extract the bundled default resource if available.
   *   <li>Enforce file size bounds (&lt;= 1 MiB) without unbounded memory reads.
   *   <li>Parse the JSON document and validate all four categories: prompts, post_commands,
   *       approval_gates, and conditional_post_commands.
   *   <li>Enforce category limits (&lt;= 256 entries each), validate non-blank IDs, and reject both
   *       duplicate IDs and cross-kind ID collisions.
   *   <li>Atomically swap in a new {@link PresetSnapshot} reference.
   * </ol>
   *
   * @throws PresetLoadException if the file cannot be read, parsed, or validated. The previous
   *     snapshot is left untouched.
   */
  @SuppressWarnings("null")
  public synchronized void reload() {
    publishReload(prepareReload());
  }

  /** Parses and validates the on-disk registry without changing the active snapshot. */
  public PresetSnapshot prepareReload() {
    return prepareReload(syntaxSupplier.get());
  }

  /**
   * Parses and validates the on-disk registry using the supplied staged template syntax without
   * changing the active snapshot.
   */
  @SuppressWarnings("null")
  public synchronized PresetSnapshot prepareReload(TemplateSyntax syntax) {
    try {
      ensureFileExists();
      byte[] bytes;
      try (var in = Files.newInputStream(promptsFile.toPath())) {
        bytes = in.readNBytes((int) MAX_FILE_SIZE_BYTES + 1);
      }
      if (bytes.length > MAX_FILE_SIZE_BYTES) {
        throw new PresetLoadException(
            "File '"
                + sourcePath()
                + "' exceeds maximum allowed size of 1 MiB ("
                + MAX_FILE_SIZE_BYTES
                + " bytes)",
            null);
      }

      var prepared = parseDocument(bytes, syntax);
      try {
        checkJsonText(new String(bytes, StandardCharsets.UTF_8), Strictness.LENIENT);
      } catch (IllegalArgumentException duplicate) {
        warn(
            "presets.json: "
                + duplicate.getMessage()
                + "; only the last copy is used. In-game preset edits are refused until it is"
                + " removed.");
      } catch (IOException ignored) {
        // Not reachable for JSON that parseDocument accepted.
      }
      warnUnusableIds(prepared);
      warnIgnoredDialogSettings(prepared);
      return prepared;
    } catch (PresetLoadException e) {
      throw e;
    } catch (IOException | JsonParseException | IllegalArgumentException | NullPointerException e) {
      throw new PresetLoadException(
          "Failed to load presets from '" + sourcePath() + "': " + safeMessage(e), e);
    } catch (RuntimeException e) {
      throw new PresetLoadException(
          "Failed to load presets from '" + sourcePath() + "': " + safeMessage(e), e);
    }
  }

  private PresetSnapshot parseDocument(byte[] bytes, TemplateSyntax syntax) {
    String content = new String(bytes, StandardCharsets.UTF_8).trim();
    if (content.isEmpty()) {
      return new PresetSnapshot(
          Map.of(), Map.of(), Map.of(), Map.of(), this.snapshot.generation() + 1);
    }

    var document = JsonParser.parseString(content);
    if (document == null || document.isJsonNull()) {
      return new PresetSnapshot(
          Map.of(), Map.of(), Map.of(), Map.of(), this.snapshot.generation() + 1);
    }

    if (!document.isJsonObject()) {
      throw malformed(
          "document", "<root>", "root", new IllegalArgumentException("expected a JSON object"));
    }

    var root = document.getAsJsonObject();
    Map<String, String> seenIds = new LinkedHashMap<>();
    TemplateSyntax effectiveSyntax = syntax != null ? syntax : TemplateSyntax.DEFAULT;
    Gson gson = PresetGson.presetGson(effectiveSyntax);

    var newPrompts =
        loadDefinitions(
            gson,
            root,
            "prompts",
            "prompt",
            PromptDefinition.class,
            PromptDefinition::id,
            seenIds,
            effectiveSyntax);
    var newPostCommands =
        loadDefinitions(
            gson,
            root,
            "post_commands",
            "post-command",
            PostCommand.class,
            PostCommand::id,
            seenIds,
            effectiveSyntax);
    var newApprovalGates =
        loadDefinitions(
            gson,
            root,
            "approval_gates",
            "approval gate",
            ApprovalGateDefinition.class,
            ApprovalGateDefinition::id,
            seenIds,
            effectiveSyntax);
    var newConditionalPostCommands =
        loadDefinitions(
            gson,
            root,
            "conditional_post_commands",
            "conditional post-command",
            ConditionalPostCommandDefinition.class,
            ConditionalPostCommandDefinition::id,
            seenIds,
            effectiveSyntax);

    long nextGeneration = this.snapshot.generation() + 1;
    return new PresetSnapshot(
        newPrompts, newPostCommands, newApprovalGates, newConditionalPostCommands, nextGeneration);
  }

  /** Atomically publishes a snapshot returned by {@link #prepareReload()}. */
  public synchronized void publishReload(PresetSnapshot prepared) {
    if (prepared == null) throw new IllegalArgumentException("prepared snapshot must not be null");
    if (prepared.generation() != snapshot.generation() + 1) {
      throw new IllegalStateException(
          "Presets changed while reload was being prepared; retry reload");
    }
    this.snapshot = prepared;
  }

  public enum Edit {
    ADD,
    UPDATE,
    REMOVE
  }

  public static final class EditConflict extends IllegalStateException {
    public EditConflict() {
      super("presets.json changed during the edit; retry the command");
    }
  }

  /** Serializes edits with reloads and publishes only after the validated file is replaced. */
  public synchronized void editPrompt(Edit edit, String id, JsonObject definition) {
    if (id == null || id.isBlank())
      throw new IllegalArgumentException("Preset ID must not be blank");
    if (edit != Edit.REMOVE && (definition == null || !id.equals(readId(definition)))) {
      throw new IllegalArgumentException("Preset definition must have the requested ID");
    }
    try {
      ensureFileExists();
      byte[] original;
      try (var in = Files.newInputStream(promptsFile.toPath())) {
        original = in.readNBytes((int) MAX_FILE_SIZE_BYTES + 1);
      }
      if (original.length > MAX_FILE_SIZE_BYTES)
        throw new IllegalArgumentException("Presets exceed 1 MiB");
      var syntax = syntaxSupplier.get();
      var current = parseDocument(original, syntax);
      boolean exists = current.getPrompt(id).isPresent();
      boolean otherKind =
          current.getPostCommand(id).isPresent()
              || current.getApprovalGate(id).isPresent()
              || current.getConditionalPostCommand(id).isPresent();
      if (otherKind)
        throw new IllegalArgumentException("ID belongs to another preset category: " + id);
      if (edit == Edit.ADD && exists)
        throw new IllegalArgumentException("Prompt preset already exists: " + id);
      if (edit != Edit.ADD && !exists)
        throw new IllegalArgumentException("Prompt preset does not exist: " + id);
      var text = new String(original, StandardCharsets.UTF_8).trim();
      if (!text.isEmpty()) {
        // The edit rewrites the whole file, so refuse content the rewrite would silently lose.
        try {
          checkJsonText(text, Strictness.STRICT);
        } catch (IOException | IllegalArgumentException e) {
          throw new IllegalStateException(
              "presets.json contains comments, duplicate keys or other non-standard JSON that an"
                  + " in-game edit would lose ("
                  + e.getMessage()
                  + "); edit the file directly or remove them first",
              e);
        }
      }
      var document = text.isEmpty() ? new JsonObject() : JsonParser.parseString(text);
      var root = document.isJsonNull() ? new JsonObject() : document.getAsJsonObject();
      var prompts = readArray(root, "prompts");
      if (prompts == null) {
        prompts = new JsonArray();
        root.add("prompts", prompts);
      }
      if (exists) {
        for (int i = 0; i < prompts.size(); i++) {
          if (id.equals(readId(prompts.get(i)))) {
            if (edit == Edit.REMOVE) prompts.remove(i);
            else prompts.set(i, definition.deepCopy());
            break;
          }
        }
      } else prompts.add(definition.deepCopy());
      var bytes =
          (new com.google.gson.GsonBuilder()
                      .setPrettyPrinting()
                      .disableHtmlEscaping()
                      .create()
                      .toJson(root)
                  + "\n")
              .getBytes(StandardCharsets.UTF_8);
      if (bytes.length > MAX_FILE_SIZE_BYTES)
        throw new IllegalArgumentException("Presets would exceed 1 MiB");
      var prepared = parseDocument(bytes, syntax);
      // Write through a symlinked presets.json to the file it shares, keep its permissions, and
      // force the data to disk before the rename.
      replaceDocument(
          promptsFile.toPath().toRealPath(), original, bytes, prepared, Replacement::apply);
    } catch (IOException | JsonParseException e) {
      throw new PresetLoadException("Unable to save presets: " + safeMessage(e), e);
    }
  }

  /** Validates Studio input with exactly the syntax and adapters used at reload time. */
  synchronized PresetSnapshot prepareEdit(byte[] bytes) {
    return parseDocument(bytes, syntaxSupplier.get());
  }

  /** Resolve references against the same live configuration used by in-game preset edits. */
  synchronized void validateEditReferences(PresetSnapshot next) {
    if (!(plugin instanceof CommandPrompter cp)) return;
    var validators = cp.getConfigLoader().snapshot().validators();
    var catalog = cp.getItemCatalogRegistry().getSnapshot();
    var checked = new HashSet<String>();
    for (var prompt : next.prompts().values()) {
      if (prompt.equals(snapshot.prompts().get(prompt.id()))) continue;
      for (var alias : prompt.validatorAliases()) {
        if (checked.add(alias) && !validators.has(alias)) {
          throw new IllegalArgumentException(
              "Unknown validator '"
                  + alias
                  + "' on preset '"
                  + prompt.id()
                  + "'. Check Input-Validation on the server.");
        }
      }
      if (prompt instanceof ItemPrompt item
          && item.source() == dev.cyr1en.promptcore.ItemSource.CATALOG
          && !catalog.hasCategory(item.category())) {
        throw new IllegalArgumentException(
            "Unknown item catalog '" + item.category() + "' on preset '" + item.id() + "'.");
      }
    }
  }

  @FunctionalInterface
  interface Replacement {
    void apply() throws IOException;
  }

  @FunctionalInterface
  interface Publication {
    void publish(Replacement replacement) throws IOException;
  }

  /** Both editors share the same final compare, atomic move and snapshot publication. */
  synchronized void replaceDocument(
      java.nio.file.Path target,
      byte[] original,
      byte[] bytes,
      PresetSnapshot prepared,
      Publication publication)
      throws IOException {
    if (prepared.generation() != snapshot.generation() + 1) {
      throw new EditConflict();
    }
    java.nio.file.Path temporary = null;
    try {
      temporary = Files.createTempFile(target.getParent(), ".presets-", ".json.tmp");
      Files.copy(
          target,
          temporary,
          java.nio.file.LinkOption.NOFOLLOW_LINKS,
          StandardCopyOption.REPLACE_EXISTING,
          StandardCopyOption.COPY_ATTRIBUTES);
      try (var channel =
          FileChannel.open(
              temporary,
              StandardOpenOption.WRITE,
              StandardOpenOption.TRUNCATE_EXISTING,
              java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        var buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) channel.write(buffer);
        channel.force(true);
      }
      // Detect an external edit made while this operation was preparing the document.
      byte[] latest;
      try (var in = Files.newInputStream(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        latest = in.readNBytes((int) MAX_FILE_SIZE_BYTES + 1);
      }
      if (!java.util.Arrays.equals(original, latest)) {
        throw new EditConflict();
      }
      var staged = temporary;
      publication.publish(
          () -> {
            Files.move(
                staged,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
            publishReload(prepared);
          });
    } finally {
      if (temporary != null) {
        try {
          Files.deleteIfExists(temporary);
        } catch (IOException ignored) {
        }
      }
    }
  }

  /** Returns the current immutable snapshot of all registered presets. */
  public PresetSnapshot getSnapshot() {
    return this.snapshot;
  }

  /** Alias for {@link #getSnapshot()} providing concise access to the current snapshot. */
  public PresetSnapshot snapshot() {
    return this.snapshot;
  }

  /** Looks up a prompt by its id. Returns empty if not registered. */
  public Optional<PromptDefinition> getPrompt(String id) {
    var s = this.snapshot;
    return s.getPrompt(id);
  }

  /** Looks up a post-command by its id. Returns empty if not registered. */
  public Optional<PostCommand> getPostCommand(String id) {
    var s = this.snapshot;
    return s.getPostCommand(id);
  }

  /** Looks up an approval gate by its id. Returns empty if not registered. */
  public Optional<ApprovalGateDefinition> getApprovalGate(String id) {
    var s = this.snapshot;
    return s.getApprovalGate(id);
  }

  /** Looks up a conditional post-command by its id. Returns empty if not registered. */
  public Optional<ConditionalPostCommandDefinition> getConditionalPostCommand(String id) {
    var s = this.snapshot;
    return s.getConditionalPostCommand(id);
  }

  /** Number of currently-registered prompt definitions. */
  public int promptCount() {
    var s = this.snapshot;
    return s.promptCount();
  }

  /** Number of currently-registered post-command definitions. */
  public int postCommandCount() {
    var s = this.snapshot;
    return s.postCommandCount();
  }

  /** Number of currently-registered approval gate definitions. */
  public int approvalGateCount() {
    var s = this.snapshot;
    return s.approvalGateCount();
  }

  /** Number of currently-registered conditional post-command definitions. */
  public int conditionalPostCommandCount() {
    var s = this.snapshot;
    return s.conditionalPostCommandCount();
  }

  /** Returns an unmodifiable set of all registered prompt ids. */
  public Set<String> getPromptIds() {
    var s = this.snapshot;
    return s.getPromptIds();
  }

  /** Returns an unmodifiable set of all registered post-command ids. */
  public Set<String> getPostCommandIds() {
    var s = this.snapshot;
    return s.getPostCommandIds();
  }

  /** Returns an unmodifiable set of all registered approval gate ids. */
  public Set<String> getApprovalGateIds() {
    var s = this.snapshot;
    return s.getApprovalGateIds();
  }

  /** Returns an unmodifiable set of all registered conditional post-command ids. */
  public Set<String> getConditionalPostCommandIds() {
    var s = this.snapshot;
    return s.getConditionalPostCommandIds();
  }

  /** The on-disk file this registry reads from. */
  public File getPromptsFile() {
    return promptsFile;
  }

  // Internals

  private <T> Map<String, T> loadDefinitions(
      Gson gson,
      JsonObject root,
      String arrayName,
      String kindLabel,
      Class<T> type,
      java.util.function.Function<T, String> idExtractor,
      Map<String, String> seenIds,
      TemplateSyntax syntax) {
    var array = readArray(root, arrayName);
    if (array == null || array.isEmpty()) {
      return Map.of();
    }

    if (array.size() > MAX_ENTRIES_PER_KIND) {
      throw new PresetLoadException(
          "Array '"
              + arrayName
              + "' in '"
              + sourcePath()
              + "' contains "
              + array.size()
              + " entries, exceeding maximum allowed limit of "
              + MAX_ENTRIES_PER_KIND,
          null);
    }

    Map<String, T> map = new LinkedHashMap<>(array.size());
    for (int index = 0; index < array.size(); index++) {
      var element = array.get(index);
      var location = arrayName + "[" + index + "]";
      var id = readId(element);

      if (element == null || !element.isJsonObject()) {
        throw malformed(
            kindLabel, id, location, new IllegalArgumentException("expected a JSON object"));
      }

      T definition;
      try {
        if (PostCommand.class.equals(type)) {
          var delay = element.getAsJsonObject().get("delay_ticks");
          if (delay != null && !delay.isJsonNull()) {
            PresetGson.readInteger(delay, "Post-command delay_ticks");
          }
          if (element.getAsJsonObject().has("allow_args")) {
            PresetGson.readBoolean(
                element.getAsJsonObject().get("allow_args"), "Post-command allow_args");
          }
        }
        definition = gson.fromJson(element, type);
        if (definition == null) {
          throw new NullPointerException(kindLabel + " definition deserialized to null");
        }
        if (definition instanceof PostCommand postCommand) {
          validatePostCommandTemplate(postCommand, syntax);
        }
      } catch (RuntimeException e) {
        throw malformed(kindLabel, id, location, e);
      }

      String defId = idExtractor.apply(definition);
      if (defId == null || defId.isBlank()) {
        throw malformed(
            kindLabel,
            defId == null ? "<null>" : defId,
            location,
            new IllegalArgumentException("id must not be null or blank"));
      }

      if (seenIds.containsKey(defId)) {
        var existingLocation = seenIds.get(defId);
        if (map.containsKey(defId)) {
          throw malformed(
              kindLabel,
              defId,
              location,
              new IllegalArgumentException(
                  "Duplicate "
                      + kindLabel
                      + " id '"
                      + defId
                      + "' already defined at "
                      + existingLocation));
        } else {
          throw malformed(
              kindLabel,
              defId,
              location,
              new IllegalArgumentException(
                  "Preset id '"
                      + defId
                      + "' collides with existing definition at "
                      + existingLocation));
        }
      }

      seenIds.put(defId, location);
      map.put(defId, definition);
    }

    return Collections.unmodifiableMap(new LinkedHashMap<>(map));
  }

  /**
   * Walks {@code text} as JSON at the given strictness and rejects duplicate keys in any object.
   *
   * @throws IOException if the text is not JSON at that strictness
   * @throws IllegalArgumentException if an object repeats a key
   */
  static void checkJsonText(String text, Strictness strictness) throws IOException {
    // A StringReader holds no resources, so the reader is left open to report where it stopped.
    var reader = new JsonReader(new StringReader(text));
    reader.setStrictness(strictness);
    Deque<Set<String>> objects = new ArrayDeque<>();
    int depth = 0;
    try {
      while (reader.peek() != JsonToken.END_DOCUMENT) {
        if (strictness == Strictness.STRICT && depth > 64) {
          throw new IOException("JSON nesting exceeds 64 levels");
        }
        switch (reader.peek()) {
          case BEGIN_OBJECT -> {
            depth++;
            reader.beginObject();
            objects.push(new HashSet<>());
          }
          case END_OBJECT -> {
            depth--;
            reader.endObject();
            objects.pop();
          }
          case BEGIN_ARRAY -> {
            depth++;
            reader.beginArray();
          }
          case END_ARRAY -> {
            depth--;
            reader.endArray();
          }
          case NAME -> {
            var name = reader.nextName();
            if (!objects.peek().add(name)) {
              throw new IllegalArgumentException(
                  "duplicate key '" + name + "' at " + reader.getPath());
            }
          }
          default -> reader.skipValue();
        }
      }
    } catch (MalformedJsonException e) {
      throw new IOException("not standard JSON at " + reader.getPath(), e);
    }
  }

  /**
   * Compiles a legacy post-command template the same way dispatch does, so a broken template fails
   * the load instead of the player's flow.
   */
  private static void validatePostCommandTemplate(PostCommand postCommand, TemplateSyntax syntax) {
    if (postCommand.command().isBlank()) {
      throw new IllegalArgumentException("command must not be blank");
    }
    ActionTemplateCompiler.compile(postCommand.command(), syntax, ActionTrustLevel.TRUSTED_PRESET);
  }

  /**
   * Warns about prompt and post-command ids that load but cannot work as intended. They are not
   * rejected, so one such entry does not stop the rest of the file from loading.
   */
  private void warnUnusableIds(PresetSnapshot prepared) {
    for (var id : prepared.getPromptIds()) {
      warnIfUnreferenceable("prompt", id);
    }
    for (var id : prepared.getPostCommandIds()) {
      warnIfUnreferenceable("post-command", id);
    }
  }

  /**
   * Warns about dialog prompt settings that load but have no effect. They are not rejected, so the
   * preset still loads and behaves as it would without them.
   */
  private void warnIgnoredDialogSettings(PresetSnapshot prepared) {
    for (var id : prepared.getPromptIds()) {
      if (!(prepared.getPrompt(id).orElse(null) instanceof DialogPrompt dialog)) continue;
      if (dialog.dialogType().type() == DialogType.MULTI_ACTION
          && dialog.base() != null
          && !dialog.base().inputs().isEmpty()) {
        warn(
            "Dialog prompt preset '"
                + id
                + "' is a multi_action dialog with base.inputs; the inputs are ignored because a"
                + " multi_action dialog submits only the clicked button's value. Use a"
                + " confirmation dialog to collect inputs.");
      }
      var dialogType = dialog.dialogType();
      warnIgnoredReturn(id, "confirm_action", dialogType.confirmAction());
      warnIgnoredReturn(id, "cancel_action", dialogType.cancelAction());
      warnIgnoredReturn(id, "exit_action", dialogType.exitAction());
    }
  }

  private void warnIgnoredReturn(String id, String button, ActionButtonConfig config) {
    if (config == null || config.returnValue() == null) return;
    warn(
        "Dialog prompt preset '"
            + id
            + "' sets 'return' on its "
            + button
            + "; it is ignored because 'return' only applies to the buttons in 'actions'.");
  }

  private void warnIfUnreferenceable(String kind, String id) {
    if (id.codePoints().anyMatch(Character::isWhitespace)) {
      warn(
          "The "
              + kind
              + " preset id '"
              + id
              + "' contains whitespace, so no preset reference can resolve to it. Rename it.");
    }
  }

  private void warn(String msg) {
    (plugin != null ? plugin.getLogger() : LOGGER).warning(msg);
  }

  private JsonArray readArray(JsonObject root, String name) {
    var element = root.get(name);
    if (element == null || element.isJsonNull()) return null;
    if (!element.isJsonArray()) {
      throw malformed(name, "<unknown>", name, new IllegalArgumentException("expected an array"));
    }
    return element.getAsJsonArray();
  }

  private static String readId(JsonElement element) {
    if (element == null || !element.isJsonObject()) return "<unknown>";
    try {
      var id = element.getAsJsonObject().get("id");
      return id != null && id.isJsonPrimitive() ? id.getAsString() : "<unknown>";
    } catch (RuntimeException ignored) {
      return "<unknown>";
    }
  }

  private PresetLoadException malformed(String kind, String id, String location, Throwable cause) {
    return new PresetLoadException(
        "Invalid "
            + kind
            + " preset id '"
            + id
            + "' at '"
            + sourcePath()
            + "' ("
            + location
            + "): "
            + safeMessage(cause),
        cause);
  }

  private String sourcePath() {
    return promptsFile.toPath().toAbsolutePath().normalize().toString();
  }

  private static String safeMessage(Throwable throwable) {
    if (throwable == null) return "unknown";
    Throwable root = throwable;
    while (root.getCause() != null && root.getCause() != root) {
      root = root.getCause();
    }
    String msg = root.getMessage();
    if (msg != null && !msg.isBlank()) {
      return msg;
    }
    return throwable.getMessage() == null
        ? throwable.getClass().getSimpleName()
        : throwable.getMessage();
  }

  private void ensureFileExists() throws IOException {
    if (promptsFile.exists()) return;
    if (plugin != null) {
      plugin.saveResource(FILE_NAME, false);
      return;
    }
    if (defaultResource != null) {
      try (InputStream in = defaultResource.get()) {
        if (in == null) {
          throw new IOException(
              "Prompts file is missing and no default resource was provided: " + promptsFile);
        }
        var parent = promptsFile.getParentFile();
        if (parent != null) parent.mkdirs();
        Files.copy(in, promptsFile.toPath());
      }
    } else {
      throw new IOException("Prompts file is missing: " + promptsFile);
    }
  }

  private void logInfo(String msg) {
    if (plugin != null) plugin.getLogger().info(msg);
  }

  /**
   * Thrown when the prompts file cannot be read, parsed, or validated. The previous cache is
   * preserved.
   */
  public static class PresetLoadException extends RuntimeException {
    public PresetLoadException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}

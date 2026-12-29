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
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.UnknownFields;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.CommandPrompterConfig;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * In-memory cache for the prompt and post-command definitions loaded from {@code presets.json} and
 * from the file the proxy shares with every server.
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
 *
 * <h2>The network's file</h2>
 *
 * <p>{@link #useShared} keeps the proxy's file as {@code network-presets.json}. Where both files
 * use an id, for whatever kind of preset, the server's own one wins. Everything that edits presets
 * touches the server's own file only.
 */
public class PresetRegistry {

  /** Name of the JSON file on disk and as a bundled resource. */
  public static final String FILE_NAME = "presets.json";

  /** The last copy of the network's file that worked, kept beside the server's own file. */
  public static final String SHARED_FILE_NAME = "network-presets.json";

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

  /**
   * Guards what the proxy offers, the network's file and the merged snapshot. Every greeting takes
   * it on a player's thread, so nothing slow happens inside. Files are read and written under this
   * registry's own lock, which is always taken first.
   */
  private final Object sharing = new Object();

  /** What the server's own file defines. */
  private volatile PresetSnapshot own = PresetSnapshot.empty();

  /** The network's file that worked last, whether or not this server can use it. */
  private volatile SharedPresets shared = SharedPresets.NONE;

  /** The hash of the file the proxy has now. */
  private volatile String offered = SharedPresets.NONE.hash();

  private volatile Refused refused;

  /** What the console has said last about {@link #replacedShared}. */
  private List<String> namedAsReplaced = List.of();

  /** Both together, which is what the rest of the plugin sees. */
  private volatile PresetSnapshot snapshot = PresetSnapshot.empty();

  /** A shared file with a mistake. */
  private record Refused(String hash, String reason) {}

  /**
   * Which file is read, for messages and for what it may contain.
   *
   * @param name what messages call it, a path in quotes
   */
  private record Source(String name, boolean shared) {}

  private static final Source SHARED = new Source("the network's " + FILE_NAME, true);

  /**
   * Builds a registry that reads from {@code <plugin.getDataFolder()>/presets.json} and uses {@link
   * PresetGson#presetGson()} for parsing.
   */
  public PresetRegistry(JavaPlugin plugin) {
    this(
        plugin,
        () ->
            config(plugin)
                .map(CommandPrompterConfig::templateSyntax)
                .orElse(TemplateSyntax.DEFAULT));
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
   *   <li>Add the stored copy of the network's file.
   * </ol>
   *
   * <p>This is for the start of the plugin. A later reload publishes only the server's own file:
   * the network's file in memory is never older than the stored copy.
   *
   * @throws PresetLoadException if the file cannot be read, parsed, or validated. The previous
   *     snapshot is left untouched.
   */
  @SuppressWarnings("null")
  public synchronized void reload() {
    publishReload(prepareReload());
    loadStoredCopy();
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
      warnUnknownFields(bytes);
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
    return parseDocument(bytes, syntax, new Source("'" + sourcePath() + "'", false));
  }

  private PresetSnapshot parseDocument(byte[] bytes, TemplateSyntax syntax, Source source) {
    String content = new String(bytes, StandardCharsets.UTF_8).trim();
    if (content.isEmpty()) {
      return new PresetSnapshot(Map.of(), Map.of(), Map.of(), Map.of(), this.own.generation() + 1);
    }

    var document = JsonParser.parseString(content);
    if (document == null || document.isJsonNull()) {
      return new PresetSnapshot(Map.of(), Map.of(), Map.of(), Map.of(), this.own.generation() + 1);
    }

    if (!document.isJsonObject()) {
      throw malformed(
          source,
          "document",
          "<root>",
          "root",
          new IllegalArgumentException("expected a JSON object"));
    }

    var root = document.getAsJsonObject();
    Map<String, String> seenIds = new LinkedHashMap<>();
    TemplateSyntax effectiveSyntax = syntax != null ? syntax : TemplateSyntax.DEFAULT;
    Gson gson = PresetGson.presetGson(effectiveSyntax);

    var newPrompts =
        loadDefinitions(
            source,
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
            source,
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
            source,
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
            source,
            gson,
            root,
            "conditional_post_commands",
            "conditional post-command",
            ConditionalPostCommandDefinition.class,
            ConditionalPostCommandDefinition::id,
            seenIds,
            effectiveSyntax);

    long nextGeneration = this.own.generation() + 1;
    return new PresetSnapshot(
        newPrompts, newPostCommands, newApprovalGates, newConditionalPostCommands, nextGeneration);
  }

  /** Atomically publishes a snapshot returned by {@link #prepareReload()}. */
  public synchronized void publishReload(PresetSnapshot prepared) {
    if (prepared == null) throw new IllegalArgumentException("prepared snapshot must not be null");
    if (prepared.generation() != own.generation() + 1) {
      throw new IllegalStateException(
          "Presets changed while reload was being prepared; retry reload");
    }
    this.own = prepared;
    mergeShared();
  }

  // The network's file

  /**
   * Takes over the network's file and keeps it for the next start. Open sessions keep the snapshot
   * they have. This writes to the disk, so it does not belong on a player's thread.
   *
   * @param file the whole file, or no bytes when the network shares nothing. It is ignored when the
   *     proxy has offered another one since.
   * @throws PresetLoadException if the file has a mistake. The copy that worked stays in use.
   */
  public synchronized void useShared(byte[] file) {
    SharedPresets parsed;
    try {
      parsed = parseShared(file);
    } catch (PresetLoadException e) {
      synchronized (sharing) {
        refused = new Refused(Message.presetsHash(file), e.getMessage());
      }
      throw e;
    }
    synchronized (sharing) {
      if (!offered.equals(parsed.hash())) return;
      shared = parsed;
      mergeShared();
    }
    try {
      storeShared(file);
    } catch (IOException e) {
      warn(
          "Could not save "
              + SHARED_FILE_NAME
              + ", so a restart brings back older shared presets, or none, until a player joins: "
              + safeMessage(e));
    }
    warnUnusableIds(parsed.presets());
    warnIgnoredDialogSettings(parsed.presets());
  }

  /** Until a proxy says otherwise, the stored copy is what the network has. */
  private void loadStoredCopy() {
    if (!Files.exists(sharedFile())) return;
    try (var in = Files.newInputStream(sharedFile())) {
      var stored = parseShared(in.readNBytes((int) MAX_FILE_SIZE_BYTES + 1));
      synchronized (sharing) {
        offered = stored.hash();
        shared = stored;
        mergeShared();
      }
    } catch (IOException | PresetLoadException e) {
      warn("Could not read " + SHARED_FILE_NAME + ": " + safeMessage(e));
    }
  }

  /**
   * The proxy says which file it shares.
   *
   * @return what {@link #sharedAnswer} says about it
   */
  public Optional<String> offerShared(String hash) {
    synchronized (sharing) {
      offered = hash;
      return sharedAnswer(hash);
    }
  }

  /**
   * What the proxy should know about the file with this hash.
   *
   * @return empty text when this server uses that file, a short reason when it cannot, or empty
   *     when it needs {@link #useShared} first
   */
  public Optional<String> sharedAnswer(String hash) {
    synchronized (sharing) {
      if (!hash.equals(SharedPresets.NONE.hash()) && !usesDefaultSyntax()) {
        return Optional.of("this server has its own Syntax.Template");
      }
      if (hash.equals(shared.hash())) return Optional.of("");
      return refused != null && hash.equals(refused.hash())
          ? Optional.of(refused.reason())
          : Optional.empty();
    }
  }

  /** What the network's file means to this server right now. */
  public SharedPresets.Status sharedStatus() {
    synchronized (sharing) {
      if (!networkEnabled() || offered.equals(SharedPresets.NONE.hash())) {
        return SharedPresets.Status.NONE;
      }
      if (!usesDefaultSyntax()) return SharedPresets.Status.OWN_SYNTAX;
      if (offered.equals(shared.hash())) return SharedPresets.Status.USED;
      return refused != null && offered.equals(refused.hash())
          ? SharedPresets.Status.REFUSED
          : SharedPresets.Status.MISSING;
    }
  }

  /** The network's file as this server uses it, which is as an empty one if it cannot. */
  public SharedPresets shared() {
    var current = shared;
    return networkEnabled() && usesDefaultSyntax() ? current : SharedPresets.NONE;
  }

  /** The ids of shared presets that this server has its own ones for. */
  public List<String> replacedShared() {
    var replaced = new TreeSet<>(shared().presets().ids());
    replaced.removeIf(id -> !own.has(id));
    return List.copyOf(replaced);
  }

  private boolean usesDefaultSyntax() {
    var syntax = syntaxSupplier.get();
    return syntax == null || syntax.equals(TemplateSyntax.DEFAULT);
  }

  /** The stored copy would otherwise go on working on a server that has left the network. */
  private boolean networkEnabled() {
    return config(plugin).map(CommandPrompterConfig::networkEnabled).orElse(true);
  }

  private static Optional<CommandPrompterConfig> config(JavaPlugin plugin) {
    return plugin instanceof CommandPrompter cp && cp.getConfigLoader() != null
        ? Optional.ofNullable(cp.getConfigLoader().getConfig())
        : Optional.empty();
  }

  /**
   * Adds the network's presets to the server's own ones, or leaves them out if this server cannot
   * use them with the settings it has now.
   */
  public void mergeShared() {
    synchronized (sharing) {
      var usable = shared();
      snapshot = usable == SharedPresets.NONE ? own : own.with(usable);
      nameReplaced();
    }
  }

  /** Whoever goes on editing the proxy's file would wonder why nothing changes on this server. */
  private void nameReplaced() {
    var replaced = replacedShared();
    if (!replaced.isEmpty() && !replaced.equals(namedAsReplaced)) {
      logger()
          .info(
              "This server's own presets.json has other presets for these ids, so the shared ones"
                  + " are not used here: "
                  + String.join(", ", replaced));
    }
    namedAsReplaced = replaced;
  }

  private SharedPresets parseShared(byte[] file) {
    if (file.length == 0) return SharedPresets.NONE;
    if (file.length > MAX_FILE_SIZE_BYTES) {
      throw new PresetLoadException(SHARED.name() + " is over 1 MiB", null);
    }
    var hash = Message.presetsHash(file);
    if (hash.equals(shared.hash())) return shared;
    try {
      return SharedPresets.of(hash, parseDocument(file, TemplateSyntax.DEFAULT, SHARED));
    } catch (PresetLoadException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new PresetLoadException("Failed to load " + SHARED.name() + ": " + safeMessage(e), e);
    }
  }

  private java.nio.file.Path sharedFile() {
    return promptsFile.toPath().resolveSibling(SHARED_FILE_NAME);
  }

  /** The old copy stays complete until the new one is on the disk. */
  private void storeShared(byte[] file) throws IOException {
    if (file.length == 0) {
      Files.deleteIfExists(sharedFile());
      return;
    }
    var temporary =
        Files.createTempFile(sharedFile().toAbsolutePath().getParent(), ".network-", ".tmp");
    try {
      try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
        var buffer = ByteBuffer.wrap(file);
        while (buffer.hasRemaining()) channel.write(buffer);
        channel.force(true);
      }
      Files.move(
          temporary,
          sharedFile(),
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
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
      if (edit != Edit.ADD && !exists && shared().presets().has(id))
        throw new IllegalArgumentException(
            "'"
                + id
                + "' is shared by the network. Change it in presets.json on the proxy, or add a"
                + " preset with the same ID here to replace it on this server.");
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
      var prompts = readArray(new Source("'" + sourcePath() + "'", false), root, "prompts");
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
      if (prompt.equals(own.prompts().get(prompt.id()))) continue;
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
    if (prepared.generation() != own.generation() + 1) {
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

  /** What the server's own file defines, which is all that can be edited here. */
  public PresetSnapshot ownPresets() {
    return this.own;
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
      Source source,
      Gson gson,
      JsonObject root,
      String arrayName,
      String kindLabel,
      Class<T> type,
      java.util.function.Function<T, String> idExtractor,
      Map<String, String> seenIds,
      TemplateSyntax syntax) {
    var array = readArray(source, root, arrayName);
    if (array == null || array.isEmpty()) {
      return Map.of();
    }

    if (array.size() > MAX_ENTRIES_PER_KIND) {
      throw new PresetLoadException(
          "Array '"
              + arrayName
              + "' in "
              + source.name()
              + " contains "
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
            source,
            kindLabel,
            id,
            location,
            new IllegalArgumentException("expected a JSON object"));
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
        if (!source.shared() && runsElsewhere(definition)) {
          throw new IllegalArgumentException(
              "run_on works only in the network's presets.json, in the plugin folder of the proxy");
        }
      } catch (RuntimeException e) {
        throw malformed(source, kindLabel, id, location, e);
      }

      String defId = idExtractor.apply(definition);
      if (defId == null || defId.isBlank()) {
        throw malformed(
            source,
            kindLabel,
            defId == null ? "<null>" : defId,
            location,
            new IllegalArgumentException("id must not be null or blank"));
      }

      if (seenIds.containsKey(defId)) {
        var existingLocation = seenIds.get(defId);
        if (map.containsKey(defId)) {
          throw malformed(
              source,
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
              source,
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

  private static boolean runsElsewhere(Object definition) {
    return switch (definition) {
      case PostCommand post -> post.runOn() != null;
      case ConditionalPostCommandDefinition conditional -> conditional.runsElsewhere();
      case ApprovalGateDefinition gate ->
          gate.onDenyAction() != null && gate.onDenyAction().runOn() != null;
      default -> false;
    };
  }

  /** The proxy does the same for the network's file. */
  private void warnUnknownFields(byte[] file) {
    var text = new String(file, StandardCharsets.UTF_8).trim();
    if (!text.isEmpty() && JsonParser.parseString(text) instanceof JsonObject root) {
      UnknownFields.warning(root).ifPresent(this::warn);
    }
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
    logger().warning(msg);
  }

  private java.util.logging.Logger logger() {
    return plugin != null ? plugin.getLogger() : LOGGER;
  }

  private JsonArray readArray(Source source, JsonObject root, String name) {
    var element = root.get(name);
    if (element == null || element.isJsonNull()) return null;
    if (!element.isJsonArray()) {
      throw malformed(
          source, name, "<unknown>", name, new IllegalArgumentException("expected an array"));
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

  private PresetLoadException malformed(
      Source source, String kind, String id, String location, Throwable cause) {
    return new PresetLoadException(
        "Invalid "
            + kind
            + " preset id '"
            + id
            + "' at "
            + source.name()
            + " ("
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

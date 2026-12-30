package dev.cyr1en.promptpaper.preset;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * File boundary for Studio. The peer can supply a revision and a document, never a path. A prepared
 * change is held in memory only and must still pass both disk and generation checks at commit, even
 * if console review took several minutes.
 */
public final class StudioPresetStore {
  private static final Set<String> ARRAYS =
      Set.of("prompts", "post_commands", "approval_gates", "conditional_post_commands");
  private static final List<String> ACTIONS =
      List.of("post_commands", "approval_gates", "conditional_post_commands");

  private final PresetRegistry registry;
  private final Path file;
  private final UUID instance = UUID.randomUUID();

  public StudioPresetStore(PresetRegistry registry) {
    this.registry = registry;
    this.file = registry.getPromptsFile().toPath().toAbsolutePath().normalize();
  }

  public record Document(String revision, String text, UUID instance, boolean pendingActions) {}

  /** One per connection. Revocation waits only for a final file swap already in progress. */
  public static final class Lease {
    private final BooleanSupplier owner;
    private volatile boolean closed;

    public Lease(BooleanSupplier owner) {
      this.owner = owner;
    }

    public boolean active() {
      return !closed && owner.getAsBoolean();
    }

    public boolean closed() {
      return closed;
    }

    public synchronized boolean revoke() {
      if (closed) return false;
      closed = true;
      return true;
    }

    private void check(BooleanSupplier withinDeadline) {
      if (!active() || !withinDeadline.getAsBoolean()) {
        throw new IllegalStateException("Studio session revoked");
      }
    }
  }

  /** Matches Studio's short label for this plugin lifetime, without exposing a host or IP. */
  public String serverId() {
    return instance.toString().substring(0, 8);
  }

  public String validationMessage(RuntimeException invalid) {
    String message = invalid.getMessage();
    if (message == null || message.isBlank()) return "Server rejected the preset document.";
    message = message.replace(file.toString(), PresetRegistry.FILE_NAME);
    return message.length() > 360 ? message.substring(0, 360) + "…" : message;
  }

  public static final class Change {
    private final byte[] original;
    private final byte[] next;
    private final PresetSnapshot snapshot;
    private final boolean actions;
    private final String revision;

    private Change(byte[] original, byte[] next, PresetSnapshot snapshot, boolean actions) {
      this.original = original;
      this.next = next;
      this.snapshot = snapshot;
      this.actions = actions;
      this.revision = digest(next);
    }

    public String revision() {
      return revision;
    }

    public boolean changesActions() {
      return actions;
    }
  }

  public Document read() throws IOException {
    synchronized (registry) {
      var bytes = readBytes();
      var text = decode(bytes);
      parse(text, false);
      var disk = registry.prepareEdit(bytes);
      return new Document(digest(bytes), text, instance, !matchesActiveActions(disk));
    }
  }

  public String revision() throws IOException {
    return digest(readBytes());
  }

  public Change prepare(String expected, String text) throws IOException {
    var next = text.getBytes(StandardCharsets.UTF_8);
    checkSize(next);
    var updated = parse(text, true);
    synchronized (registry) {
      var original = readBytes();
      if (!digest(original).equals(expected)) throw new PresetRegistry.EditConflict();
      var before = parse(decode(original), false);
      var snapshot = registry.prepareEdit(next);
      registry.validateEditReferences(snapshot);
      boolean actions =
          !matchesActiveActions(snapshot)
              || ACTIONS.stream()
                  .anyMatch(name -> !entries(before, name).equals(entries(updated, name)));
      return new Change(original, next, snapshot, actions);
    }
  }

  // Publishing a whole document can also activate actions previously changed only on disk.
  private boolean matchesActiveActions(PresetSnapshot candidate) {
    var active = registry.ownPresets();
    if (!active.postCommands().equals(candidate.postCommands())
        || !active.approvalGates().equals(candidate.approvalGates())
        || !active
            .conditionalPostCommands()
            .keySet()
            .equals(candidate.conditionalPostCommands().keySet())) {
      return false;
    }
    for (var next : candidate.conditionalPostCommands().values()) {
      var current = active.conditionalPostCommands().get(next.id());
      // Compiled conditions are not value objects. Compare their original source instead.
      if (!current.condition().source().equals(next.condition().source())
          || current.executionPolicy() != next.executionPolicy()
          || !Objects.equals(current.ifTrueAction(), next.ifTrueAction())
          || !Objects.equals(current.ifFalseAction(), next.ifFalseAction())) return false;
    }
    return true;
  }

  /** Serialize the final swap with revoke, keeping parsing, copying and fsync off that lock. */
  public void commit(Change change, Lease lease, BooleanSupplier withinDeadline)
      throws IOException {
    synchronized (registry) {
      lease.check(withinDeadline);
      if (change.snapshot.generation() != registry.ownPresets().generation() + 1
          || !Arrays.equals(change.original, readBytes())) {
        throw new PresetRegistry.EditConflict();
      }
      var staged = Files.createTempFile(file.getParent(), ".studio-backup-", ".tmp");
      try {
        writeBackup(staged, change.original);
        registry.replaceDocument(
            file,
            change.original,
            change.next,
            change.snapshot,
            replacement -> {
              synchronized (lease) {
                lease.check(withinDeadline);
                publish(
                    staged,
                    () -> {
                      lease.check(withinDeadline);
                      // The registry's first comparison predates both backup renames. An
                      // independent writer may have changed the file while those ran.
                      if (!Arrays.equals(change.original, readBytes())) {
                        throw new PresetRegistry.EditConflict();
                      }
                      lease.check(withinDeadline);
                      replacement.apply();
                    });
              }
            });
      } finally {
        cleanup(staged);
      }
    }
  }

  private static void writeBackup(Path staged, byte[] original) throws IOException {
    try (var out = FileChannel.open(staged, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
      var buffer = ByteBuffer.wrap(original);
      while (buffer.hasRemaining()) out.write(buffer);
      out.force(true);
    }
  }

  /** Keep the last good backup until both the file and registry have been published. */
  private void publish(Path staged, PresetRegistry.Replacement replacement) throws IOException {
    var backup = file.resolveSibling("presets.before-studio.json");
    Path previous = null;
    if (!Files.notExists(backup, LinkOption.NOFOLLOW_LINKS)) {
      if (!Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("Studio backup must be a regular file.");
      }
      previous =
          Files.move(
              backup,
              file.resolveSibling(".studio-previous-" + UUID.randomUUID() + ".tmp"),
              StandardCopyOption.ATOMIC_MOVE);
    }
    boolean installed = false;
    try {
      Files.move(
          staged, backup, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      installed = true;
      replacement.apply();
    } catch (IOException | RuntimeException | Error failure) {
      try {
        if (previous != null) {
          Files.move(
              previous,
              backup,
              StandardCopyOption.ATOMIC_MOVE,
              StandardCopyOption.REPLACE_EXISTING);
        } else if (installed) {
          Files.deleteIfExists(backup);
        }
      } catch (IOException | RuntimeException rollback) {
        failure.addSuppressed(rollback);
      }
      throw failure;
    }
    if (previous != null) cleanup(previous);
  }

  private static void cleanup(Path temporary) {
    try {
      Files.deleteIfExists(temporary);
    } catch (IOException | SecurityException ignored) {
      // A failed cleanup must not make a successful publish appear to have failed.
      System.getLogger(StudioPresetStore.class.getName())
          .log(System.Logger.Level.WARNING, "Could not remove a temporary Studio backup.");
    }
  }

  private byte[] readBytes() throws IOException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      throw new IllegalArgumentException(
          "Studio requires a regular presets.json file. Check for a missing file or symlink.");
    }
    try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var bytes = in.readNBytes((int) PresetRegistry.MAX_FILE_SIZE_BYTES + 1);
      checkSize(bytes);
      return bytes;
    }
  }

  private static void checkSize(byte[] bytes) {
    if (bytes.length > PresetRegistry.MAX_FILE_SIZE_BYTES) {
      throw new IllegalArgumentException("presets.json exceeds the 1 MiB limit.");
    }
  }

  private static String decode(byte[] bytes) throws IOException {
    return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
  }

  private static JsonArray entries(JsonObject root, String name) {
    return root.has(name) ? root.getAsJsonArray(name) : new JsonArray();
  }

  private static JsonObject parse(String text, boolean candidate) {
    try {
      PresetRegistry.checkJsonText(text, Strictness.STRICT);
    } catch (IOException | IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "Studio requires standard JSON without comments or duplicate keys.", e);
    }
    var document = JsonParser.parseString(text);
    if (!document.isJsonObject())
      throw new IllegalArgumentException("Expected a presets.json object.");
    var root = document.getAsJsonObject();
    for (var entry : root.entrySet()) {
      if (entry.getKey().equals("$schema")
          && entry.getValue().isJsonPrimitive()
          && entry.getValue().getAsJsonPrimitive().isString()) continue;
      if (!ARRAYS.contains(entry.getKey()) || !entry.getValue().isJsonArray()) {
        throw new IllegalArgumentException("Unexpected field or invalid list in presets.json.");
      }
    }
    if (candidate && (!root.has("prompts") || !root.has("post_commands"))) {
      throw new IllegalArgumentException("The document must include prompts and post_commands.");
    }
    return root;
  }

  private static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }
}

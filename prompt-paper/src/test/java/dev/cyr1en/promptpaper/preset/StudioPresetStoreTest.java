package dev.cyr1en.promptpaper.preset;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StudioPresetStoreTest {
  private static final String EMPTY = "{\"prompts\":[], \"post_commands\":[]}\n";
  private static final String SIGN =
      """
      {"prompts":[{"type":"sign","id":"secret","prompt_text":"入力","behavior":{"sensitive":true}}],"post_commands":[]}
      """;
  @TempDir Path directory;
  private Path file;
  private Path backup;
  private PresetRegistry registry;
  private StudioPresetStore store;

  @BeforeEach
  void setup() throws Exception {
    file = directory.resolve("presets.json");
    backup = directory.resolve("presets.before-studio.json");
    Files.writeString(file, EMPTY);
    registry = new PresetRegistry(file.toFile(), null);
    registry.reload();
    store = new StudioPresetStore(registry);
  }

  @Test
  void atomicallyPublishesTheValidatedDocumentAndBacksUpExactBytes() throws IOException {
    var base = store.read();
    var staged = store.prepare(base.revision(), SIGN);
    assertFalse(staged.changesActions());
    assertEquals(0, registry.promptCount());
    assertEquals(EMPTY, Files.readString(file));
    assertFalse(Files.exists(backup));
    store.commit(staged, () -> {});
    assertEquals(staged.revision(), store.read().revision());
    assertEquals(SIGN, Files.readString(file));
    assertEquals(EMPTY, Files.readString(backup));
    assertTrue(registry.getPrompt("secret").orElseThrow().behavior().sensitive());
    assertEquals(2, registry.snapshot().generation());
    assertThrows(PresetRegistry.EditConflict.class, () -> store.commit(staged, () -> {}));
    assertThrows(PresetRegistry.EditConflict.class, () -> store.prepare(base.revision(), EMPTY));
    var undo = store.prepare(store.revision(), EMPTY);
    store.commit(undo, () -> {});
    assertEquals(SIGN, Files.readString(backup));
    assertEquals(0, registry.promptCount());
  }

  @Test
  void rejectsStaleDiskAndRegistryGenerations() throws IOException {
    var staged = store.prepare(store.revision(), SIGN);
    Files.writeString(file, EMPTY + " ");
    assertThrows(PresetRegistry.EditConflict.class, () -> store.commit(staged, () -> {}));
    assertEquals(EMPTY + " ", Files.readString(file));
    Files.writeString(file, EMPTY);
    registry.reload();
    assertThrows(PresetRegistry.EditConflict.class, () -> store.commit(staged, () -> {}));
    assertFalse(Files.exists(backup));
  }

  @Test
  void revocationDuringIoAndFailedBackupNeverPublish() throws IOException {
    var staged = store.prepare(store.revision(), SIGN);
    var calls = new AtomicInteger();
    assertThrows(
        IllegalStateException.class,
        () ->
            store.commit(
                staged,
                () -> {
                  if (calls.incrementAndGet() == 2) throw new IllegalStateException("revoked");
                }));
    assertEquals(2, calls.get());
    Files.deleteIfExists(backup);
    Files.createDirectory(backup);
    assertThrows(IOException.class, () -> store.commit(staged, () -> {}));
    assertEquals(EMPTY, Files.readString(file));
    assertEquals(0, registry.promptCount());
    try (var files = Files.list(directory)) {
      assertEquals(2, files.count());
    }
  }

  @Test
  void rejectsLossyOrInvalidEditsBeforeAnyWrites() throws IOException {
    String rev = store.revision();
    for (String bad :
        List.of(
            "null",
            "",
            "{}",
            "[]",
            EMPTY + EMPTY,
            "/* comment */" + EMPTY,
            EMPTY.replace("[]", "null"),
            EMPTY.replace("\"prompts\":", "\"prompts\":[],\"prompts\":"),
            EMPTY.replace("\"prompts\":", "\"custom\":[],\"prompts\":"),
            EMPTY.replace("[]", "[{}]"),
            SIGN.replace("true", "\"no\""),
            SIGN.replace("true", "[".repeat(5000) + "]".repeat(5000)),
            EMPTY + " ".repeat(1_048_576))) {
      assertThrows(RuntimeException.class, () -> store.prepare(rev, bad));
    }
    assertEquals(rev, store.revision());
    assertFalse(Files.exists(backup));
    assertEquals(0, registry.promptCount());
  }

  @Test
  void refusesUnsafeSourcesAndNeverFollowsFileLinks() throws IOException {
    Files.writeString(file, "/* remember me */" + EMPTY);
    assertThrows(IllegalArgumentException.class, store::read);
    Files.write(file, new byte[] {(byte) 0xff});
    assertThrows(IOException.class, store::read);
    Files.writeString(file, EMPTY);
    var change = store.prepare(store.revision(), SIGN);
    var target = Files.move(file, directory.resolve("shared.json"));
    Files.createSymbolicLink(file, target);
    assertThrows(IllegalArgumentException.class, store::read);
    assertThrows(IllegalArgumentException.class, () -> store.commit(change, () -> {}));
    assertEquals(EMPTY, Files.readString(target));
  }
}

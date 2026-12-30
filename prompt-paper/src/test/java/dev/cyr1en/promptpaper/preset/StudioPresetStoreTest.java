package dev.cyr1en.promptpaper.preset;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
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
  private final StudioPresetStore.Lease lease = new StudioPresetStore.Lease(() -> true);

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
    store.commit(staged, lease, () -> true);
    assertEquals(staged.revision(), store.read().revision());
    assertEquals(SIGN, Files.readString(file));
    assertEquals(EMPTY, Files.readString(backup));
    assertTrue(registry.getPrompt("secret").orElseThrow().behavior().sensitive());
    assertEquals(2, registry.snapshot().generation());
    assertThrows(PresetRegistry.EditConflict.class, () -> store.commit(staged, lease, () -> true));
    assertThrows(PresetRegistry.EditConflict.class, () -> store.prepare(base.revision(), EMPTY));
    var undo = store.prepare(store.revision(), EMPTY);
    store.commit(undo, lease, () -> true);
    assertEquals(SIGN, Files.readString(backup));
    assertEquals(0, registry.promptCount());
  }

  @Test
  void rejectsStaleDiskAndRegistryGenerations() throws IOException {
    var staged = store.prepare(store.revision(), SIGN);
    Files.writeString(file, EMPTY + " ");
    assertThrows(PresetRegistry.EditConflict.class, () -> store.commit(staged, lease, () -> true));
    assertEquals(EMPTY + " ", Files.readString(file));
    Files.writeString(file, EMPTY);
    registry.reload();
    assertThrows(PresetRegistry.EditConflict.class, () -> store.commit(staged, lease, () -> true));
    assertFalse(Files.exists(backup));
  }

  @Test
  void revocationDuringIoAndFailedBackupNeverPublish() throws IOException {
    var staged = store.prepare(store.revision(), SIGN);
    var calls = new AtomicInteger();
    assertThrows(
        IllegalStateException.class,
        () -> store.commit(staged, lease, () -> calls.incrementAndGet() != 2));
    assertEquals(2, calls.get());
    assertFalse(Files.exists(backup));
    Files.createDirectory(backup);
    assertThrows(IOException.class, () -> store.commit(staged, lease, () -> true));
    assertEquals(EMPTY, Files.readString(file));
    assertEquals(0, registry.promptCount());
    try (var files = Files.list(directory)) {
      assertEquals(2, files.count());
    }
  }

  @Test
  void expiryAfterRotatingTheBackupRestoresTheLastGoodRecoveryPoint() throws IOException {
    var first = store.prepare(store.revision(), SIGN);
    var calls = new AtomicInteger();
    assertThrows(
        IllegalStateException.class,
        () -> store.commit(first, lease, () -> calls.incrementAndGet() != 3));
    assertEquals(3, calls.get());
    assertFalse(Files.exists(backup));
    assertEquals(EMPTY, Files.readString(file));
    store.commit(first, lease, () -> true);
    var undo = store.prepare(store.revision(), EMPTY);
    calls.set(0);
    assertThrows(
        IllegalStateException.class,
        () -> store.commit(undo, lease, () -> calls.incrementAndGet() != 3));
    assertEquals(3, calls.get());
    assertEquals(EMPTY, Files.readString(backup));
    assertEquals(SIGN, Files.readString(file));
    assertEquals(1, registry.promptCount());
    try (var files = Files.list(directory)) {
      assertEquals(2, files.count());
    }
  }

  @Test
  void directEditDuringBackupRotationWinsAndKeepsThePreviousBackup() throws IOException {
    store.commit(store.prepare(store.revision(), SIGN), lease, () -> true);
    var change = store.prepare(store.revision(), EMPTY);
    var external = SIGN.replace("入力", "External edit");
    var injected = new AtomicBoolean();
    assertThrows(
        PresetRegistry.EditConflict.class,
        () ->
            store.commit(
                change,
                lease,
                () -> {
                  try {
                    if (Files.readString(backup).equals(SIGN)
                        && injected.compareAndSet(false, true)) {
                      Files.writeString(file, external);
                    }
                  } catch (IOException e) {
                    throw new AssertionError(e);
                  }
                  return true;
                }));
    assertTrue(injected.get());
    assertEquals(external, Files.readString(file));
    assertEquals(EMPTY, Files.readString(backup));
    assertEquals(1, registry.promptCount());
    try (var files = Files.list(directory)) {
      assertEquals(2, files.count());
    }
  }

  @Test
  void failedRenameAfterBackupRotationPreservesBothOriginalFiles() throws IOException {
    store.commit(store.prepare(store.revision(), SIGN), lease, () -> true);
    var change = store.prepare(store.revision(), EMPTY);
    var calls = new AtomicInteger();
    assertThrows(
        java.nio.file.NoSuchFileException.class,
        () ->
            store.commit(
                change,
                lease,
                () -> {
                  if (calls.incrementAndGet() == 3) {
                    // Remove the staged file at the last check to make the real atomic move fail.
                    try (var paths = Files.newDirectoryStream(directory, ".presets-*.json.tmp")) {
                      Files.delete(paths.iterator().next());
                    } catch (IOException failure) {
                      throw new AssertionError(failure);
                    }
                  }
                  return true;
                }));
    assertEquals(SIGN, Files.readString(file));
    assertEquals(EMPTY, Files.readString(backup));
    assertEquals(1, registry.promptCount());
    try (var files = Files.list(directory)) {
      assertEquals(2, files.count());
    }
  }

  @Test
  void existingBackupSymlinkIsNeitherFollowedNorReplaced() throws IOException {
    var sibling = Files.writeString(directory.resolve("other"), "untouched");
    Files.createSymbolicLink(backup, sibling);
    var change = store.prepare(store.revision(), SIGN);
    assertThrows(IOException.class, () -> store.commit(change, lease, () -> true));
    assertTrue(Files.isSymbolicLink(backup));
    assertEquals("untouched", Files.readString(sibling));
    assertEquals(EMPTY, Files.readString(file));
    assertEquals(0, registry.promptCount());
  }

  @Test
  void stopDuringPreparationPreventsPublication() throws IOException {
    var change = store.prepare(store.revision(), SIGN);
    assertThrows(IllegalStateException.class, () -> store.commit(change, lease, lease::revoke));
    assertTrue(lease.closed());
    assertFalse(lease.revoke());
    assertEquals(EMPTY, Files.readString(file));
    assertEquals(0, registry.promptCount());
    assertFalse(Files.exists(backup));
  }

  @Test
  void stopWaitsForAFileSwapToFinishPublishingTheRegistry() throws Exception {
    var swapped = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    var stopping = new CountDownLatch(1);
    var blocked =
        new PresetRegistry(file.toFile(), null) {
          @Override
          public synchronized void publishReload(PresetSnapshot prepared) {
            swapped.countDown();
            try {
              if (!resume.await(10, TimeUnit.SECONDS))
                throw new AssertionError("publication timed out");
            } catch (InterruptedException interrupted) {
              throw new AssertionError(interrupted);
            }
            super.publishReload(prepared);
          }
        };
    var paired = new StudioPresetStore(blocked);
    var change = paired.prepare(paired.revision(), SIGN);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var publish =
          pool.submit(
              () -> {
                paired.commit(change, lease, () -> true);
                return null;
              });
      try {
        assertTrue(swapped.await(5, TimeUnit.SECONDS));
        assertEquals(SIGN, Files.readString(file));
        assertEquals(0, blocked.promptCount());
        var stop =
            pool.submit(
                () -> {
                  stopping.countDown();
                  return lease.revoke();
                });
        assertTrue(stopping.await(5, TimeUnit.SECONDS));
        assertThrows(TimeoutException.class, () -> stop.get(150, TimeUnit.MILLISECONDS));
        resume.countDown();
        assertTrue(stop.get(5, TimeUnit.SECONDS));
        assertEquals(1, blocked.promptCount());
        publish.get(5, TimeUnit.SECONDS);
      } finally {
        resume.countDown();
      }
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
  void publishesTheNetworkFieldsThatAServersOwnFileMayHave() throws IOException {
    var document =
        """
        {"prompts":[
          {"type":"server_ui","id":"where","prompt_text":"Where to?"},
          {"type":"player_ui","id":"who","prompt_text":"Who?","filter":"srvpvp;permduels.join;s"},
          {"type":"dialog","id":"send","title":"Send",
           "dialog_type":{"type":"confirmation","confirm_action":{"label":"Go"}},
           "base":{"inputs":[{"label":"Where to?","input_type":"server"}]}}],
         "post_commands":[],
         "approval_gates":[{"id":"ask","target":"{0}","message":"Trade?","network":true}]}
        """;
    var change = store.prepare(store.revision(), document);
    assertTrue(change.changesActions());
    store.commit(change, lease, () -> true);
    assertEquals(document, store.read().text());
    assertInstanceOf(ServerUiPrompt.class, registry.getPrompt("where").orElseThrow());
    assertTrue(registry.getApprovalGate("ask").orElseThrow().network());
  }

  @Test
  void sayingWhereACommandRunsIsRefusedInAServersOwnFile() throws IOException {
    var action = "\"command\":\"say hi\",\"execute_as\":\"console\",\"run_on\":\"proxy\"";
    var lists =
        List.of(
            "\"post_commands\":[{\"id\":\"a\",\"execution_policy\":\"on_complete\","
                + action
                + "}]",
            "\"post_commands\":[],\"approval_gates\":[{\"id\":\"a\",\"target\":\"{0}\",\"message\":\"?\","
                + "\"on_deny\":{"
                + action
                + "}}]",
            "\"post_commands\":[],\"conditional_post_commands\":[{\"id\":\"a\",\"condition\":\"{0} == 1\","
                + "\"execution_policy\":\"on_complete\",\"if_false\":{"
                + action
                + "}}]");
    for (var list : lists) {
      var document = "{\"prompts\":[]," + list + "}";
      var revision = store.revision();
      var refused =
          assertThrows(RuntimeException.class, () -> store.prepare(revision, document), list);
      // Studio shows this text in the browser.
      var message = store.validationMessage(refused);
      assertTrue(message.contains("in the plugin folder of the proxy"), message);
      assertFalse(message.contains(directory.toString()), message);

      Files.writeString(file, document);
      assertThrows(RuntimeException.class, store::read, list);
      assertEquals(document, Files.readString(file));
      Files.writeString(file, EMPTY);
    }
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
    assertThrows(IllegalArgumentException.class, () -> store.commit(change, lease, () -> true));
    assertEquals(EMPTY, Files.readString(target));
  }
}

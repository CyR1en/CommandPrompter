package dev.cyr1en.promptpaper.studio;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.StudioPresetStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StudioSessionTest {
  private static final String EMPTY = "{\"prompts\":[],\"post_commands\":[]}";
  private static final String ACTION =
      """
      {"prompts":[],"post_commands":[{"id":"greet","command":"say Welcome",
        "execution_policy":"on_complete","execute_as":"console"}]}
      """;
  private final List<String> sent = new ArrayList<>();
  private final List<String> logs = new ArrayList<>();
  private long time = 1;
  private boolean active = true;
  private Runnable duringRead = () -> {};
  private StudioSession session;
  private PresetRegistry registry;
  private String revision;
  private Path file;

  @BeforeEach
  void prepare(@TempDir Path directory) throws IOException {
    file = Files.writeString(directory.resolve("presets.json"), EMPTY);
    registry =
        new PresetRegistry(
            file.toFile(),
            null,
            () -> {
              duringRead.run();
              return TemplateSyntax.DEFAULT;
            });
    registry.reload();
    var store = new StudioPresetStore(registry);
    revision = store.revision();
    session =
        new StudioSession(
            store,
            "Paper 26.2",
            new StudioPresetStore.Lease(() -> active),
            sent::add,
            logs::add,
            () -> active = false,
            () -> time);
  }

  private JsonObject last(String type) {
    var event = JsonParser.parseString(sent.getLast().split("\n", 2)[0]).getAsJsonObject();
    assertEquals(type, event.get("type").getAsString());
    return event;
  }

  private String hello() {
    session.receive("hello");
    var code = last("verify").get("code").getAsString();
    assertTrue(code.matches("[0-9]{8}"));
    assertFalse(String.join("\n", logs).contains(code));
    assertFalse(String.join("\n", sent).contains("prompts"));
    return code;
  }

  private void pair() {
    session.approve(hello());
    assertEquals(revision, last("snapshot").get("revision").getAsString());
    assertEquals(EMPTY, sent.getLast().split("\n", 2)[1]);
  }

  private String review() {
    session.receive("save " + revision + "\n" + ACTION);
    return last("review").get("code").getAsString();
  }

  @Test
  void peerCannotReadOrSelfApproveEvenWithTheCorrectCode() {
    var code = hello();
    session.receive("approve " + code);
    session.approve(code);
    session.receive("read");
    assertFalse(active);
    assertFalse(String.join("\n", sent).contains("prompts"));
  }

  @Test
  void singleFailedAttemptConsumesLink() {
    var code = hello();
    session.approve("wrong");
    session.approve(code);
    assertFalse(active);
    assertEquals("denied", last("ended").get("reason").getAsString());
  }

  @Test
  void noLateApproval() {
    var code = hello();
    time += 120;
    session.approve(code);
    assertFalse(active);
    last("ended");
  }

  @Test
  void expiryDuringInitialReadNeverSendsTheFileOrAnnouncesAConnection() {
    var code = hello();
    duringRead = () -> time += 901;
    session.approve(code);
    assertFalse(active);
    assertEquals("expired", last("ended").get("reason").getAsString());
    assertEquals(2, sent.size());
    assertFalse(String.join("\n", sent).contains("prompts"));
    assertFalse(String.join("\n", logs).contains("Studio connected"));
  }

  @Test
  void revocationDuringRefreshNeverDisclosesTheNewSnapshot() {
    pair();
    sent.clear();
    duringRead = () -> active = false;
    session.receive("read");
    last("ended");
    assertEquals(1, sent.size());
    assertFalse(sent.getFirst().contains("prompts"));
  }

  @Test
  void actionReviewIsBoundToTheFileAndCannotBeReplayed() throws Exception {
    pair();
    var digest = review();
    assertEquals(EMPTY, Files.readString(file));
    assertEquals(0, registry.postCommandCount());
    session.apply("wrong");
    last("error");
    session.apply(digest);
    assertEquals(EMPTY, Files.readString(file));
    var nextCode = review();
    assertNotEquals(digest, nextCode);
    session.apply(digest);
    last("error");
    assertEquals(EMPTY, Files.readString(file));
    session.apply(review());
    var saved = last("saved").get("revision").getAsString();
    assertEquals(saved, new StudioPresetStore(registry).revision());
    assertEquals(ACTION, Files.readString(file));
    assertEquals(1, registry.postCommandCount());
    session.receive("save " + saved + "\n" + EMPTY);
    last("review");
    session.receive("cancel");
    session.apply(revision.substring(0, 12));
    assertEquals(ACTION, Files.readString(file));
    assertFalse(String.join("\n", logs).contains("say Welcome"));
  }

  @Test
  void previouslyUnloadedDiskActionsCannotBeActivatedByAPromptEdit() throws Exception {
    Files.writeString(file, ACTION);
    session.approve(hello());
    var snapshot = last("snapshot");
    assertTrue(snapshot.get("pendingActions").getAsBoolean());
    var changed =
        ACTION.replace(
            "\"prompts\":[]",
            "\"prompts\":[{\"type\":\"sign\",\"id\":\"p\",\"prompt_text\":\"Hello\"}]");
    session.receive("save " + snapshot.get("revision").getAsString() + "\n" + changed);
    last("review");
    assertEquals(0, registry.postCommandCount());
    assertEquals(ACTION, Files.readString(file));
  }

  @Test
  void timeoutsAndOverlappingEditsDiscardPendingReview() throws Exception {
    pair();
    var digest = review();
    time += 120;
    session.tick();
    last("error");
    session.apply(digest);
    assertEquals(EMPTY, Files.readString(file));
    digest = review();
    Files.writeString(file, EMPTY + "\n");
    session.apply(digest);
    last("conflict");
    session.receive("read");
    last("snapshot");
    Files.writeString(file, EMPTY);
    time += 5;
    session.tick();
    last("conflict");
    assertEquals(0, registry.postCommandCount());
  }

  @Test
  void rejectsInvalidPayloadAndUnknownOperations() throws Exception {
    pair();
    session.receive("save " + revision + "\n" + ACTION.replace("console", "unauthorized"));
    last("error");
    assertFalse(sent.getLast().contains(file.toString()));
    assertEquals(EMPTY, Files.readString(file));
    session.receive("exec some-command");
    last("ended");
    assertFalse(active);
  }

  @Test
  void idleTimeoutAndRevocationApplyToEveryWrite() throws Exception {
    pair();
    var digest = review();
    active = false;
    session.apply(digest);
    last("ended");
    assertEquals(EMPTY, Files.readString(file));
  }

  @Test
  void expiresWithoutActivity() {
    pair();
    time += 900;
    session.receive("touch");
    last("ended");
    assertFalse(active);
  }

  @Test
  void activityDoesNotOverrideAbsoluteTimeout() {
    pair();
    for (int i = 0; i < 5; i++) {
      time += 600;
      session.receive("touch");
      last("active");
    }
    time += 600;
    session.tick();
    assertFalse(active);
  }
}

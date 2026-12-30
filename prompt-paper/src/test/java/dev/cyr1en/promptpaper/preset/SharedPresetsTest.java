package dev.cyr1en.promptpaper.preset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.preset.SharedPresets.Status;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptpaper.util.Scheduler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** The network's presets.json beside the server's own one, from the greeting to the next start. */
class SharedPresetsTest extends MockBukkitTest {
  private static final String OWN = "{\"prompts\":[" + chat("own", "mine") + "]}";
  private static final String BROKEN = "{\"prompts\":[{\"type\":\"nonsense\",\"id\":\"a\"}]}";
  private static final Logger LOGGER = Logger.getLogger(PresetRegistry.class.getName());

  @TempDir Path folder;
  private final List<String> logged = new ArrayList<>();
  private final Handler console = console();
  private PresetRegistry registry;
  private PluginLogger log;
  private PlayerMock ann;

  @BeforeEach
  void startServer() throws Exception {
    Files.writeString(folder.resolve("presets.json"), OWN);
    LOGGER.addHandler(console);
    log = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(log);
    restart();
    ann = createPlayer("Ann");
  }

  @AfterEach
  void stopListening() {
    LOGGER.removeHandler(console);
  }

  private Handler console() {
    return new Handler() {
      @Override
      public void publish(LogRecord line) {
        logged.add(line.getMessage());
      }

      @Override
      public void flush() {}

      @Override
      public void close() {}
    };
  }

  private void restart() {
    registry = open();
    registry.reload();
    when(plugin.getPresetRegistry()).thenReturn(registry);
    new SharedPresetsDownload(plugin).register();
  }

  private PresetRegistry open() {
    return new PresetRegistry(
        folder.resolve("presets.json").toFile(), null, () -> config.templateSyntax());
  }

  private static String chat(String id, String text) {
    return "{\"type\":\"chat\",\"id\":\"%s\",\"prompt_text\":\"%s\",\"cancel\":{\"message\":\"m\",\"hover_message\":\"h\"}}"
        .formatted(id, text);
  }

  private static String post(String id, String more) {
    return "{\"id\":\"%s\",\"command\":\"say hi\",\"execution_policy\":\"on_complete\"%s}"
        .formatted(id, more);
  }

  private static String prompts(String... prompts) {
    return "{\"prompts\":[" + String.join(",", prompts) + "]}";
  }

  private static byte[] bytes(String file) {
    return file.getBytes(StandardCharsets.UTF_8);
  }

  private void greet(Player player, String file) {
    var hash = Message.presetsHash(bytes(file));
    network.link(player, new Message.Hello("lobby", player.getUniqueId(), hash, List.of()));
  }

  private void send(Player player, String file) {
    var all = bytes(file);
    int size = Message.PresetsPart.SIZE;
    int parts = Math.max(1, (all.length + size - 1) / size);
    for (int i = 0; i < parts; i++) {
      var part = Arrays.copyOfRange(all, i * size, Math.min((i + 1) * size, all.length));
      network.receive(player, new Message.PresetsPart(i, parts, part));
    }
  }

  /** What the proxy does once this server has asked. */
  private void share(Player player, String file) {
    greet(player, file);
    send(player, file);
  }

  private int asked() {
    return network.sent(Message.Presets.class).size();
  }

  private List<String> results() {
    return network.sent(Message.PresetsResult.class).stream()
        .map(Message.PresetsResult::problem)
        .toList();
  }

  private static String text(Optional<PromptDefinition> prompt) {
    return ((ChatPrompt) prompt.orElseThrow()).promptText();
  }

  private Path stored() {
    return folder.resolve("network-presets.json");
  }

  // ---- Getting the file ---------------------------------------------------------------------

  @Test
  void theSharedFileIsAddedToTheServersOwn() throws Exception {
    share(ann, prompts(chat("shared", "all")));

    assertEquals(Set.of("own", "shared"), registry.getPromptIds());
    assertEquals(List.of(""), results());
    assertEquals(prompts(chat("shared", "all")), Files.readString(stored()));
    assertEquals(OWN, Files.readString(folder.resolve("presets.json")));
  }

  /** Whoever copies a server's file to the proxy and edits it there still has the old presets. */
  @Test
  void theConsoleNamesSharedPresetsThatTheServersOwnOnesReplace() throws Exception {
    share(ann, prompts(chat("shared", "all")));
    assertEquals(List.of(), logged);

    share(ann, prompts(chat("own", "all"), chat("shared", "all")));
    assertEquals(List.of("own"), registry.replacedShared());
    assertEquals("mine", text(registry.getPrompt("own")));
    var said = "other presets for these ids, so the shared ones are not used here: ";
    assertEquals(1, logged.size());
    assertTrue(logged.getFirst().endsWith(said + "own"), logged.getFirst());

    registry.reload();
    assertEquals(1, logged.size(), "said again although nothing has changed");
    Files.writeString(
        folder.resolve("presets.json"), prompts(chat("own", "mine"), chat("shared", "mine")));
    registry.publishReload(registry.prepareReload());
    assertTrue(logged.getLast().endsWith(said + "own, shared"), logged.getLast());

    logged.clear();
    restart();
    assertEquals(1, logged.size(), "a start has to say it again");
    assertTrue(logged.getLast().endsWith(said + "own, shared"), logged.getLast());
  }

  @Test
  void proxiesWithDifferentFilesAreNamedOnce() {
    var bob = createPlayer("Bob");
    share(ann, prompts(chat("shared", "one")));
    share(bob, prompts(chat("shared", "two")));
    verify(log, never()).warn(anyString());
    server.getScheduler().performTicks(SharedPresetsDownload.SETTLED_TICKS + 1);
    verify(log).warn(contains("proxies with different presets.json files"));

    share(ann, prompts(chat("shared", "one")));
    server.getScheduler().performTicks(SharedPresetsDownload.SETTLED_TICKS + 1);
    verify(log).warn(anyString());
  }

  @Test
  void aProxyThatSharesNothingIsAnotherOneToo() {
    var bob = createPlayer("Bob");
    greet(bob, "");
    share(ann, prompts(chat("shared", "one")));
    server.getScheduler().performTicks(SharedPresetsDownload.SETTLED_TICKS + 1);
    verify(log).warn(contains("proxies with different presets.json files"));
  }

  @Test
  void aReloadOfOneProxyIsNotTakenForTwo() {
    var bob = createPlayer("Bob");
    share(ann, prompts(chat("shared", "old")));
    greet(bob, prompts(chat("shared", "old")));

    share(ann, prompts(chat("shared", "new")));
    greet(bob, prompts(chat("shared", "new")));
    server.getScheduler().performTicks(SharedPresetsDownload.SETTLED_TICKS + 1);
    verify(log, never()).warn(anyString());
  }

  @Test
  void aFileInManyPartsArrivesWhole() {
    var file = prompts(chat("shared", "x".repeat(200_000)));

    share(ann, file);

    assertTrue(registry.getPrompt("shared").isPresent());
  }

  @Test
  void twoPlayersWhoJoinAtOnceAskOnceAndBothGetAnAnswer() {
    var bob = createPlayer("Bob");
    var file = prompts(chat("shared", "all"));

    greet(ann, file);
    greet(bob, file);
    assertEquals(1, asked());
    assertEquals(List.of(), results());

    send(ann, file);
    assertEquals(1, asked());
    assertEquals(List.of("", ""), results());
  }

  /** On Folia, two proxies can each greet a player at the same time. */
  @Test
  void ofTwoFilesOfferedAtOnceTheLastOneIsFetched() throws Exception {
    var bob = createPlayer("Bob");
    var first = prompts(chat("shared", "first"));
    var last = prompts(chat("shared", "last"));
    var other = new Thread(() -> greet(bob, last));
    var offers = spy(registry);
    doAnswer(
            call -> {
              var answer = call.callRealMethod();
              other.start();
              // Until it is through, or waits for its turn.
              while (other.isAlive() && other.getState() != Thread.State.BLOCKED) Thread.sleep(1);
              return answer;
            })
        .when(offers)
        .offerShared(Message.presetsHash(bytes(first)));
    when(plugin.getPresetRegistry()).thenReturn(offers);
    when(plugin.getScheduler()).thenReturn(mock(Scheduler.class));
    greet(ann, first);
    other.join();
    when(plugin.getScheduler()).thenReturn(scheduler);
    send(bob, last);

    assertEquals("last", text(offers.getPrompt("shared")));
  }

  @Test
  void aServerThatHasTheFileDoesNotAskAgain() {
    var file = prompts(chat("shared", "all"));
    share(ann, file);

    greet(createPlayer("Bob"), file);

    assertEquals(1, asked());
    assertEquals(List.of("", ""), results());
  }

  @Test
  void anotherPlayersConnectionBringsTheFileWhenTheFirstOneDoesNot() {
    var bob = createPlayer("Bob");
    var file = prompts(chat("shared", "all"));
    greet(ann, file);
    greet(bob, file);
    network.standing(ann, Network.Standing.ABSENT);

    server.getScheduler().performTicks(SharedPresetsDownload.PATIENCE_TICKS + 1);
    assertEquals(2, asked());
    send(ann, file);
    assertTrue(registry.getPrompt("shared").isEmpty(), "Ann's connection is no longer asked");
    send(bob, file);

    assertTrue(registry.getPrompt("shared").isPresent());
  }

  @Test
  void onlyAConnectionThatWasOfferedTheSameFileIsTriedNext() {
    var bob = createPlayer("Bob");
    greet(ann, prompts(chat("shared", "all")));
    network.link(bob, "elsewhere");

    server.getScheduler().performTicks(SharedPresetsDownload.PATIENCE_TICKS + 1);

    assertEquals(1, asked());
  }

  @Test
  void aPlayerWhoRejoinsIsAskedAgain() {
    var file = prompts(chat("shared", "all"));
    greet(ann, file);
    network.receive(ann, new Message.PresetsPart(0, 2, new byte[10]));
    ann.disconnect();
    var rejoined = new TestPlayerMock(server, "Ann", ann.getUniqueId());
    server.addPlayer(rejoined);

    share(rejoined, file);

    assertEquals(2, asked());
    assertTrue(registry.getPrompt("shared").isPresent());
  }

  @Test
  void theSameGreetingDuringADownloadDoesNotDisturbIt() {
    var file = prompts(chat("shared", "x".repeat(40_000)));
    var all = bytes(file);
    greet(ann, file);
    network.receive(ann, new Message.PresetsPart(0, 2, Arrays.copyOf(all, 30_000)));

    greet(ann, file);
    network.receive(
        ann, new Message.PresetsPart(1, 2, Arrays.copyOfRange(all, 30_000, all.length)));

    assertEquals(List.of(""), results());
    send(ann, file);
    assertEquals(List.of(""), results(), "the second copy is not needed");
  }

  /** The proxy starts over with every connection when it reloads, and forgets what it was asked. */
  @Test
  void aProxyThatGreetsAgainDuringADownloadIsAskedAgain() {
    var file = prompts(chat("shared", "x".repeat(40_000)));
    greet(ann, file);
    network.receive(ann, new Message.PresetsPart(0, 2, Arrays.copyOf(bytes(file), 30_000)));
    server.getScheduler().performTicks(SharedPresetsDownload.PATIENCE_TICKS - 1);

    greet(ann, file);
    assertEquals(2, asked());
    server.getScheduler().performTicks(2);
    send(ann, file);

    assertEquals(List.of(""), results());
    assertTrue(registry.getPrompt("shared").isPresent());
  }

  @Test
  void afterPartsThatDoNotFitTogetherAnotherConnectionIsTried() {
    var bob = createPlayer("Bob");
    var file = prompts(chat("shared", "all"));
    greet(ann, file);
    greet(bob, file);
    network.receive(ann, new Message.PresetsPart(1, 2, bytes(file)));
    assertEquals(2, asked());
    assertEquals(Set.of("own"), registry.getPromptIds());

    send(bob, file);

    assertEquals(Set.of("own", "shared"), registry.getPromptIds());
    assertEquals(List.of("", ""), results());
  }

  private void assertDidNotArrive() {
    assertEquals(List.of("the file did not arrive"), results());
    verify(log).warn(contains("did not arrive"));
    assertEquals(Set.of("own"), registry.getPromptIds());
    assertFalse(Files.exists(stored()));
    assertEquals(Status.MISSING, registry.sharedStatus());
  }

  @Test
  void aGreetingIsAnsweredWhenAPartIsMissing() {
    var file = prompts(chat("shared", "all"));
    greet(ann, file);
    network.receive(ann, new Message.PresetsPart(1, 2, bytes(file)));

    assertDidNotArrive();
    share(ann, file);
    assertEquals(List.of("the file did not arrive", ""), results());
  }

  @Test
  void aGreetingIsAnsweredWhenNothingComes() {
    greet(ann, prompts(chat("shared", "all")));
    assertEquals(List.of(), results());

    server.getScheduler().performTicks(SharedPresetsDownload.PATIENCE_TICKS + 1);

    assertDidNotArrive();
  }

  @Test
  void anEndlessFileIsDropped() {
    greet(ann, "never complete");
    for (int i = 0; i < 40; i++) {
      network.receive(ann, new Message.PresetsPart(i, 1_000, new byte[30_000]));
    }

    assertDidNotArrive();
  }

  @Test
  void aFileOtherThanTheOneAnnouncedIsNotUsed() {
    greet(ann, prompts(chat("shared", "all")));
    send(ann, prompts(chat("other", "all")));

    assertDidNotArrive();
  }

  /** After a reload, the proxy may have another one by the time it hears this. */
  @Test
  void theProxyHearsWhichFileAnAnswerIsAbout() {
    var files = List.of(prompts(chat("shared", "all")), "{ broken", prompts());
    for (var file : files) share(ann, file);
    greet(ann, files.getFirst());
    server.getScheduler().performTicks(SharedPresetsDownload.PATIENCE_TICKS + 1);

    var about =
        Stream.of(files.get(0), files.get(1), files.get(2), files.get(0))
            .map(file -> Message.presetsHash(bytes(file)))
            .toList();
    var answers = network.sent(Message.PresetsResult.class);
    assertEquals(about, answers.stream().map(Message.PresetsResult::presets).toList());
    assertEquals("the file did not arrive", answers.getLast().problem());
  }

  @Test
  void aFileThatIsOutOfDateWhenItIsReadyIsNotUsed() {
    var old = prompts(chat("shared", "old"));
    registry.offerShared(Message.presetsHash(bytes(old)));
    registry.offerShared(Message.presetsHash(bytes(prompts(chat("shared", "new")))));

    registry.useShared(bytes(old));

    assertEquals(Set.of("own"), registry.getPromptIds());
    assertFalse(Files.exists(stored()));
  }

  @Test
  void aGreetingDoesNotWaitForAFileThatIsBeingWritten() throws Exception {
    var writing = new CountDownLatch(1);
    var greeted = new CountDownLatch(1);
    // Files are written while the registry itself is locked.
    var writer =
        Thread.ofPlatform()
            .start(
                () -> {
                  synchronized (registry) {
                    writing.countDown();
                    try {
                      greeted.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                      Thread.currentThread().interrupt();
                    }
                  }
                });
    writing.await();

    greet(ann, prompts(chat("shared", "all")));
    registry.sharedStatus();

    assertTrue(writer.isAlive(), "the greeting waited until the file was written");
    greeted.countDown();
    writer.join();
  }

  // ---- Restarts, changes and mistakes ---------------------------------------------------------

  @Test
  void afterARestartWithoutAProxyTheSharedPresetsStillWork() {
    share(ann, prompts(chat("shared", "all")));

    restart();

    assertEquals(Set.of("own", "shared"), registry.getPromptIds());
    assertEquals(Status.USED, registry.sharedStatus());
  }

  @Test
  void aStoredFileCutInHalfDoesNotStopTheServerAndIsReplaced() throws Exception {
    var file = prompts(chat("shared", "all"));
    share(ann, file);
    Files.writeString(stored(), file.substring(0, file.length() / 2));

    restart();
    assertEquals(Set.of("own"), registry.getPromptIds());

    share(ann, file);
    assertEquals(Set.of("own", "shared"), registry.getPromptIds());
    assertEquals(file, Files.readString(stored()));
  }

  @Test
  void aChangedFileReplacesTheOldOne() {
    share(ann, prompts(chat("shared", "old"), chat("gone", "old")));
    share(ann, prompts(chat("shared", "new")));

    assertEquals(Set.of("own", "shared"), registry.getPromptIds());
    assertEquals("new", text(registry.getPrompt("shared")));
  }

  @Test
  void anOpenSessionKeepsThePresetsItStartedWith() {
    share(ann, prompts(chat("shared", "old")));
    var engine = new PromptEngine(plugin, scheduler, null);
    engine.interceptResult(ann, "say <@shared>");

    share(ann, prompts(chat("other", "new")));

    var session = engine.getInceptionArtifacts(ann.getUniqueId()).orElseThrow().presetSnapshot();
    assertEquals("old", text(session.getPrompt("shared")));
    assertTrue(registry.getPrompt("shared").isEmpty());
  }

  @Test
  void aFileWithAMistakeKeepsTheCopyThatWorkedAndSaysWhy() throws Exception {
    var good = prompts(chat("shared", "all"));
    share(ann, good);
    share(ann, BROKEN);

    assertEquals(Set.of("own", "shared"), registry.getPromptIds());
    assertEquals(good, Files.readString(stored()));
    assertEquals(Status.REFUSED, registry.sharedStatus());
    var problem = results().getLast();
    assertTrue(problem.contains("prompts[0]"), problem);
    verify(log).warn(contains("prompts[0]"));

    greet(createPlayer("Bob"), BROKEN);
    assertEquals(2, asked(), "a file with a known mistake is not fetched again");
    assertEquals(problem, results().getLast());
  }

  @Test
  void twoSharedPresetsWithOneIdAreAMistake() {
    share(
        ann,
        "{\"prompts\":["
            + chat("a", "x")
            + "],\"post_commands\":["
            + post("a", ",\"execute_as\":\"player\"")
            + "]}");

    assertTrue(results().getLast().contains("collides"), results().getLast());
    assertEquals(Set.of("own"), registry.getPromptIds());
  }

  @Test
  void aNetworkThatStopsSharingRemovesTheCopy() {
    share(ann, prompts(chat("shared", "all")));
    network.link(ann, "lobby");

    assertEquals(Set.of("own"), registry.getPromptIds());
    assertFalse(Files.exists(stored()));
    assertEquals("", results().getLast());
    assertEquals(Status.NONE, registry.sharedStatus());
  }

  // ---- Two files, one registry ----------------------------------------------------------------

  @Test
  void theServersOwnPresetWinsWhateverKindItIs() {
    share(ann, "{\"prompts\":[" + chat("own", "theirs") + "]}");
    assertEquals("mine", text(registry.getPrompt("own")));

    share(ann, "{\"post_commands\":[" + post("own", ",\"execute_as\":\"player\"") + "]}");
    assertTrue(registry.getPostCommand("own").isEmpty());
    assertTrue(registry.getPrompt("own").isPresent());
  }

  /** What /cmdp reload does with the presets, and the greeting that is handled again after it. */
  private void reload(TemplateSyntax syntax, String offered) {
    var prepared = registry.prepareReload();
    registry.publishReload(prepared);
    when(config.templateSyntax()).thenReturn(syntax);
    registry.mergeShared();
    greet(ann, offered);
  }

  @Test
  void aServerWithItsOwnTemplateSyntaxUsesOnlyItsOwnPresetsUntilThatIsRepaired() {
    var file = prompts(chat("shared", "all"));
    var custom = new TemplateSyntax("[", "]", ":", "\\");
    reload(custom, file);
    assertEquals(0, asked());
    assertTrue(results().getLast().contains("Syntax.Template"), results().getLast());
    assertEquals(Status.OWN_SYNTAX, registry.sharedStatus());

    reload(TemplateSyntax.DEFAULT, file);
    assertEquals(1, asked());
    assertEquals(Status.MISSING, registry.sharedStatus());
    send(ann, file);
    assertEquals("", results().getLast());
    assertEquals(Set.of("own", "shared"), registry.getPromptIds());
    assertEquals(Status.USED, registry.sharedStatus());

    reload(custom, file);
    assertTrue(results().getLast().contains("Syntax.Template"), results().getLast());
    assertEquals(Set.of("own"), registry.getPromptIds());

    reload(TemplateSyntax.DEFAULT, file);
    assertEquals("", results().getLast());
    assertEquals(1, asked(), "the file is still here");
    assertEquals(Set.of("own", "shared"), registry.getPromptIds());
  }

  @Test
  void aReloadKeepsTheSharedPresetsAndDoesNotReadTheStoredCopyAgain() throws Exception {
    var old = prompts(chat("shared", "old"));
    var current = prompts(chat("shared", "new"));
    share(ann, old);
    share(ann, current);
    // As if the disk had been full when the new file came.
    Files.writeString(stored(), old);
    Files.writeString(folder.resolve("presets.json"), prompts(chat("own2", "x")));

    reload(TemplateSyntax.DEFAULT, current);

    assertEquals(Set.of("own2", "shared"), registry.getPromptIds());
    assertEquals("new", text(registry.getPrompt("shared")));
    assertEquals(Status.USED, registry.sharedStatus());
  }

  @Test
  void aFileThatArrivesDuringAReloadOrAnEditDisturbsNeither() throws Exception {
    var studio = new StudioPresetStore(registry);
    var change = studio.prepare(studio.revision(), "{\"prompts\":[],\"post_commands\":[]}");
    share(ann, prompts(chat("shared", "all")));
    studio.commit(change, new StudioPresetStore.Lease(() -> true), () -> true);
    assertEquals(Set.of("shared"), registry.getPromptIds());

    var prepared = registry.prepareReload();
    share(ann, prompts(chat("shared2", "all")));
    registry.publishReload(prepared);
    assertEquals(Set.of("shared2"), registry.getPromptIds());
  }

  // ---- Editing --------------------------------------------------------------------------------

  @Test
  void aSharedPresetCannotBeEditedHereButCanBeReplaced() throws Exception {
    var file = prompts(chat("shared", "all"));
    share(ann, file);
    var definition = JsonParser.parseString(chat("shared", "here")).getAsJsonObject();

    for (var edit : List.of(PresetRegistry.Edit.UPDATE, PresetRegistry.Edit.REMOVE)) {
      var refusal =
          assertThrows(
              IllegalArgumentException.class,
              () -> registry.editPrompt(edit, "shared", definition));
      assertTrue(refusal.getMessage().contains("on the proxy"), refusal.getMessage());
    }
    registry.editPrompt(PresetRegistry.Edit.ADD, "shared", definition);
    assertEquals("here", text(registry.getPrompt("shared")));
    assertEquals(file, Files.readString(stored()));

    registry.editPrompt(PresetRegistry.Edit.REMOVE, "shared", new JsonObject());
    assertEquals("all", text(registry.getPrompt("shared")));
  }

  @Test
  void studioSeesOnlyTheServersOwnPresets() throws Exception {
    share(
        ann,
        "{\"post_commands\":["
            + post("log", ",\"execute_as\":\"console\",\"run_on\":\"proxy\"")
            + "]}");
    var document = new StudioPresetStore(registry).read();

    assertEquals(OWN, document.text());
    assertFalse(document.pendingActions(), "a shared command is no unpublished change here");
  }

  // ---- run_on in a file -------------------------------------------------------------------------

  private static final String CONDITIONAL =
      "{\"conditional_post_commands\":[{\"id\":\"c\",\"condition\":\"1 == 1\","
          + "\"execution_policy\":\"on_complete\",\"%s\":{\"command\":\"say hi\","
          + "\"execute_as\":\"console\",\"run_on\":\"%s\"}}]}";
  private static final String GATE =
      "{\"approval_gates\":[{\"id\":\"g\",\"target\":\"{0}\",\"message\":\"ok?\",\"on_deny\":"
          + "{\"command\":\"say no\",\"execute_as\":\"console\",\"run_on\":\"%s\"}}]}";

  @Test
  void runOnIsReadOnEveryKindOfAction() {
    for (var where : List.of("proxy", "{2.server}")) {
      share(
          ann,
          "{\"post_commands\":["
              + post("p", ",\"execute_as\":\"console\",\"run_on\":\"" + where + "\"")
              + "]}");
      assertEquals(where, runOn("post_commands/p"));
      share(ann, CONDITIONAL.formatted("if_true", where));
      assertEquals(where, runOn("conditional_post_commands/c/if_true"));
      share(ann, CONDITIONAL.formatted("if_false", where));
      assertEquals(where, runOn("conditional_post_commands/c/if_false"));
      share(ann, GATE.formatted(where));
      assertEquals(where, runOn("approval_gates/g/on_deny"));
    }
  }

  private String runOn(String path) {
    assertEquals("", results().getLast());
    assertEquals(Set.of(path), registry.shared().elsewhere().keySet());
    return registry.shared().elsewhere().get(path).runOn().toString();
  }

  @Test
  void runOnInTheServersOwnFileIsAnErrorThatNamesTheFile() throws Exception {
    var file = folder.resolve("presets.json");
    for (var json :
        List.of(
            "{\"post_commands\":["
                + post("p", ",\"execute_as\":\"console\",\"run_on\":\"proxy\"")
                + "]}",
            CONDITIONAL.formatted("if_true", "proxy"),
            CONDITIONAL.formatted("if_false", "{0.server}"),
            GATE.formatted("proxy"))) {
      Files.writeString(file, json);
      var error = assertThrows(PresetRegistry.PresetLoadException.class, registry::reload, json);
      assertTrue(error.getMessage().contains("run_on"), error.getMessage());
      assertTrue(error.getMessage().contains(file.toString()), error.getMessage());
      assertEquals(Set.of("own"), registry.getPromptIds());
    }
  }

  @Test
  void aRunOnThatNobodyCanFollowIsAMistake() {
    for (var more :
        List.of(
            ",\"execute_as\":\"player\",\"run_on\":\"{0.server}\"",
            ",\"execute_as\":\"console\",\"run_on\":\"lobby\"",
            ",\"execute_as\":\"console\",\"run_on\":\"{player.server}\"",
            ",\"execute_as\":\"console\",\"run_on\":7")) {
      share(ann, "{\"post_commands\":[" + post("p", more) + "]}");
      assertTrue(results().getLast().contains("run_on"), more + ": " + results().getLast());
    }
    assertTrue(registry.shared().elsewhere().isEmpty());
  }

  @Test
  void theSchemaAcceptsTheSameRunOnAsTheParser() throws Exception {
    var schema =
        JsonParser.parseString(Files.readString(Path.of("../schema/presets.schema.json")))
            .getAsJsonObject()
            .getAsJsonObject("$defs");
    var onDeny =
        schema
            .getAsJsonObject("approvalGate")
            .getAsJsonObject("properties")
            .getAsJsonObject("on_deny");
    for (var action :
        List.of(
            schema.getAsJsonObject("postCommand"),
            schema.getAsJsonObject("trustedPresetAction"),
            onDeny)) {
      var pattern =
          action
              .getAsJsonObject("properties")
              .getAsJsonObject("run_on")
              .get("pattern")
              .getAsString();
      for (var text :
          List.of("proxy", "{0.server}", "{12.server}", "Proxy", "{0}", "{0.uuid}", "", " proxy")) {
        boolean parses = true;
        try {
          RunOn.parse(text);
        } catch (IllegalArgumentException e) {
          parses = false;
        }
        assertEquals(parses, java.util.regex.Pattern.compile(pattern).matcher(text).find(), text);
      }
      // The parser refuses a player on another server, and an editor should mark it too.
      assertEquals(
          JsonParser.parseString(
              "{\"required\":[\"run_on\"],"
                  + "\"properties\":{\"run_on\":{\"not\":{\"const\":\"proxy\"}}}}"),
          action.get("if"));
      assertEquals(
          JsonParser.parseString("{\"properties\":{\"execute_as\":{\"const\":\"console\"}}}"),
          action.get("then"));
    }
  }
}

package dev.cyr1en.promptpaper.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalMatchers.and;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.ParserConfig;
import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.RunResult;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.Network.Standing;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.testutil.MockEntityScheduler;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptpaper.util.PluginLogger;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

/** This server's half, spoken to by the bare other half of the conversation. */
class ProxyLinkTest extends MockBukkitTest {
  private static final byte[] KEY = Link.key("secret");
  private static final UUID BOB = UUID.randomUUID();

  @TempDir Path data;
  private ProxyLink link;
  private PluginLogger log;
  private final Set<Player> vanished = new HashSet<>();

  /** One player's connection as the proxy sees it. */
  private static final class Wire {
    final TestPlayerMock player;
    final List<byte[]> sent = Collections.synchronizedList(new ArrayList<>());
    Link proxy;

    Wire(TestPlayerMock player) {
      this.player = player;
      player.onPluginMessage(sent::add);
    }

    void greet() throws IOException {
      greet(KEY, player.getUniqueId());
    }

    /** Starts a new conversation. */
    void greet(byte[] key, UUID id) throws IOException {
      proxy = Link.fromProxy(key);
      deliver(proxy.hello(new Message.Hello("lobby", id, Message.NO_PRESETS, List.of("server"))));
    }

    void deliver(byte[] frame) {
      TestProxy.deliver(player, frame);
    }

    byte[] say(Message message) {
      var frames = new ArrayList<byte[]>();
      assertTrue(proxy.send(message, frames::add));
      deliver(frames.getFirst());
      return frames.getFirst();
    }

    /** What the server said since the last time, as far as the proxy accepts it. */
    List<Message> heard() throws IOException {
      var heard = new ArrayList<Message>();
      for (var frame : sent) {
        var message = proxy.open(frame);
        assertNotNull(message, "the proxy would drop this");
        heard.add(message);
      }
      sent.clear();
      return heard;
    }

    Message.State state() throws IOException {
      var heard = heard();
      assertEquals(1, heard.size(), heard::toString);
      return (Message.State) heard.getFirst();
    }
  }

  @BeforeEach
  void startLink() throws IOException {
    when(plugin.getDataFolder()).thenReturn(data.toFile());
    when(promptConfig.skullNameFormat()).thenReturn("%s");
    hooks.replace(VanishProvider.class, vanished::contains);
    log = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(log);
    key("secret");
    link = new ProxyLink(plugin);
    link.start();
  }

  private void key(String text) throws IOException {
    Files.writeString(data.resolve("network.key"), text);
  }

  private Wire connect(String name) {
    return new Wire((TestPlayerMock) createPlayer(name));
  }

  private Wire linked(String name) throws IOException {
    var wire = connect(name);
    wire.greet();
    wire.state();
    return wire;
  }

  private CompletableFuture<Optional<RunResult>> run(Wire wire, String line) {
    return link.ask(
        wire.player,
        Network.COMMAND,
        RunResult.class,
        id -> new Message.Run(id, line, Message.Orders.NONE));
  }

  /** What the question came to. A test that waited for it would never fail. */
  private static <R> R now(CompletableFuture<R> asked) {
    assertTrue(asked.isDone(), "still open");
    return asked.join();
  }

  private static RunResult accepted(long request) {
    return new RunResult(request, Message.Outcome.ACCEPTED, "");
  }

  // ---- Speaking only when greeted -----------------------------------------------------------

  @Test
  void aServerThatIsNotGreetedSendsNothing() {
    var ann = connect("Ann");
    var asked = run(ann, "server lobby");
    assertFalse(link.tell(ann.player, new Message.Presets()));
    vanished.add(ann.player);
    link.refresh(ann.player);
    link.reload();
    ann.deliver(new byte[] {Message.PROMPT, 1, 2, 3});
    ann.deliver(new byte[0]);
    performTicks(2 * 60 * 20);

    assertEquals(Optional.empty(), now(asked));
    assertTrue(ann.sent.isEmpty());
    assertEquals(Standing.ABSENT, link.standing(ann.player.getUniqueId()));
    assertEquals(Optional.empty(), link.greeting(ann.player.getUniqueId()));
    assertEquals(ProxyLink.Contact.SILENT, link.contact());
  }

  @Test
  void theChannelIsOpenBothWaysFromStartToStop() {
    var messenger = server.getMessenger();
    assertTrue(messenger.isOutgoingChannelRegistered(plugin, Link.CHANNEL));
    assertTrue(messenger.isIncomingChannelRegistered(plugin, Link.CHANNEL));
    link.stop();
    assertFalse(messenger.isOutgoingChannelRegistered(plugin, Link.CHANNEL));
    assertFalse(messenger.isIncomingChannelRegistered(plugin, Link.CHANNEL));
  }

  @Test
  void stoppingLeavesNoQuestionOpen() throws IOException {
    var ann = linked("Ann");
    var asked = run(ann, "server lobby");
    link.stop();
    assertEquals(Optional.empty(), now(asked));
    assertEquals(Standing.ABSENT, link.standing(ann.player.getUniqueId()));
  }

  @Test
  void nothingIsSentWhileThePluginIsBeingDisabled() throws IOException {
    var ann = linked("Ann");
    when(plugin.isEnabled()).thenReturn(false);
    assertFalse(link.tell(ann.player, new Message.Presets()));
    assertEquals(Optional.empty(), now(run(ann, "server lobby")));
  }

  /** By {@code onDisable} it is too late: Bukkit refuses the messages of the plugin then. */
  @Test
  void thePluginSaysGoodbyeWhenItIsDisabled() throws IOException {
    var ann = linked("Ann");
    var bob = connect("Bob");
    var events = server.getPluginManager();
    events.callEvent(new PluginDisableEvent(MockBukkit.createMockPlugin()));
    assertTrue(ann.sent.isEmpty(), "another plugin");

    events.callEvent(new PluginDisableEvent(plugin));
    var off = new Message.Refuse(Link.VERSION, Message.Refuse.Reason.SWITCHED_OFF);
    assertEquals(List.of(off), ann.heard());
    assertTrue(bob.sent.isEmpty(), "never greeted");
    assertEquals(Standing.ABSENT, link.standing(ann.player.getUniqueId()));
  }

  // ---- The greeting -------------------------------------------------------------------------

  @Test
  void aGreetingIsAnsweredWithHowThePlayerLooks() throws Exception {
    var ann = connect("Ann");
    var profile = ann.player.getPlayerProfile();
    var textures = profile.getTextures();
    textures.setSkin(URI.create("https://textures.minecraft.net/texture/abc123").toURL());
    profile.setTextures(textures);
    ann.player.setPlayerProfile(profile);
    var papi = mockPlaceholders();
    when(papi.expand(ann.player, "<red>%vault_prefix% Ann")).thenReturn("<red>[Admin] Ann");
    when(promptConfig.skullNameFormat()).thenReturn("<red>%vault_prefix% %s");
    when(config.parserConfig()).thenReturn(new ParserConfig("[", "]", "\\"));
    ann.greet();

    assertEquals(new Message.State(true, "abc123", "<red>[Admin] Ann", "[", "]"), ann.state());
    assertEquals(Standing.LINKED, link.standing(ann.player.getUniqueId()));
    assertEquals("lobby", link.greeting(ann.player.getUniqueId()).orElseThrow().server());
    assertEquals(ProxyLink.Contact.LINKED, link.contact());
  }

  @Test
  void aNameThatIsTooLongIsLeftToTheProxy() throws IOException {
    when(promptConfig.skullNameFormat()).thenReturn("x".repeat(147) + "%s");
    var ann = connect("Ann");
    ann.greet();
    assertEquals("x".repeat(147) + "Ann", ann.state().label());
    var anna = connect("Anna");
    anna.greet();
    assertEquals("", anna.state().label());
  }

  @Test
  void aVanishedPlayerIsNeverReportedAsShown() throws IOException {
    var ann = connect("Ann");
    vanished.add(ann.player);
    ann.greet();
    assertFalse(ann.state().shown());
  }

  @Test
  void aGreetingThatCannotBeCheckedIsExplainedOnce() throws IOException {
    key("other");
    link.reload();
    for (var name : List.of("Ann", "Bob")) {
      var wire = connect(name);
      wire.greet();
      assertEquals(1, wire.sent.size());
      assertTrue(Link.isNoKey(wire.sent.getFirst()));
      assertEquals(Standing.ABSENT, link.standing(wire.player.getUniqueId()));
      assertFalse(link.tell(wire.player, new Message.Presets()));
    }
    verify(log, times(1)).warn(contains("Copy network.key"));
    link.reload();
    verify(log, times(2)).warn(contains("Copy network.key"));
    assertEquals(ProxyLink.Contact.WRONG_KEY, link.contact());
  }

  @Test
  void aServerWithoutAnyKeySaysSo() throws IOException {
    Files.delete(data.resolve("network.key"));
    link.reload();
    var ann = connect("Ann");
    ann.greet();
    assertTrue(Link.isNoKey(ann.sent.getFirst()));
    verify(log)
        .warn(and(contains("there is no network key here"), contains("Without a proxy, ignore")));
  }

  @Test
  void aRepeatedGreetingIsNotAnsweredAgain() throws IOException {
    var ann = connect("Ann");
    ann.proxy = Link.fromProxy(KEY);
    var greeting =
        ann.proxy.hello(
            new Message.Hello(
                "lobby", ann.player.getUniqueId(), Message.NO_PRESETS, List.of("server")));
    ann.deliver(greeting);
    ann.state();
    var asked = run(ann, "server lobby");
    ann.sent.clear();
    ann.deliver(greeting.clone());
    assertTrue(ann.sent.isEmpty());
    assertFalse(asked.isDone());
  }

  @Test
  void aForgedGreetingDoesNotEndTheLink() throws IOException {
    var ann = linked("Ann");
    var real = ann.proxy;
    ann.greet(Link.key("guessed"), ann.player.getUniqueId());
    assertTrue(ann.sent.isEmpty());
    ann.proxy = real;
    assertTrue(link.tell(ann.player, new Message.Presets()));
    assertEquals(List.of(new Message.Presets()), ann.heard());
    link.reload();
    assertEquals("Ann", ann.state().label(), "the real greeting is the one that is remembered");
  }

  /** A client can send as many greetings as it likes, and placeholders can be slow. */
  @Test
  void onlyAGreetingThatWillBeLinkedReadsThePlayersName() throws IOException {
    var papi = mockPlaceholders();
    when(papi.expand(any(), any())).thenAnswer(call -> call.getArgument(1));
    var ann = connect("Ann");
    ann.deliver(new byte[] {Message.HELLO});
    ann.greet(Link.key("guessed"), ann.player.getUniqueId());
    ann.greet(KEY, UUID.randomUUID());
    when(config.networkEnabled()).thenReturn(false);
    ann.greet();
    verify(papi, never()).expand(any(), any());

    when(config.networkEnabled()).thenReturn(true);
    ann.greet();
    verify(papi).expand(any(), any());
  }

  /** Its player would be missing from every list and menu of the network, also from staff's. */
  @Test
  void aClientThatDoesNotListenDoesNotSilenceTheServer() throws IOException {
    var ann = linked("Ann");
    ann.player.stopListening(Link.CHANNEL);
    assertTrue(link.tell(ann.player, new Message.Presets()));
    assertEquals(List.of(new Message.Presets()), ann.heard());

    var bob = connect("Bob");
    bob.player.stopListening(Link.CHANNEL);
    bob.greet();
    assertEquals("Bob", bob.state().label());
  }

  @Test
  void onlyAGreetingThatWillBeLinkedOpensTheChannel() throws IOException {
    var ann = connect("Ann");
    ann.player.stopListening(Link.CHANNEL);
    ann.greet(Link.key("guessed"), ann.player.getUniqueId());
    ann.greet(KEY, UUID.randomUUID());
    assertTrue(ann.sent.isEmpty());
    assertEquals(Set.of(), ann.player.channels());
  }

  @Test
  void aChannelThatCannotBeOpenedAgainIsReportedOnce() throws IOException {
    var logger = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    for (var name : List.of("Ann", "Bob")) {
      var client = linked(name);
      client.player.lockChannels();
      client.player.stopListening(Link.CHANNEL);
    }
    verify(logger).warn(contains("cannot open it"), any(), any());
  }

  // ---- Reload and greeting again ------------------------------------------------------------

  @Test
  void aKeyThatWasFixedTakesEffectWithoutTheProxy() throws IOException {
    key("other");
    link.reload();
    var ann = connect("Ann");
    ann.greet();
    ann.sent.clear();

    key(" secret\n");
    link.reload();
    ann.state();
    assertEquals(Standing.LINKED, link.standing(ann.player.getUniqueId()));
  }

  @Test
  void theNumbersGoOnWhenTheSameGreetingIsAnsweredAgain() throws IOException {
    link.on(
        Message.RunHere.class, (player, run) -> link.tell(player, new Message.RanHere(1, false)));
    var ann = linked("Ann");
    var old = ann.say(new Message.RunHere(1, 0, BOB, "tpa Bob", false));
    assertEquals(List.of(new Message.RanHere(1, false)), ann.heard());

    link.reload();
    ann.state();
    when(config.networkEnabled()).thenReturn(false);
    link.reload();
    var off = new Message.Refuse(Link.VERSION, Message.Refuse.Reason.SWITCHED_OFF);
    assertEquals(List.of(off), ann.heard());
    assertFalse(link.tell(ann.player, new Message.Presets()));
    assertEquals(ProxyLink.Contact.SWITCHED_OFF, link.contact());

    when(config.networkEnabled()).thenReturn(true);
    link.reload();
    ann.state();
    ann.deliver(old);
    assertTrue(ann.sent.isEmpty(), "what was heard before the reload still counts");
    ann.say(new Message.RunHere(1, 0, BOB, "tpa Bob", false));
    assertEquals(List.of(new Message.RanHere(1, false)), ann.heard());
  }

  /** The proxy believes what was signed last, so it would go on showing a player who vanishes. */
  @Test
  void aLinkThatLosesItsKeySaysGoodbye() throws IOException {
    var ann = linked("Ann");
    key("other");
    link.reload();
    assertTrue(Link.isNoKey(ann.sent.removeLast()));
    var off = new Message.Refuse(Link.VERSION, Message.Refuse.Reason.SWITCHED_OFF);
    assertEquals(List.of(off), ann.heard());

    key("secret");
    link.reload();
    ann.state();
  }

  @Test
  void aReloadReportsNewTagCharactersAndKeepsQuestionsOpen() throws IOException {
    var ann = linked("Ann");
    var asked = run(ann, "server lobby");
    var question = (Message.Run) ann.heard().getFirst();
    when(config.parserConfig()).thenReturn(new ParserConfig("[", "]", "\\"));
    link.reload();
    assertEquals("[", ann.state().open());
    ann.say(accepted(question.request()));
    assertEquals(accepted(question.request()), now(asked).orElseThrow());
  }

  @Test
  void theHandlerOfAGreetingRunsAgainAfterAReloadIfTheLinkIsOn() throws IOException {
    var greeted = new ArrayList<String>();
    link.on(
        Message.Hello.class,
        (player, hello) -> {
          greeted.add(hello.server());
          var answer = new Message.PresetsResult(hello.presets(), "reload " + greeted.size());
          assertTrue(link.tell(player, answer));
        });
    var ann = connect("Ann");
    ann.greet();
    ann.sent.clear();
    link.reload();
    var last = assertInstanceOf(Message.PresetsResult.class, ann.heard().getLast());
    assertEquals("reload 2", last.problem());

    when(config.networkEnabled()).thenReturn(false);
    link.reload();
    assertEquals(List.of("lobby", "lobby"), greeted);
  }

  @Test
  void anErrorForOnePlayerDoesNotStopTheReloadForTheOthers() throws IOException {
    var failed = new HashSet<Player>();
    link.on(
        Message.Hello.class,
        (player, hello) -> {
          if (failed.add(player)) return;
          throw new IllegalStateException("broken");
        });
    var wires = List.of(linked("Ann"), linked("Bob"), linked("Cleo"));
    link.reload();
    for (var wire : wires) wire.state();
  }

  @Test
  void aNewGreetingLeavesOpenQuestionsUnanswered() throws IOException {
    var ann = linked("Ann");
    var asked = run(ann, "server lobby");
    var question = (Message.Run) ann.heard().getFirst();
    ann.greet();
    assertEquals(Optional.empty(), now(asked));
    ann.state();

    var next = run(ann, "server lobby");
    ann.say(accepted(question.request()));
    assertFalse(next.isDone(), "an answer to the old question is not one to the new");
  }

  @Test
  void theHandlerOfAGreetingCanAlreadyAsk() throws IOException {
    var answers = new ArrayList<CompletableFuture<Optional<RunResult>>>();
    var ann = connect("Ann");
    link.on(Message.Hello.class, (player, hello) -> answers.add(run(ann, hello.server())));
    ann.greet();
    var heard = ann.heard();
    assertEquals(2, heard.size());
    ann.say(accepted(((Message.Run) heard.get(1)).request()));
    assertTrue(now(answers.getFirst()).isPresent());
  }

  // ---- Forged, repeated, reflected ----------------------------------------------------------

  @Test
  void onlyWhatTheProxySaidInThisConversationIsRead() throws IOException {
    var ann = linked("Ann");
    var bob = linked("Bob");
    var lines = new ArrayList<String>();
    link.on(Message.RunHere.class, (player, run) -> lines.add(player.getName() + run.line()));

    var frame = ann.say(new Message.RunHere(1, 0, BOB, " one", false));
    assertEquals(List.of("Ann one"), lines);
    ann.deliver(frame);
    bob.deliver(frame);
    for (int i = 1; i < frame.length; i++) {
      var changed = frame.clone();
      changed[i] ^= 1;
      ann.deliver(changed);
    }
    assertEquals(List.of("Ann one"), lines, "repeated, for somebody else, or changed");

    link.tell(ann.player, new Message.RunHere(1, 0, BOB, " back", false));
    ann.deliver(ann.sent.getFirst());
    assertEquals(List.of("Ann one"), lines, "its own words");
    assertTrue(ann.sent.size() == 1 && bob.sent.isEmpty(), "none of them got an answer");
    verify(log, times(2 + frame.length - 1 + 1)).warn(contains("was not signed for"));
  }

  @Test
  void aMessageIsHandledOnTheSchedulerOfItsPlayer() throws Exception {
    var tasks = new ArrayList<Runnable>();
    var queue = mock(EntityScheduler.class);
    var direct = new MockEntityScheduler();
    when(queue.runAtFixedRate(any(), any(), any(), anyLong(), anyLong()))
        .thenAnswer(call -> direct.run(plugin, task -> {}, null));
    when(queue.run(any(), any(), any()))
        .thenAnswer(
            call -> {
              Consumer<ScheduledTask> task = call.getArgument(1);
              tasks.add(() -> task.accept(null));
              return direct.run(plugin, ignored -> {}, null);
            });
    var player =
        new TestPlayerMock(server, "Ann") {
          @Override
          public EntityScheduler getScheduler() {
            return queue;
          }
        };
    server.addPlayer(player);
    var ann = new Wire(player);

    var network = new Thread(() -> assertDoesNotFail(ann));
    network.start();
    network.join();
    assertTrue(ann.sent.isEmpty());
    assertEquals(1, tasks.size());
    tasks.getFirst().run();
    ann.state();
  }

  private static void assertDoesNotFail(Wire wire) {
    try {
      wire.greet();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void messagesFromManyThreadsArriveInTheOrderOfTheirNumbersAlsoDuringAReload() throws Exception {
    var ann = linked("Ann");
    var threads = new ArrayList<Thread>();
    for (int t = 0; t < 8; t++) {
      threads.add(
          Thread.ofPlatform()
              .start(
                  () -> {
                    for (int i = 0; i < 2_000; i++) link.tell(ann.player, new Message.Presets());
                  }));
    }
    int reloads = 0;
    while (threads.stream().anyMatch(Thread::isAlive)) {
      link.reload();
      reloads++;
    }
    assertEquals(8 * 2_000 + reloads, ann.heard().size());
  }

  // ---- Questions ----------------------------------------------------------------------------

  @Test
  void aQuestionGetsItsOwnAnswerOnce() throws IOException {
    var ann = linked("Ann");
    var first = run(ann, "one");
    var second = run(ann, "two");
    var asked = ann.heard();
    long one = ((Message.Run) asked.get(0)).request();
    long two = ((Message.Run) asked.get(1)).request();

    ann.say(new Message.CompleteResult(one, List.of()));
    assertFalse(first.isDone(), "another kind of answer");
    ann.say(accepted(two));
    assertEquals(accepted(two), now(second).orElseThrow());
    ann.say(new RunResult(two, Message.Outcome.REFUSED, "late"));
    ann.say(accepted(one));
    assertEquals(accepted(one), now(first).orElseThrow());
  }

  @Test
  void silenceLastsAsLongAsItsLimit() throws IOException {
    var ann = linked("Ann");
    var asked = run(ann, "server lobby");
    performTicks(59);
    assertFalse(asked.isDone());
    performTicks(1);
    assertEquals(Optional.empty(), now(asked));
    ann.say(accepted(((Message.Run) ann.heard().getFirst()).request()));

    var brief =
        link.ask(
            ann.player,
            Network.REPLY,
            Message.CompleteResult.class,
            id -> new Message.Complete(id, "server "));
    performTicks(29);
    assertFalse(brief.isDone());
    performTicks(1);
    assertTrue(brief.isDone());
  }

  @Test
  void leavingLeavesQuestionsUnanswered() throws IOException {
    var ann = linked("Ann");
    var asked = run(ann, "server lobby");
    ann.player.disconnect();
    assertEquals(Optional.empty(), now(asked));
    assertEquals(Standing.ABSENT, link.standing(ann.player.getUniqueId()));
    assertEquals(ProxyLink.Contact.NOBODY, link.contact());
  }

  /** Before that, a command waiting for the proxy would fail and run its on_cancel commands. */
  @Test
  void aQuestionOfAPlayerWhoLeavesEndsAfterThePluginHasCleanedUp() throws IOException {
    var order = new ArrayList<String>();
    var coordinator = mock(ExecutionCoordinator.class);
    when(plugin.getExecutionCoordinator()).thenReturn(coordinator);
    var ann = linked("Ann");
    doAnswer(call -> order.add("cleaned up")).when(coordinator).cancel(ann.player.getUniqueId());
    registerPromptHandlers(mock(ScreenManager.class));
    run(ann, "server lobby").thenAccept(answer -> order.add("unanswered"));

    ann.player.disconnect();
    assertEquals(List.of("cleaned up", "unanswered"), order);
  }

  @Test
  void whatIsTooLargeCountsAsUnansweredAndIsLogged() throws IOException {
    var ann = linked("Ann");
    assertEquals(Optional.empty(), now(run(ann, "x".repeat(70_000))));
    verify(log).warn(contains("Run message is too large"));
    link.tell(ann.player, new Message.Presets());
    assertEquals(List.of(new Message.Presets()), ann.heard(), "it took no number");
  }

  /** The proxy may let the same account in again before this server notices that it left. */
  @Test
  void somebodyWhoIsBackHasNothingToDoWithTheirOldConnection() throws IOException {
    // The UUID decides when the link looks at a player by itself. With this one it is not at once.
    var id = new UUID(0, 1);
    var old = new Wire(new TestPlayerMock(server, "Ann", id));
    server.addPlayer(old.player);
    old.greet();
    old.state();
    var back = new Wire(new TestPlayerMock(server, "Ann", id));
    server.getPluginManager().callEvent(new PlayerJoinEvent(back.player, (Component) null));
    assertEquals(Optional.empty(), link.greeting(id), "a new conversation has to start");
    back.greet();
    back.state();

    assertEquals(Optional.empty(), now(run(old, "server lobby")));
    assertFalse(link.tell(old.player, new Message.Presets()));
    vanished.add(old.player);
    vanished.add(back.player);
    link.refresh(old.player);
    performTicks(1);
    assertTrue(old.sent.isEmpty() && back.sent.isEmpty());

    var asked = run(back, "server lobby");
    var reason = PlayerQuitEvent.QuitReason.DISCONNECTED;
    server.getPluginManager().callEvent(new PlayerQuitEvent(old.player, (Component) null, reason));
    assertFalse(asked.isDone());
    assertEquals(Standing.LINKED, link.standing(id));
  }

  // ---- A player who has just joined ---------------------------------------------------------

  @Test
  void aQuestionWaitsForThePlayerWhoJustJoined() throws IOException {
    linked("Bob");
    var ann = connect("Ann");
    assertEquals(Standing.JOINING, link.standing(ann.player.getUniqueId()));
    var asked = run(ann, "server lobby");
    assertFalse(link.tell(ann.player, new Message.Presets()));
    assertTrue(ann.sent.isEmpty());
    performTicks(20);
    ann.greet();

    var heard = ann.heard();
    assertEquals(2, heard.size());
    assertTrue(heard.getFirst() instanceof Message.State, "the proxy listens only after this");
    ann.say(accepted(((Message.Run) heard.get(1)).request()));
    assertTrue(now(asked).isPresent());
  }

  @Test
  void waitingForTheLinkIsPartOfTheLimit() throws IOException {
    linked("Bob");
    var ann = connect("Ann");
    var asked = run(ann, "server lobby");
    performTicks(50);
    ann.greet();
    performTicks(9);
    assertFalse(asked.isDone());
    performTicks(1);
    assertEquals(Optional.empty(), now(asked));
  }

  @Test
  void aRefusedGreetingEndsTheWait() throws IOException {
    linked("Bob");
    var ann = connect("Ann");
    var asked = run(ann, "server lobby");
    ann.greet(KEY, UUID.randomUUID());
    assertEquals(Optional.empty(), now(asked));
    assertEquals(Standing.ABSENT, link.standing(ann.player.getUniqueId()));
  }

  /** An answer of the proxy could get lost, or take longer than whoever waits wants to. */
  @Test
  void whoeverWaitsForTheGreetingAsksNothing() throws IOException {
    linked("Bob");
    var ann = connect("Ann");
    var found = new ArrayList<Standing>();
    Runnable look = () -> found.add(link.standing(ann.player.getUniqueId()));
    link.onceGreeted(ann.player, look);
    performTicks(20);
    assertEquals(List.of(), found);

    ann.greet();
    assertEquals(List.of(Standing.LINKED), found);
    ann.state();
    assertTrue(ann.sent.isEmpty());
    link.onceGreeted(ann.player, look);
    assertEquals(2, found.size(), "at once");
  }

  @Test
  void aCommandThatWaitedForTheGreetingMayMakeThePlayerLeave() throws IOException {
    linked("Bob");
    var ann = connect("Ann");
    link.onceGreeted(ann.player, ann.player::disconnect);
    ann.greet();
    performTicks(1);

    assertFalse(ann.player.isOnline());
    assertEquals(Standing.ABSENT, link.standing(ann.player.getUniqueId()));
  }

  @Test
  void theWaitForTheGreetingEndsWithoutALinkToo() throws IOException {
    linked("Bob");
    var refused = connect("Ann");
    var forgotten = connect("Cleo");
    var found = new ArrayList<String>();
    for (var one : List.of(refused, forgotten)) {
      link.onceGreeted(
          one.player,
          () -> found.add(one.player.getName() + " " + link.standing(one.player.getUniqueId())));
    }
    refused.greet(KEY, UUID.randomUUID());
    assertEquals(List.of("Ann ABSENT"), found);
    performTicks(29);
    assertEquals(1, found.size());
    performTicks(1);
    assertEquals(List.of("Ann ABSENT", "Cleo JOINING"), found);
  }

  @Test
  void nobodyWaitsForAProxyThatWasNeverThereOrDoesNotCome() throws IOException {
    var ann = connect("Ann");
    assertEquals(Standing.ABSENT, link.standing(ann.player.getUniqueId()));
    assertTrue(run(ann, "server lobby").isDone());

    linked("Bob");
    assertEquals(Standing.JOINING, link.standing(ann.player.getUniqueId()));
    when(config.networkEnabled()).thenReturn(false);
    assertEquals(Standing.ABSENT, link.standing(ann.player.getUniqueId()));
    when(config.networkEnabled()).thenReturn(true);
    performTicks(100);
    assertEquals(Standing.ABSENT, link.standing(ann.player.getUniqueId()));
  }

  @Test
  void whoeverWasHereBeforeTheLinkStartedCountsButHasNotJustJoined() throws IOException {
    link.stop();
    var ann = connect("Ann");
    link.start();
    assertEquals(ProxyLink.Contact.SILENT, link.contact());
    linked("Bob");
    assertEquals(Standing.ABSENT, link.standing(ann.player.getUniqueId()));
    ann.greet();
    ann.state();
    assertEquals(Standing.LINKED, link.standing(ann.player.getUniqueId()));
  }

  // ---- Keeping the proxy up to date ---------------------------------------------------------

  /** SuperVanish fires its event before it changes anything, and the event can be cancelled. */
  @Test
  void aChangeIsReportedOnceItHasHappened() throws IOException {
    var ann = linked("Ann");
    link.refresh(ann.player);
    vanished.add(ann.player);
    assertTrue(ann.sent.isEmpty());
    performTicks(1);
    assertFalse(ann.state().shown());

    link.refresh(ann.player);
    performTicks(1);
    assertTrue(ann.sent.isEmpty(), "nothing changed");
  }

  @Test
  void aPlayerWhoVanishesWithoutAnEventIsReportedWithinASecond() throws IOException {
    var ann = linked("Ann");
    vanished.add(ann.player);
    performTicks(20);
    assertFalse(ann.state().shown());
    performTicks(20);
    assertTrue(ann.sent.isEmpty(), "nothing changed");
    vanished.clear();
    performTicks(20);
    assertTrue(ann.state().shown());
  }

  @Test
  void namesAreReadAgainEveryMinuteButNotAllAtOnce() throws IOException {
    var papi = mockPlaceholders();
    var level = new int[] {1};
    when(papi.expand(any(), any())).thenAnswer(call -> call.getArgument(1) + " " + level[0]);
    var wires = new ArrayList<Wire>();
    for (int i = 0; i < 60; i++) wires.add(linked("P" + i));

    level[0] = 2;
    int most = 0;
    for (int tick = 0; tick < 1_200; tick++) {
      int before = wires.stream().mapToInt(w -> w.sent.size()).sum();
      performTicks(1);
      most = Math.max(most, wires.stream().mapToInt(w -> w.sent.size()).sum() - before);
    }
    for (var wire : wires) assertEquals(wire.player.getName() + " 2", wire.state().label());
    assertTrue(most <= 5, "reported in one tick: " + most);

    performTicks(1_200);
    assertTrue(wires.stream().allMatch(w -> w.sent.isEmpty()), "unchanged names are not sent");
  }

  @Test
  void aNameIsReadOnceAMinuteHoweverOftenTheProxyGreets() throws IOException {
    var papi = mockPlaceholders();
    when(papi.expand(any(), any())).thenAnswer(call -> call.getArgument(1));
    var ann = linked("Ann");
    ann.greet();
    link.reload();
    clearInvocations(papi);
    performTicks(1_200);
    verify(papi, times(1)).expand(any(), any());
  }

  // ---- Handlers -----------------------------------------------------------------------------

  @Test
  void aMessageThatNobodyHandlesIsIgnored() throws IOException {
    var ann = linked("Ann");
    ann.say(new Message.AskCancel(7));
    ann.say(new Message.ActionsHere("post_commands/x", "0".repeat(64), "Bob", List.of()));
    ann.say(new Message.PresetsPart(0, 1, new byte[0]));
    assertTrue(ann.sent.isEmpty());
  }

  @Test
  void aLaterHandlerReplacesTheEarlierOne() throws IOException {
    var ann = linked("Ann");
    link.on(
        Message.RunHere.class, (player, run) -> link.tell(player, new Message.RanHere(1, false)));
    link.on(
        Message.RunHere.class, (player, run) -> link.tell(player, new Message.RanHere(1, true)));
    ann.say(new Message.RunHere(1, 0, BOB, "tpa Bob", false));
    assertEquals(List.of(new Message.RanHere(1, true)), ann.heard());
  }

  @Test
  void theLimitIsRoundedUpToATick() throws IOException {
    var ann = linked("Ann");
    var asked =
        link.ask(
            ann.player,
            Duration.ofMillis(1),
            Message.CompleteResult.class,
            id -> new Message.Complete(id, ""));
    assertFalse(asked.isDone());
    performTicks(1);
    assertTrue(asked.isDone());
  }
}

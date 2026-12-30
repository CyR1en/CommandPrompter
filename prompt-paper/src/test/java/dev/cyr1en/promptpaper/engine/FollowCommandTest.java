package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.RanHere;
import dev.cyr1en.promptnetwork.Message.RunHere;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.execution.dispatch.Following;
import dev.cyr1en.promptpaper.execution.dispatch.PaperImmediateActionDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PaperPrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.network.PicksPlayer;
import dev.cyr1en.promptpaper.network.TestProxy;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.SharedFile;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptui.ScreenResult;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** A command with {@code -follow}, on the server a player leaves and on the one they reach. */
class FollowCommandTest extends MockBukkitTest {
  private static final String LINE = "tpa <p:Who? -follow> <!!note failed {0}>";
  private static final String PRESETS =
      """
      {"post_commands": [
        {"id": "log", "command": "log {0}", "execution_policy": "on_complete",
         "execute_as": "console", "run_on": "proxy"}
      ]}
      """;

  /** Answers like PlayerUI: the text is a name, and the pick is kept beside it. */
  private static final class Picker extends CallbackScreen implements PicksPlayer {
    private PickedPlayer picked;

    @Override
    public PickedPlayer picked() {
      return picked;
    }
  }

  @TempDir Path folder;
  private final List<String> ran = new ArrayList<>();
  private PluginLogger log;
  private PresetRegistry presets;
  private ExecutionRegistry registry;
  private ScreenManager screens;
  private Following following;
  private TestProxy proxy;
  private TestProxy.Server survival;
  private TestProxy.Person bob;
  private PlayerMock ann;

  @BeforeEach
  void startNetwork() throws Exception {
    when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("", ScreenType.CHAT, "p", ScreenType.PLAYER));
    when(i18n.get(startsWith("network."), any(Player.class)))
        .thenAnswer(call -> Component.text(call.<String>getArgument(0)));
    log = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(log);
    presets = new PresetRegistry(folder.resolve("presets.json").toFile(), null);
    when(plugin.getPresetRegistry()).thenReturn(presets);

    registry = new ExecutionRegistry();
    when(plugin.getExecutionRegistry()).thenReturn(registry);
    var engine = new PromptEngine(plugin, scheduler, null, registry);
    when(plugin.getEngine()).thenReturn(engine);
    following = new Following(plugin, new PaperPrimaryCommandDispatcher(plugin, scheduler));
    var coordinator =
        new ExecutionCoordinator(
            plugin,
            engine,
            registry,
            following,
            new PaperImmediateActionDispatcher(plugin, scheduler),
            p -> PlayerExecutor.forPlayer(plugin, p));
    when(plugin.getExecutionCoordinator()).thenReturn(coordinator);
    engine.setExecutionCoordinator(coordinator);
    screens =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            (p, tag, context) -> new Picker(),
            p -> (task, retired) -> task.run(),
            null,
            coordinator);
    registerPromptHandlers(screens);
    for (var name : List.of("tpa", "note")) {
      registerCommand(name, (sender, line) -> ran.add(sender.getName() + ": " + line));
    }
    registerCommand(
        "broken",
        (sender, line) -> {
          throw new IllegalStateException("broken");
        });

    proxy = new TestProxy(plugin, folder);
    following.register();
    ann = createPlayer("Ann");
    ann.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);
    proxy.join(ann);
    bob = proxy.join("Bob", "survival");
    survival = proxy.server("survival");
  }

  private static PickedPlayer pick(TestProxy.Person person) {
    return new PickedPlayer(person.id, person.name, person.server());
  }

  private void type(String line) {
    assertFalse(proxy.type(ann, line), "it belongs to this server");
    start(line);
  }

  private void start(String line) {
    assertInstanceOf(InterceptResult.Started.class, screens.startSession(ann, line));
  }

  private void answer(PickedPlayer picked) {
    var screen = (Picker) CallbackScreen.current(screens, ann);
    screen.picked = picked;
    screen.deliver(ScreenResult.answer(picked.name()));
  }

  private void assertGone() {
    assertNull(proxy.person(ann).player());
    assertEquals("survival", proxy.person(ann).server());
    performTicks(400);
    assertEquals(List.of(), ran);
    assertNull(ann.nextMessage());
    assertTrue(registry.getByInitiator(ann.getUniqueId()).isEmpty());
  }

  private void assertStayed(String key, String forTheConsole) {
    assertFailed("network.follow." + key, forTheConsole, List.of("Ann: note failed Bob"));
  }

  private void assertFailed(String message, String forTheConsole, List<String> ranInstead) {
    assertStillHere();
    assertEquals(message, ann.nextMessage());
    verify(log)
        .info(
            argThat(
                (String text) ->
                    text.startsWith("Command execution failed") && text.contains(forTheConsole)));
    performTicks(400);
    assertEquals(ranInstead, ran);
    assertNull(ann.nextMessage());
    assertEquals(List.of(), survival.heard(RunHere.class));
    assertTrue(registry.getByInitiator(ann.getUniqueId()).isEmpty());
  }

  private void assertStillHere() {
    assertEquals(ann, proxy.person(ann).player(), "still here");
  }

  @ParameterizedTest
  @ValueSource(strings = {"swap <p:Who? -follow> <p:With?>", "swap <p:With?> <p:Who? -follow>"})
  void onlyThePickWithTheFlagIsFollowed(String line) {
    var carl = proxy.join("Carl", "games");
    boolean first = line.contains("follow> ");
    type(line);
    answer(pick(first ? bob : carl));
    answer(pick(first ? carl : bob));

    assertEquals("survival", proxy.person(ann).server());
    assertEquals(
        List.of(new RunHere(1, 0, bob.id, first ? "swap Bob Carl" : "swap Carl Bob", false)),
        survival.heard(RunHere.class));
  }

  // ---- Leaving ------------------------------------------------------------------------------

  @Test
  void thePlayerGoesThereAndTheCommandRunsThereOnce() {
    type(LINE);
    answer(pick(bob));

    assertGone();
    assertEquals(
        List.of(new RunHere(1, 0, bob.id, "tpa Bob", false)), survival.heard(RunHere.class));
  }

  @Test
  void aSensitiveCommandIsCarriedOverAsOne() {
    type("tpa <p:Who? -follow -sensitive>");
    answer(pick(bob));

    assertEquals(
        List.of(new RunHere(1, 0, bob.id, "tpa Bob", true)), survival.heard(RunHere.class));
  }

  @Test
  void onTheSameServerTheCommandSimplyRuns() {
    var dan = proxy.join(createPlayer("Dan"));
    start(LINE);
    answer(pick(dan));

    assertEquals(List.of("Ann: tpa Dan"), ran, "without the proxy, which would refuse it");
    assertStillHere();
  }

  @Test
  void onTheSameServerACommandOfTheProxyRunsHereToo() throws Exception {
    var dan = proxy.join(createPlayer("Dan"));
    proxy.command("tpa");
    proxy.write("config.yml", "menu-commands: [tpa]");
    start(LINE);
    answer(pick(dan));

    assertEquals(List.of("Ann: tpa Dan"), ran);
    assertEquals(List.of(), proxy.ran, "as when Dan is elsewhere, where the proxy refuses it");
  }

  @Test
  void whereTheTargetIsNowCounts() {
    var clicked = pick(bob);
    type(LINE);
    proxy.move(bob, "games");
    answer(clicked);

    assertEquals("games", proxy.person(ann).server());
    assertEquals(1, proxy.server("games").heard(RunHere.class).size());
    assertEquals(List.of(), survival.heard(RunHere.class));
    assertEquals(List.of(), ran);
  }

  @Test
  void aTargetWhoCameHereMeanwhileNeedsNoMove() {
    var clicked = pick(bob);
    type(LINE);
    proxy.move(bob, TestProxy.HERE);
    answer(clicked);

    assertStillHere();
    assertEquals(List.of("Ann: tpa Bob"), ran);
  }

  /** For this server they cannot be seen until the proxy has been asked, which sees them here. */
  private void vanishAtTheFirstLook(TestProxy.Person person) {
    var vanished = new AtomicBoolean(true);
    hooks.replace(
        VanishProvider.class,
        one -> one.getName().equals(person.name) && vanished.getAndSet(false));
  }

  @Test
  void aTargetWhoComesHereOnTheWayNeedsNoMoveEither() {
    var dan = proxy.join(createPlayer("Dan"));
    when(config.showCompleted()).thenReturn(true);
    vanishAtTheFirstLook(dan);
    type(LINE);
    answer(pick(dan));

    assertStillHere();
    assertEquals(List.of("Ann: tpa Dan"), ran);
    assertEquals("tpa Dan", ann.nextMessage());
    performTicks(400);
    assertEquals(List.of("Ann: tpa Dan"), ran);
    assertNull(ann.nextMessage());
    assertTrue(registry.getByInitiator(ann.getUniqueId()).isEmpty());
  }

  @Test
  void aTargetWhoLeftIsReported() {
    var clicked = pick(bob);
    type(LINE);
    proxy.quit(bob);
    answer(clicked);

    assertStayed("gone", "not there");
  }

  @Test
  void aTargetWhoVanishedLooksLikeOneWhoLeft() {
    type(LINE);
    survival.show(bob, false, "", "");
    answer(pick(bob));

    assertStayed("gone", "not there");
  }

  @Test
  void aTargetWhoVanishedHereLooksLikeOneWhoLeft() {
    proxy.move(bob, TestProxy.HERE);
    hooks.replace(VanishProvider.class, one -> one.getName().equals("Bob"));
    proxy.link().refresh(bob.player());
    performOneTick();
    type(LINE);
    answer(pick(bob));

    assertStayed("gone", "not there");
  }

  @Test
  void aServerThatCannotBeJoinedIsReported() {
    proxy.down.add("survival");
    type(LINE);
    answer(pick(bob));

    assertStayed("cannot_join", "could not join");
  }

  @Test
  void aCommandThatNobodyTypedIsRefusedUnlessMenusMayStartIt() throws Exception {
    start(LINE);
    answer(pick(bob));
    assertStayed("refused", "add tpa to menu-commands in the proxy's config.yml");

    proxy.write("config.yml", "menu-commands: [tpa]");
    start(LINE);
    answer(pick(bob));
    assertEquals(1, survival.heard(RunHere.class).size());
  }

  @Test
  void aServerThatNeverAnswersIsReportedAfterTenSeconds() {
    proxy.hanging.add("survival");
    type(LINE);
    answer(pick(bob));
    performTicks(190);
    assertEquals(List.of(), ran);
    assertNull(ann.nextMessage());

    performTicks(20);
    assertStayed("cannot_join", "could not join");
  }

  @Test
  void afterTwelveSecondsOfSilenceNobodyKnowsWhetherTheCommandRuns() {
    proxy.hanging.add("survival");
    when(plugin.network()).thenReturn(network);
    network.link(ann, "here");
    start(LINE);
    answer(pick(bob));
    assertEquals(Network.FOLLOW, network.waiting.getFirst().limit);
    network.waiting.getFirst().silence();
    performTicks(239);
    assertEquals(List.of(), ran, "the player may still be on their way");
    assertNull(ann.nextMessage());

    performTicks(1);
    assertFailed("network.command.unconfirmed", "did not say why", List.of());
  }

  @Test
  void aReloadOfTheProxyOnTheWayChangesNothing() throws Exception {
    proxy.hanging.add("survival");
    type(LINE);
    answer(pick(bob));
    performTicks(20);
    proxy.write("config.yml", "menu-commands: [home]");
    performTicks(20);
    assertEquals(List.of(), ran);
    assertNull(ann.nextMessage());

    proxy.move(proxy.person(ann), "survival");
    proxy.write("config.yml", "menu-commands: [spawn]");
    assertGone();
    assertEquals(1, survival.heard(RunHere.class).size());
  }

  /** From here on, the test is the proxy. */
  private void takeTheProxysPlace() {
    when(plugin.network()).thenReturn(network);
    following.register();
    network.link(ann, "here");
  }

  /** Has Ann follow Bob. Gives what the proxy says to that if Bob is with her by then. */
  private RunHere follow(int number) {
    start("tpa <p:Who? -follow>");
    answer(pick(bob));
    var asked = network.sent(Message.Follow.class);
    assertEquals(number, asked.size());
    return new RunHere(number, asked.getLast().request(), bob.id, "tpa Bob", false);
  }

  @Test
  void aCommandThatAReloadCancelledDoesNotRunWhenItComesBack() {
    takeTheProxysPlace();
    var command = follow(1);
    proxy.move(bob, TestProxy.HERE);
    plugin.getExecutionCoordinator().cancelAll();
    network.receive(ann, command);
    performTicks(400);

    assertEquals(List.of(), ran);
    assertEquals(List.of(new RanHere(1, false)), network.sent(RanHere.class));
  }

  @Test
  void aCommandThatWasCancelledAndStartedAgainRunsOnce() {
    takeTheProxysPlace();
    var cancelled = follow(1);
    plugin.getExecutionCoordinator().cancel(ann.getUniqueId());
    var again = follow(2);
    proxy.move(bob, TestProxy.HERE);
    network.receive(ann, cancelled);
    assertEquals(List.of(), ran);
    network.receive(ann, again);
    performTicks(400);

    assertEquals(List.of("Ann: tpa Bob"), ran);
    assertEquals(List.of(new RanHere(1, false), new RanHere(2, true)), network.sent(RanHere.class));
  }

  @Test
  void aCommandDoesNotRunOnceThePlayerWasToldThatNobodyKnows() {
    takeTheProxysPlace();
    var command = follow(1);
    performTicks(240);
    assertEquals("network.command.unconfirmed", ann.nextMessage());
    proxy.move(bob, TestProxy.HERE);
    network.receive(ann, command);
    performTicks(400);

    assertEquals(List.of(), ran);
    assertEquals(List.of(new RanHere(1, false)), network.sent(RanHere.class));
  }

  @Test
  void theCommandThatBroughtThePlayerHereIsNotTakenForTheNextOne() {
    takeTheProxysPlace();
    var next = follow(1);
    proxy.move(bob, TestProxy.HERE);
    network.receive(ann, new RunHere(9, 0, bob.id, "tpa Bob", false));
    assertEquals(List.of(), ran, "it waits for the delay");
    performTicks(10);
    assertEquals(List.of("Ann: tpa Bob"), ran);

    network.receive(ann, next);
    assertEquals(List.of("Ann: tpa Bob", "Ann: tpa Bob"), ran, "the next one still waited");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theCommandDoesNotRunOnceTheOneToFollowHasLeftAgain(boolean onlyVanished) {
    takeTheProxysPlace();
    proxy.move(bob, TestProxy.HERE);
    network.receive(ann, new RunHere(1, 0, bob.id, "tpa Bob", false));
    performTicks(9);
    if (onlyVanished) hooks.replace(VanishProvider.class, one -> one.getName().equals("Bob"));
    else proxy.quit(bob);
    performTicks(1);

    assertEquals(List.of(), ran);
    assertEquals("network.follow.gone", ann.nextMessage());
    assertEquals(List.of(new RanHere(1, false)), network.sent(RanHere.class));
  }

  @Test
  void aPlayerWhoLeavesForGoodRunsNoCancelCommands() {
    proxy.hanging.add("survival");
    type(LINE);
    answer(pick(bob));
    proxy.quit(proxy.person(ann));
    performTicks(400);

    assertEquals(List.of(), ran);
    assertNull(ann.nextMessage());
    assertTrue(registry.getByInitiator(ann.getUniqueId()).isEmpty());
  }

  // ---- Without a link -----------------------------------------------------------------------

  @Test
  void withoutAProxyTheCommandRunsHere() {
    when(plugin.network()).thenReturn(Network.ABSENT);
    start(LINE);
    answer(new PickedPlayer(bob.id, "Bob", ""));

    assertEquals(List.of("Ann: tpa Bob"), ran);
  }

  @Test
  void theCommandDoesNotRunHereWhenTheProxyIsGoneSinceTheClick() {
    when(plugin.network()).thenReturn(Network.ABSENT);
    start(LINE);
    answer(pick(bob));

    assertFailed("network.command.no_answer", "lost its proxy", List.of("Ann: note failed Bob"));
  }

  @Test
  void aConnectionThatIsNotGreetedYetIsWaitedFor() {
    when(plugin.network()).thenReturn(network);
    network.standing(ann, Network.Standing.JOINING);
    start(LINE);
    answer(new PickedPlayer(bob.id, "Bob", ""));
    assertEquals(List.of(), ran);
    assertEquals(List.of(), network.sent(Message.Follow.class));

    network.link(ann, "here");
    assertEquals(
        List.of(new Message.Follow(2, bob.id, "tpa Bob", false, Message.Orders.NONE)),
        network.sent(Message.Follow.class));
    assertEquals(List.of(), ran);
  }

  @ParameterizedTest
  @EnumSource(
      value = Network.Standing.class,
      names = {"LINKED", "ABSENT"})
  void aCommandCancelledWhileItWaitsForTheGreetingGoesNowhere(Network.Standing then) {
    when(plugin.network()).thenReturn(network);
    network.standing(ann, Network.Standing.JOINING);
    start(LINE);
    answer(new PickedPlayer(bob.id, "Bob", ""));
    plugin.getExecutionCoordinator().cancelAll();
    network.standing(ann, then);
    performTicks(400);

    assertEquals(List.of(), network.sent(Message.Follow.class));
    assertEquals(List.of(), ran);
  }

  // ---- Orders -------------------------------------------------------------------------------

  private void share() throws Exception {
    proxy.write("presets.json", PRESETS);
    SharedFile.use(presets, PRESETS);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void ordersRunOnceTheCommandSucceededThere(boolean succeeds) throws Exception {
    share();
    survival.answer(RunHere.class, command -> new RanHere(command.number(), succeeds));
    type("tpa <p:Who? -follow> <!@log>");
    answer(pick(bob));

    assertGone();
    assertEquals(succeeds ? List.of("log Bob") : List.of(), proxy.console);
  }

  @Test
  void ordersAreSkippedWhenThePlayerStays() throws Exception {
    share();
    proxy.down.add("survival");
    type(LINE + " <!@log>");
    answer(pick(bob));

    assertStayed("cannot_join", "could not join");
    assertEquals(List.of(), proxy.console);
  }

  @Test
  void ordersRunOnceWhenTheTargetComesHereOnTheWay() throws Exception {
    share();
    var dan = proxy.join(createPlayer("Dan"));
    vanishAtTheFirstLook(dan);
    type("tpa <p:Who? -follow> <!@log>");
    answer(pick(dan));

    assertEquals(List.of("Ann: tpa Dan"), ran);
    assertEquals(List.of("log Dan"), proxy.console);
  }

  // ---- Arriving -----------------------------------------------------------------------------

  /** Bob follows Ann from his server to this one. */
  private PlayerMock arrive(String line, boolean sensitive) throws Exception {
    proxy.write("presets.json", PRESETS);
    proxy.write("config.yml", "menu-commands: [tpa, broken, unknown]");
    SharedFile.use(presets, PRESETS);
    var hash = Message.Order.hashOf("proxy", true, true, 0, "log {0}");
    var log = new Message.Order("post_commands/log", hash, null, List.of("Ann"));
    var orders = new Message.Orders(List.of(log));
    survival.say(bob, new Message.Follow(1, ann.getUniqueId(), line, sensitive, orders));
    return bob.player();
  }

  @Test
  void theCommandRunsHereAfterTheDelayAndSaysSo() throws Exception {
    when(config.showCompleted()).thenReturn(true);
    var here = arrive("tpa Ann <Why?>", false);
    performTicks(9);
    assertEquals(List.of(), ran);

    performTicks(1);
    assertEquals(List.of("Bob: tpa Ann <Why?>"), ran, "answers are not prompts");
    assertEquals("tpa Ann <Why?>", here.nextMessage());
    assertEquals(List.of("log Ann"), proxy.console);
    performTicks(400);
    assertEquals(1, ran.size());
    assertNull(here.nextMessage());
  }

  @Test
  void withoutADelayItRunsAtOnce() throws Exception {
    when(config.networkFollowDelay()).thenReturn(0);
    arrive("tpa Ann", false);
    assertEquals(List.of("Bob: tpa Ann"), ran);
  }

  @Test
  void aSensitiveCommandIsNotShownHereEither() throws Exception {
    when(config.showCompleted()).thenReturn(true);
    var here = arrive("tpa Ann", true);
    performTicks(10);
    assertEquals(List.of("Bob: tpa Ann"), ran);
    assertNull(here.nextMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"broken Ann", "unknown Ann"})
  void aFailureIsReportedAndSkipsTheOrders(String line) throws Exception {
    when(config.showCompleted()).thenReturn(true);
    var here = arrive(line, false);
    performTicks(10);

    assertEquals("Command failed.", here.nextMessage());
    assertNull(here.nextMessage());
    assertEquals(List.of(), proxy.console);
  }

  @Test
  void nothingRunsForSomeoneWhoLeavesDuringTheDelay() throws Exception {
    var here = arrive("tpa Ann", false);
    performTicks(5);
    proxy.quit(bob);
    performTicks(400);

    assertEquals(List.of(), ran);
    assertNull(here.nextMessage());
    assertEquals(List.of(), proxy.console);
  }

  @Test
  void aReloadOfTheProxyDuringTheDelayDoesNotRepeatTheCommand() throws Exception {
    arrive("tpa Ann", false);
    performTicks(5);
    proxy.write("config.yml", "menu-commands: [tpa]");
    performTicks(400);

    assertEquals(List.of("Bob: tpa Ann"), ran);
    assertEquals(List.of("log Ann"), proxy.console);
  }
}

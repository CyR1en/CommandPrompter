package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Outcome;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.dispatch.PaperImmediateActionDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PaperPrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.listener.PlayerCommandListener;
import dev.cyr1en.promptpaper.network.FakeNetwork;
import dev.cyr1en.promptpaper.preset.ActionsSource;
import dev.cyr1en.promptpaper.preset.DialogBaseConfig;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.DialogType;
import dev.cyr1en.promptpaper.preset.DialogTypeConfig;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.screen.DialogPromptScreen;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.dialog.DialogCompletionContext;
import dev.cyr1en.promptui.ScreenResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** A line that the proxy hands over, from the first message to the finished command. */
class ProxyCommandTest extends MockBukkitTest implements Listener {
  private final List<String> ranHere = new ArrayList<>();
  private final List<String> events = new ArrayList<>();
  private PromptEngine engine;
  private ScreenManager screens;
  private PlayerMock player;
  private DialogCompletionContext completionContext;
  private ExecutionRegistry registry;
  private ExecutionCoordinator coordinator;
  private boolean realDialogs;
  private boolean retired;

  @BeforeEach
  void setUpPlugin() {
    when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("", ScreenType.CHAT, "d", ScreenType.DIALOG));
    when(config.ignoreMiniMessage()).thenReturn(true);
    when(config.allowedWhileInPrompt()).thenReturn(List.of());
    message("network.command.no_answer", "No answer.");
    message("network.command.refused", "Refused.");
    message("network.command.unconfirmed", "Unconfirmed.");

    registry = new ExecutionRegistry();
    when(plugin.getExecutionRegistry()).thenReturn(registry);
    engine = new PromptEngine(plugin, scheduler, null, registry);
    when(plugin.getEngine()).thenReturn(engine);
    var dispatcher = new PaperPrimaryCommandDispatcher(plugin, scheduler);
    when(plugin.getPrimaryCommandDispatcher()).thenReturn(dispatcher);
    PlayerExecutor executor =
        (task, onRetired) -> {
          if (retired) onRetired.run();
          else task.run();
        };
    coordinator =
        new ExecutionCoordinator(
            plugin,
            engine,
            registry,
            dispatcher,
            new PaperImmediateActionDispatcher(plugin, scheduler),
            p -> executor);
    screens =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            (p, tag, context) -> {
              completionContext = context;
              return realDialogs
                  ? new DialogPromptScreen(plugin, p, tag, promptConfig, context)
                  : new CallbackScreen();
            },
            p -> executor,
            null,
            coordinator);
    var listener = new PlayerCommandListener(plugin, screens, engine);
    network.on(Message.Prompt.class, listener::onProxyPrompt);

    server.getPluginManager().registerEvents(this, plugin);
    for (var name : List.of("server", "alert", "note")) register(name);
    player = createPlayer("Ann");
    network.link(player, "lobby");
    proxySays(Outcome.ACCEPTED);
  }

  @AfterEach
  void unregister() {
    HandlerList.unregisterAll((Listener) this);
  }

  @EventHandler
  public void on(PlayerCommandPreprocessEvent event) {
    events.add(event.getMessage());
  }

  private void message(String key, String text) {
    when(i18n.get(eq(key), any(Player.class))).thenReturn(Component.text(text));
  }

  private void register(String name) {
    server
        .getCommandMap()
        .register(
            "test",
            new Command(name) {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                ranHere.add(label + " " + String.join(" ", args));
                return true;
              }
            });
  }

  private void proxySays(Outcome outcome) {
    network.answer(Message.Run.class, run -> new Message.RunResult(run.request(), outcome, ""));
    network.answer(
        Message.Go.class, go -> new Message.RunResult(go.request(), Outcome.ACCEPTED, ""));
  }

  private void handOver(String line) {
    network.receive(player, new Message.Prompt(line));
    performOneTick();
  }

  private void answer(String text) {
    CallbackScreen.current(screens, player).deliver(ScreenResult.answer(text));
    performOneTick();
  }

  private List<String> sentToTheProxy() {
    return network.sent(Message.Run.class).stream().map(Message.Run::line).toList();
  }

  @Test
  void aPromptInAProxyCommandIsAskedHereAndTheCommandRunsThere() {
    handOver("server <Where to?>");
    assertTrue(screens.hasActiveScreen(player));
    assertEquals(List.of(), sentToTheProxy());

    answer("pvp");

    assertEquals(List.of("server pvp"), sentToTheProxy());
    assertEquals(List.of(), ranHere);
    assertEquals(List.of(), events, "plugins here never see proxy commands");
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void theOnCompleteCommandsStillRunHere() {
    handOver("server <Where to?> <!note went {0}>");
    answer("pvp");

    assertEquals(List.of("server pvp"), sentToTheProxy());
    assertEquals(List.of("note went pvp"), ranHere);
  }

  @Test
  void aDialogKnowsThatTheProxyCompletesTheLine() {
    handOver("server <d:tab:Where to?>");
    assertEquals(
        new DialogCompletionContext(player, "server ", CommandOrigin.PROXY), completionContext);
  }

  @Test
  void aPresetDialogKnowsItToo() {
    var type =
        new DialogTypeConfig(
            DialogType.MULTI_ACTION, 1, List.of(), ActionsSource.TAB_COMPLETION, null, null, null);
    var base = new DialogBaseConfig(List.of(), List.of());
    var preset = new DialogPrompt("dialog", "where", "Where to?", base, type, true);
    var presets = mock(PresetRegistry.class);
    when(presets.getSnapshot())
        .thenReturn(new PresetSnapshot(Map.of("where", preset), Map.of(), Map.of(), Map.of()));
    when(plugin.getPresetRegistry()).thenReturn(presets);

    handOver("server <@where>");
    assertEquals(
        new DialogCompletionContext(player, "server ", CommandOrigin.PROXY), completionContext);
  }

  /** Opens a dialog that waits for suggestions. MockBukkit cannot show it, so showing it fails. */
  private void waitForSuggestions(String line) {
    when(i18n.get(eq("dialog.search.results"), any(Player.class), any(Placeholder[].class)))
        .thenThrow(new IllegalStateException("cannot be shown"));
    realDialogs = true;
    handOver(line);
    assertTrue(screens.hasActiveScreen(player));
    var asked = network.waiting.getFirst();
    asked.answer(
        new Message.CompleteResult(
            ((Message.Complete) asked.question).request(), List.of("pvp", "lobby")));
    performOneTick();
  }

  @Test
  void aDialogShowsTheSuggestionsItWaitedFor() {
    waitForSuggestions("server <d:tab[1]:Where to?>");

    verify(i18n)
        .get(
            "dialog.search.results",
            player,
            Placeholder.of("first", "1"),
            Placeholder.of("last", "1"),
            Placeholder.of("count", "2"));
  }

  @Test
  void aDialogThatFailsToOpenAfterTheWaitEndsThePrompt() {
    waitForSuggestions("server <d:tab[1]:Where to?> <!!note failed>");
    performTicks(100);

    assertFalse(engine.hasActiveSession(player));
    assertFalse(screens.hasActiveScreen(player));
    assertEquals(List.of("note failed"), ranHere);
    assertEquals(List.of(), sentToTheProxy());
  }

  // ---- Lines that go back -------------------------------------------------------------------

  private void assertWentBackOnce(String line) {
    performTicks(100);
    assertEquals(List.of(line), sentToTheProxy());
    assertFalse(engine.hasActiveSession(player));
    assertEquals(List.of(), ranHere);
    assertEquals(List.of(), events);
  }

  @ParameterizedTest
  @ValueSource(strings = {"alert <red>Hi", "alert <red>Hi</red> all", "alert 1 < 2"})
  void aLineWithoutAPromptGoesBackOnce(String line) {
    handOver(line);
    assertWentBackOnce(line);
  }

  @Test
  void anIgnoredCommandGoesBackOnce() {
    when(config.ignoredCommands()).thenReturn(List.of("alert"));
    handOver("ALERT <Not a prompt>");
    assertWentBackOnce("ALERT <Not a prompt>");
  }

  @Test
  void aLineFromSomeoneWhoMayNotUsePromptsGoesBackOnce() {
    when(config.enablePermission()).thenReturn(true);
    handOver("server <Where to?>");
    assertWentBackOnce("server <Where to?>");
  }

  @Test
  void aLineThatGoesBackDoesNotDisturbTheOpenPrompt() {
    handOver("server <Where to?>");
    var open = screens.getActiveScreen(player);
    handOver("alert <red>Hi");

    assertEquals(List.of("alert <red>Hi"), sentToTheProxy());
    assertSame(open, screens.getActiveScreen(player));
  }

  @Test
  void aReturnedLineThatTheProxyNoLongerOwnsRunsHereOnce() {
    proxySays(Outcome.NOT_MINE);
    handOver("alert <red>Hi");
    performTicks(100);

    assertEquals(List.of("alert <red>Hi"), sentToTheProxy());
    assertEquals(List.of("alert <red>Hi"), ranHere);
  }

  @Test
  void aReturnedLineWithoutAnAnswerIsReportedAndNotRepeated() {
    network.hold(Message.Run.class);
    handOver("alert <red>Hi");
    network.waiting.getFirst().silence();

    assertWentBackOnce("alert <red>Hi");
    assertEquals("No answer.", player.nextMessage());
  }

  // ---- Lines that are dropped ---------------------------------------------------------------

  @ParameterizedTest
  @ValueSource(
      strings = {"server <c:\"Sure? | Yes | No>", "server <@missing>", "server <Where? -iv:nope>"})
  void aLineTheEngineRejectedIsNotRunLiterally(String line) {
    handOver(line);
    performTicks(100);

    assertFalse(engine.hasActiveSession(player));
    assertEquals(List.of(), sentToTheProxy());
    assertEquals(List.of(), ranHere);
  }

  @Test
  void aSecondPromptIsDroppedWhileOneIsOpen() {
    handOver("server <Where to?>");
    var open = screens.getActiveScreen(player);
    handOver("server <Where now?>");

    assertSame(open, screens.getActiveScreen(player));
    assertEquals("You already have an active prompt.", player.nextMessage());
    assertEquals(List.of(), sentToTheProxy());
  }

  @Test
  void aLineDuringAReloadIsDropped() {
    assertTrue(engine.beginReload());
    handOver("server <Where to?>");
    engine.endReload();

    assertFalse(engine.hasActiveSession(player));
    assertEquals(List.of(), sentToTheProxy());
  }

  // ---- When the finished command fails ------------------------------------------------------

  @Test
  void anUnansweredCommandIsReportedOnceAndRunsTheCancelCommands() {
    network.hold(Message.Run.class);
    handOver("server <Where to?> <!note done> <!!note failed>");
    answer("pvp");
    assertEquals(List.of(), ranHere, "still waiting");
    network.waiting.getFirst().silence();
    performTicks(100);

    assertEquals("No answer.", player.nextMessage());
    assertEquals(List.of("note failed"), ranHere);
    assertEquals(List.of("server pvp"), sentToTheProxy());
    assertEquals(List.of(), network.sent(Message.Go.class));
  }

  /** The proxy has the word to run a command, and has not answered yet. */
  private FakeNetwork.Waiting toldToGo() {
    network.hold(Message.Go.class);
    handOver("server <Where to?> <!note done> <!!note failed>");
    answer("pvp");
    assertEquals(List.of(), ranHere, "nobody knows yet whether it runs");
    assertTrue(engine.hasActiveExecution(player));
    return network.waiting.getFirst();
  }

  private void answer(FakeNetwork.Waiting go, Outcome outcome) {
    go.answer(new Message.RunResult(((Message.Go) go.question).request(), outcome, ""));
    performTicks(100);
    assertFalse(engine.hasActiveExecution(player));
  }

  @Test
  void theOnCompleteCommandsWaitUntilTheProxyRunsTheCommand() {
    answer(toldToGo(), Outcome.ACCEPTED);
    assertEquals(List.of("note done"), ranHere);
    assertNull(player.nextMessage());
  }

  @Test
  void aCommandThatTheProxyWasToldTooLateRunsTheCancelCommands() {
    answer(toldToGo(), Outcome.REFUSED);
    assertEquals(List.of("note failed"), ranHere);
    assertEquals("No answer.", player.nextMessage());
  }

  @Test
  void neitherListRunsWhenNobodyKnowsWhetherTheCommandRan() {
    toldToGo().silence();
    performTicks(100);
    assertEquals(List.of(), ranHere);
    assertEquals("Unconfirmed.", player.nextMessage());
    assertNull(player.nextMessage());
    assertFalse(engine.hasActiveExecution(player));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPlayerWhoLeavesMeanwhileRunsNoCancelCommands(boolean schedulerIsGone) {
    when(plugin.getExecutionCoordinator()).thenReturn(coordinator);
    registerPromptHandlers(screens);
    network.hold(Message.Run.class);
    handOver("server <Where to?> <!note done> <!!note failed>");
    answer("pvp");

    player.disconnect();
    // The link gives up on the questions of a player only after the plugin saw them leave.
    retired = schedulerIsGone;
    network.waiting.getFirst().silence();
    performTicks(100);

    assertEquals(List.of(), ranHere);
    assertNull(player.nextMessage());
    assertTrue(registry.getByInitiator(player.getUniqueId()).isEmpty());
  }

  @Test
  void aRefusedCommandIsReportedAndRunsTheCancelCommands() {
    proxySays(Outcome.REFUSED);
    handOver("server <Where to?> <!note done> <!!note failed>");
    answer("pvp");

    assertEquals("Refused.", player.nextMessage());
    assertEquals(List.of("note failed"), ranHere);
  }

  @Test
  void aDelegatedCommandWithoutAPromptRunsHereToo() {
    network.link(player, "lobby", "server");
    screens.startDelegatedSession(player, "server pvp", ScreenManager.DispatchMode.NORMAL, null);
    performOneTick();

    assertEquals(List.of("server pvp"), ranHere);
    assertEquals(List.of(), sentToTheProxy());
  }

  @Test
  void theNextPromptWaitsForTheAnswerOfTheProxy() {
    network.hold(Message.Run.class);
    handOver("server <Where to?>");
    answer("pvp");
    handOver("server <Where now?>");
    assertFalse(screens.hasActiveScreen(player));

    network.waiting.getFirst().silence();
    performOneTick();
    handOver("server <Where now?>");
    assertTrue(screens.hasActiveScreen(player));
  }
}

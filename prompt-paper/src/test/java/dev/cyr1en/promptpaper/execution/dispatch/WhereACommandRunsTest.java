package dev.cyr1en.promptpaper.execution.dispatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Outcome;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.network.FakeNetwork;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.util.PluginLogger;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** The table that says whether a finished command runs on this server or on the proxy. */
class WhereACommandRunsTest extends MockBukkitTest implements Listener {
  private final List<String> ranHere = new ArrayList<>();
  private final List<String> events = new ArrayList<>();
  private final List<DispatchOutcome> outcomes = new ArrayList<>();
  private final AtomicBoolean stillWanted = new AtomicBoolean(true);
  private PluginLogger logger;
  private PlayerMock player;

  @BeforeEach
  void setUpServer() {
    logger = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    server.getPluginManager().registerEvents(this, plugin);
    register("warp");
    register("server");
    player = createPlayer("Ann");
  }

  @AfterEach
  void unregister() {
    HandlerList.unregisterAll((Listener) this);
  }

  @EventHandler
  public void on(PlayerCommandPreprocessEvent event) {
    events.add(event.getMessage());
  }

  private void register(String name) {
    server
        .getCommandMap()
        .register(
            "test",
            new Command(name) {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                ranHere.add(sender.getName() + ": " + label + " " + String.join(" ", args));
                return true;
              }
            });
  }

  private void dispatch(String command, DispatchMode mode, CommandOrigin origin) {
    dispatch(command, mode, origin, Message.Orders.NONE);
  }

  private void dispatch(
      String command, DispatchMode mode, CommandOrigin origin, Message.Orders orders) {
    var permissions =
        mode == DispatchMode.ATTACHMENT
            ? new PermissionAttachmentContext("key", List.of("some.permission"))
            : null;
    new PaperPrimaryCommandDispatcher(plugin, scheduler)
        .dispatch(
            new PrimaryDispatchRequest(
                player, command, mode, permissions, null, null, stillWanted::get, origin, orders),
            outcomes::add);
    performOneTick();
  }

  private void typedHere(String command) {
    dispatch(command, DispatchMode.PLAYER, CommandOrigin.SERVER);
  }

  private void typedOnTheProxy(String command) {
    dispatch(command, DispatchMode.PLAYER, CommandOrigin.PROXY);
  }

  private void proxySays(Outcome outcome) {
    network.answer(
        Message.Run.class, run -> new Message.RunResult(run.request(), outcome, "a reason"));
    network.answer(
        Message.Go.class, go -> new Message.RunResult(go.request(), Outcome.ACCEPTED, ""));
  }

  private DispatchOutcome outcome() {
    assertEquals(1, outcomes.size(), "exactly one outcome");
    return outcomes.getFirst();
  }

  private List<String> sentToTheProxy() {
    return network.sent(Message.Run.class).stream().map(Message.Run::line).toList();
  }

  private List<Message.Go> saidToGo() {
    return network.sent(Message.Go.class);
  }

  private void assertRanOnlyHere(String line) {
    assertTrue(outcome().isSuccess());
    assertFalse(outcome().elsewhere());
    assertEquals(List.of(line), ranHere);
  }

  private void assertRanOnlyOnTheProxy(String line) {
    assertTrue(outcome().isSuccess());
    assertTrue(outcome().elsewhere());
    assertEquals(List.of(line), sentToTheProxy());
    long run = network.sent(Message.Run.class).getFirst().request();
    assertEquals(List.of(run), saidToGo().stream().map(Message.Go::run).toList());
    assertEquals(
        List.of(), network.sent(Message.MayLeave.class), "something may still have to run");
    outcome().whenOver().run();
    assertEquals(List.of(new Message.MayLeave(run)), network.sent(Message.MayLeave.class));
    assertEquals(List.of(), ranHere);
    assertEquals(List.of(), events, "plugins here never see proxy commands");
  }

  // ---- One test for each row ----------------------------------------------------------------

  @ParameterizedTest
  @EnumSource(DispatchMode.class)
  void aCommandFromTheConsoleAlwaysRunsHere(DispatchMode mode) {
    network.link(player, "lobby", "server");
    dispatch("server pvp", mode, CommandOrigin.DELEGATE);

    var sender = mode == DispatchMode.CONSOLE ? "CONSOLE" : "Ann";
    assertRanOnlyHere(sender + ": server pvp");
    assertEquals(List.of(), sentToTheProxy());
  }

  @Test
  void aTypedProxyCommandRunsOnTheProxyEvenIfThisServerKnowsItToo() {
    network.link(player, "lobby");
    proxySays(Outcome.ACCEPTED);
    typedOnTheProxy("server pvp");

    assertRanOnlyOnTheProxy("server pvp");
  }

  @Test
  void aMenuCommandRunsOnTheProxyIfTheProxyOwnsIt() {
    network.link(player, "lobby", "server");
    proxySays(Outcome.ACCEPTED);
    typedHere("SERVER pvp");

    assertRanOnlyOnTheProxy("SERVER pvp");
  }

  @Test
  void aMenuCommandRunsHereIfTheProxyDoesNotOwnIt() {
    network.link(player, "lobby", "server");
    proxySays(Outcome.NOT_MINE);
    typedHere("server pvp");

    assertRanOnlyHere("Ann: server pvp");
    assertEquals(List.of("/server pvp"), events);
  }

  @Test
  void aCommandThisServerKnowsRunsHereWithoutAskingTheProxy() {
    network.link(player, "lobby", "server");
    typedHere("warp spawn");

    assertRanOnlyHere("Ann: warp spawn");
    assertEquals(List.of(), network.sent);
  }

  @Test
  void aCommandOnlyTheProxyKnowsRunsNowhereAndTheConsoleLearnsWhatToAdd() {
    network.link(player, "lobby", "server");
    proxySays(Outcome.REFUSED);
    typedHere("send Bob pvp");

    assertEquals(DispatchErrorKind.PROXY_REFUSED, outcome().error().kind());
    assertEquals("network.command.refused", outcome().error().kind().messageKey());
    assertEquals(List.of("send Bob pvp"), sentToTheProxy());
    assertEquals(List.of(), events);
    verify(logger)
        .warn(
            contains("add %s to menu-commands"), eq("send"), eq("Ann"), eq("a reason"), eq("send"));
  }

  // ---- What surrounds the table -------------------------------------------------------------

  @Test
  void aCommandNobodyKnowsIsLeftToThisServer() {
    network.link(player, "lobby");
    proxySays(Outcome.NOT_MINE);
    typedHere("typo spawn");

    assertEquals(List.of("/typo spawn"), events, "a plugin may handle it in the event");
    assertEquals(DispatchErrorKind.DISPATCH_RETURNED_FALSE, outcome().error().kind());
  }

  @Test
  void aTypedCommandTheProxyRefusesIsNotBlamedOnTheList() {
    network.link(player, "lobby");
    proxySays(Outcome.REFUSED);
    typedOnTheProxy("server pvp");

    assertEquals(DispatchErrorKind.PROXY_REFUSED, outcome().error().kind());
    assertEquals(List.of(), ranHere);
    verify(logger, never()).warn(contains("menu-commands"), any(), any(), any(), any());
    verify(logger).warn(contains("refused"), eq("server"), eq("Ann"), eq("a reason"));
  }

  @ParameterizedTest
  @EnumSource(
      value = CommandOrigin.class,
      names = {"SERVER", "PROXY"})
  void anUnansweredCommandFailsAndIsNeverTriedAgain(CommandOrigin origin) {
    network.link(player, "lobby", "server");
    dispatch("server pvp", DispatchMode.PLAYER, origin);

    assertEquals(List.of(), outcomes, "still waiting");
    var asked = network.waiting.getFirst();
    assertEquals(Network.COMMAND, asked.limit);
    asked.silence();
    performTicks(100);

    assertEquals(DispatchErrorKind.PROXY_SILENT, outcome().error().kind());
    assertEquals(List.of("server pvp"), sentToTheProxy());
    assertEquals(List.of(), saidToGo(), "or it would still run there");
    assertEquals(List.of(), ranHere);
    assertEquals(List.of(), events);
  }

  @Test
  void withoutAProxyEverythingRunsHereAtOnce() {
    typedHere("server pvp");
    assertRanOnlyHere("Ann: server pvp");
    outcomes.clear();

    typedHere("typo spawn");
    assertEquals(DispatchErrorKind.DISPATCH_RETURNED_FALSE, outcome().error().kind());
    assertEquals(List.of(), network.sent);
  }

  @Test
  void aTypedProxyCommandDoesNotFallBackToThisServerWhenTheLinkIsGone() {
    typedOnTheProxy("server pvp");

    assertEquals(DispatchErrorKind.PROXY_SILENT, outcome().error().kind());
    assertEquals(List.of(), ranHere);
  }

  @Test
  void aPlayerWhoJustJoinedIsNotTakenForOneWithoutAProxy() {
    network.standing(player, Network.Standing.JOINING);
    typedHere("server pvp");
    assertEquals(List.of(), sentToTheProxy(), "menu-commands are not known yet");
    assertEquals(List.of(), ranHere);

    proxySays(Outcome.ACCEPTED);
    network.link(player, "lobby", "server");
    network.waiting.getFirst().silence();

    assertRanOnlyOnTheProxy("server pvp");
  }

  @Test
  void aPlayerTheProxyNeverGreetsRunsItHere() {
    network.standing(player, Network.Standing.JOINING);
    typedHere("server pvp");
    network.waiting.getFirst().silence();
    performOneTick();

    assertRanOnlyHere("Ann: server pvp");
    assertEquals(List.of(), sentToTheProxy());
  }

  @Test
  void aCommandNobodyWantsAnyMoreDoesNotRunAfterTheWait() {
    network.link(player, "lobby", "server");
    typedHere("server pvp");
    stillWanted.set(false);
    var asked = network.waiting.getFirst();
    asked.answer(
        new Message.RunResult(((Message.Run) asked.question).request(), Outcome.NOT_MINE, ""));
    performOneTick();

    assertEquals(DispatchErrorKind.EXECUTION_CANCELLED, outcome().error().kind());
    assertEquals(List.of(), ranHere);
  }

  private void accept() {
    var asked = network.waiting.getFirst();
    asked.answer(
        new Message.RunResult(((Message.Run) asked.question).request(), Outcome.ACCEPTED, ""));
    performOneTick();
  }

  @Test
  void aCommandNobodyWantsAnyMoreDoesNotRunOnTheProxyEither() {
    network.link(player, "lobby");
    typedOnTheProxy("server pvp");
    stillWanted.set(false);
    accept();

    assertEquals(DispatchErrorKind.EXECUTION_CANCELLED, outcome().error().kind());
    assertEquals(List.of(), saidToGo());
  }

  /** The proxy has accepted a command, and now has the word to run it. */
  private FakeNetwork.Waiting toldToGo() {
    network.link(player, "lobby");
    proxySays(Outcome.ACCEPTED);
    network.hold(Message.Go.class);
    typedOnTheProxy("server pvp");
    assertEquals(List.of(), outcomes, "still waiting");
    var asked = network.waiting.getFirst();
    assertEquals(Network.GO, asked.limit);
    return asked;
  }

  private void answer(FakeNetwork.Waiting go, Outcome outcome) {
    go.answer(new Message.RunResult(((Message.Go) go.question).request(), outcome, ""));
  }

  @Test
  void aCommandSucceedsOnceTheProxySaysThatItRuns() {
    answer(toldToGo(), Outcome.ACCEPTED);
    assertRanOnlyOnTheProxy("server pvp");
  }

  @Test
  void aCommandDidNotRunIfTheProxyWasToldTooLate() {
    answer(toldToGo(), Outcome.REFUSED);
    assertEquals(DispatchErrorKind.PROXY_SILENT, outcome().error().kind());
    assertEquals(List.of(), ranHere);
    assertEquals(List.of(), network.sent(Message.MayLeave.class));
  }

  @Test
  void anotherPluginOnTheProxyMayCancelACommandAsOneHereMay() {
    answer(toldToGo(), Outcome.CANCELLED);
    assertTrue(outcome().isCancelledByListener());
    assertNull(outcome().error().kind().messageKey());
    assertEquals(List.of(), ranHere);
    assertEquals(List.of(), network.sent(Message.MayLeave.class));
  }

  @Test
  void anotherPluginOnTheProxyMayMakeACommandOneThatIsNotThere() {
    answer(toldToGo(), Outcome.NOT_MINE);
    assertEquals(DispatchErrorKind.PROXY_REFUSED, outcome().error().kind());
    assertEquals(List.of(), ranHere, "it was meant for the proxy");
    assertEquals(List.of(), network.sent(Message.MayLeave.class));
  }

  @Test
  void aCommandMayHaveRunIfTheProxyDoesNotSay() {
    toldToGo().silence();
    var kind = outcome().error().kind();
    assertEquals(DispatchErrorKind.UNCONFIRMED, kind);
    assertTrue(kind.mayHaveRun());
    assertEquals("network.command.unconfirmed", kind.messageKey());
    assertEquals(1, saidToGo().size(), "never said twice");
    assertEquals(List.of(), network.sent(Message.MayLeave.class));
    assertEquals(List.of(), ranHere);
  }

  @Test
  void aCommandNobodyWantsAnyMoreIsNotSentAfterTheGreeting() {
    network.standing(player, Network.Standing.JOINING);
    typedHere("server pvp");
    stillWanted.set(false);
    network.link(player, "lobby", "server");
    network.waiting.getFirst().silence();
    performOneTick();

    assertEquals(DispatchErrorKind.EXECUTION_CANCELLED, outcome().error().kind());
    assertEquals(List.of(), sentToTheProxy());
    assertEquals(List.of(), ranHere);
  }

  @Test
  void theOrdersOfACommandTravelWithIt() {
    var orders =
        new Message.Orders(
            Message.NO_PRESETS,
            List.of(new Message.Order("post_commands/log", null, List.of("Bob"))));
    network.link(player, "lobby");
    proxySays(Outcome.ACCEPTED);
    dispatch("server pvp", DispatchMode.PLAYER, CommandOrigin.PROXY, orders);

    assertEquals(orders, network.sent(Message.Run.class).getFirst().orders());
  }
}

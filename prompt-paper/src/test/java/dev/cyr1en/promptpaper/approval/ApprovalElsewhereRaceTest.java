package dev.cyr1en.promptpaper.approval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Decision;
import dev.cyr1en.promptpaper.command.ApprovalAnswerCommand;
import dev.cyr1en.promptpaper.command.CancelCommand;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.dispatch.PaperImmediateActionDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PaperPrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.FakeNetwork;
import dev.cyr1en.promptpaper.network.Network;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.LongFunction;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.ArgumentMatchers;

/** Moments in which the proxy, the asker and the target act at the same time. */
class ApprovalElsewhereRaceTest extends ApprovalFlowTestBase {

  private static final UUID BOB = UUID.randomUUID();

  private PlayerMock alice;

  @BeforeEach
  void linkAlice() {
    alice = createPlayer("Alice");
    network.link(alice, "here");
    network.answer(
        Message.Confirm.class,
        asked ->
            new Message.ConfirmResult(
                asked.request(), new Message.ConfirmResult.Found(BOB, "Bob", "factions")));
  }

  private void run(String target) {
    runGated(alice, "give Bob", List.of(), gate("ask", target).withNetwork(true));
  }

  private FakeNetwork.Waiting asked() {
    return network.waiting.getLast();
  }

  private static Message.AskResult result(FakeNetwork.Waiting asked, Decision decision) {
    var question = assertInstanceOf(Message.Ask.class, asked.question);
    return new Message.AskResult(question.request(), decision);
  }

  @Test
  void anAnswerThatCrossesACancelIsIgnored() {
    run("Bob");
    var asked = asked();
    new CancelCommand(plugin).executeCancel(alice);

    asked.answer(result(asked, Decision.YES));

    assertEquals(List.of(), commandExecutions);
    assertEquals(
        List.of(new Message.AskCancel(((Message.Ask) asked.question).request())),
        network.sent(Message.AskCancel.class));
  }

  @Test
  void aCancelBeforeTheTargetIsFoundAsksNobody() {
    network.hold(Message.Confirm.class);
    run("Bob");
    var confirm = asked();
    new CancelCommand(plugin).executeCancel(alice);

    confirm.answer(
        new Message.ConfirmResult(
            ((Message.Confirm) confirm.question).request(),
            new Message.ConfirmResult.Found(BOB, "Bob", "factions")));

    assertEquals(List.of(), network.sent(Message.Ask.class));
    assertEquals(0, approvalCoordinator.pendingApprovalCount());
    assertEquals(0, approvalCoordinator.boundPlansCount());
  }

  @Test
  void aSilentProxyCountsAsDeniedAfterTheLimitOfTheGate() {
    run("Bob");
    assertEquals(Duration.ofSeconds(60), asked().limit);
    asked().silence();

    assertEquals(List.of("refused ask"), commandExecutions);
    assertEquals(1, network.sent(Message.AskCancel.class).size(), "it may still be open there");
  }

  @Test
  void aProxyThatDoesNotFindTheTargetInTimeFailsTheCommand() {
    network.hold(Message.Confirm.class);
    run("Bob");
    assertEquals(Network.REPLY, asked().limit);
    asked().silence();

    assertEquals(
        List.of(
            "prompt.error.command_failed [message=The proxy did not answer in time, so target"
                + " approver 'Bob' could not be found]"),
        messages(alice));
    assertEquals(List.of(), commandExecutions, "nobody was asked, so nobody denied it");
    assertEquals(0, approvalCoordinator.boundPlansCount());
  }

  @Test
  void aTargetWhoseServerIsSilentIsNotSaidToBeOffline() {
    network.answer(Message.Confirm.class, asked -> Message.ConfirmResult.noAnswer(asked.request()));
    run("Bob");

    assertEquals(
        List.of(
            "prompt.error.command_failed [message=Their server did not answer in time, so target"
                + " approver 'Bob' could not be found]"),
        messages(alice));
    assertEquals(List.of(), commandExecutions, "nobody was asked, so nobody denied it");
    assertEquals(0, approvalCoordinator.boundPlansCount());
  }

  @Test
  void theTimeRunsOutOnceWhileTheTargetIsBetweenServers() {
    registerPromptHandlers(screenManager);
    var carol = createPlayer("Carol");
    run("Carol");
    when(capabilityClock.instant()).thenReturn(START.plus(Duration.ofMillis(58_400)));
    carol.disconnect();

    var question = assertInstanceOf(Message.Ask.class, asked().question);
    assertEquals(carol.getUniqueId().toString(), question.target());
    assertEquals(1_600, question.millis());
    assertEquals(true, question.justLeft());
    performTicks(60 * 20 + 1);
    assertEquals(List.of(), commandExecutions, "the old time limit no longer counts");

    var asked = asked();
    asked.silence();
    asked.answer(result(asked, Decision.TIMED_OUT));
    assertEquals(List.of("refused ask"), commandExecutions);
  }

  @Test
  void aTargetWhoLeftBeforeTheirTurnMayStillBeArrivingElsewhere() {
    registerPromptHandlers(screenManager);
    var carol = createPlayer("Carol");
    var dave = createPlayer("Dave");
    runGated(
        alice,
        "give Bob",
        List.of(),
        gate("first", "Dave"),
        gate("ask", "Carol").withNetwork(true));
    carol.disconnect();
    ApprovalAnswerCommand.approve(plugin).executeAnswer(dave);

    var question = assertInstanceOf(Message.Ask.class, asked().question);
    assertEquals(true, question.justLeft());
    assertEquals(60_000, question.millis());
  }

  @Test
  void theProxyHearsOfATargetWhoVanishedWithoutAnEventBeforeTheirTurn() {
    var carol = createPlayer("Carol");
    var dave = createPlayer("Dave");
    runGated(
        alice,
        "give Bob",
        List.of(),
        gate("first", "Dave"),
        gate("ask", "Carol").withNetwork(true));
    hooks.replace(VanishProvider.class, player -> player == carol);
    ApprovalAnswerCommand.approve(plugin).executeAnswer(dave);

    assertInstanceOf(Message.Ask.class, asked().question);
    assertEquals(List.of(carol.getUniqueId()), network.refreshed);
  }

  /** Bukkit hands out players on any thread, but only their own scheduler may ask about them. */
  @Test
  void aTargetIsOnlyLookedAtOnTheirOwnScheduler() {
    createPlayer("Carol");
    var dave = createPlayer("Dave");
    var onScheduler = new AtomicBoolean();
    hooks.replace(
        VanishProvider.class,
        player -> {
          assertTrue(onScheduler.get());
          return false;
        });
    useSchedulers(
        player ->
            (task, retired) -> {
              onScheduler.set(true);
              task.run();
              onScheduler.set(false);
            });

    runGated(
        alice,
        "give Bob",
        List.of(),
        gate("first", "Dave"),
        gate("ask", "Carol").withNetwork(true));
    ApprovalAnswerCommand.approve(plugin).executeAnswer(dave);

    assertEquals(1, approvalCoordinator.pendingApprovalCount());
    assertEquals(List.of(), network.sent(Message.Confirm.class));
  }

  private void useSchedulers(Function<Player, PlayerExecutor> ofPlayer) {
    approvalCoordinator =
        new ApprovalCoordinator(
            plugin,
            scheduler,
            registry,
            screenManager,
            engine,
            capabilityRegistry,
            leaseRegistry,
            new ChatApprovalPresenter(),
            ofPlayer,
            (player, delay, timeout, retired) -> () -> {});
    when(plugin.getApprovalCoordinator()).thenReturn(approvalCoordinator);
    executionCoordinator =
        new ExecutionCoordinator(
            plugin,
            engine,
            registry,
            new PaperPrimaryCommandDispatcher(plugin, scheduler),
            new PaperImmediateActionDispatcher(plugin, scheduler),
            approvalCoordinator,
            player -> (task, retired) -> task.run());
  }

  @Test
  void aTargetFoundElsewhereIsNotSaidToHaveBeenHere() {
    run("Bob");

    assertEquals(false, ((Message.Ask) asked().question).justLeft());
  }

  /** On Folia, the region of the asker can hang while the target changes servers. */
  @ParameterizedTest
  @CsvSource({"55, 5", "59, 1", "60, 0", "70, 0"})
  void theTimeGoesOnWhileTheAskerCannotBeReached(int passed, int left) {
    registerPromptHandlers(screenManager);
    var hangs = new AtomicBoolean();
    var waiting = new ArrayList<Runnable>();
    useSchedulers(
        player ->
            (task, retired) -> {
              if (player == alice && hangs.get()) waiting.add(task);
              else task.run();
            });
    var carol = createPlayer("Carol");
    run("Carol");
    hangs.set(true);
    when(capabilityClock.instant()).thenReturn(START.plus(Duration.ofSeconds(50)));
    carol.disconnect();
    when(capabilityClock.instant()).thenReturn(START.plus(Duration.ofSeconds(passed)));
    hangs.set(false);
    waiting.forEach(Runnable::run);

    var sent = network.sent(Message.Ask.class).stream().map(Message.Ask::millis).toList();
    assertEquals(left == 0 ? List.of() : List.of(left * 1_000), sent);
    if (left > 0) assertEquals(Duration.ofSeconds(left), asked().limit);
    assertEquals(left == 0 ? List.of("refused ask") : List.of(), commandExecutions);
  }

  @Test
  void theTimeThatIsLeftIsCountedWhenTheLinkIsOn() {
    registerPromptHandlers(screenManager);
    var made = questionsOfALinkThatWaits();
    var carol = createPlayer("Carol");
    run("Carol");
    when(capabilityClock.instant()).thenReturn(START.plus(Duration.ofSeconds(50)));
    carol.disconnect();
    when(capabilityClock.instant()).thenReturn(START.plus(Duration.ofSeconds(55)));

    var question = assertInstanceOf(Message.Ask.class, made.getFirst().apply(7));
    when(capabilityClock.instant()).thenReturn(START.plus(Duration.ofSeconds(60)));
    var tooLate = made.getFirst().apply(8);

    assertEquals(5_000, question.millis());
    assertEquals(new Message.AskCancel(8), tooLate);
  }

  @Test
  void aQuestionWithdrawnBeforeTheProxyGreetsIsNeverAsked() {
    var made = questionsOfALinkThatWaits();

    run("Bob");
    new CancelCommand(plugin).executeCancel(alice);

    assertEquals(new Message.AskCancel(7), made.getFirst().apply(7));
  }

  /** The real link makes the message only once it is on, which the fake one does at once. */
  private List<LongFunction<? extends Message>> questionsOfALinkThatWaits() {
    var made = new ArrayList<LongFunction<? extends Message>>();
    var joining = mock(Network.class);
    when(joining.standing(alice.getUniqueId())).thenReturn(Network.Standing.JOINING);
    when(joining.greeting(alice.getUniqueId())).thenReturn(Optional.empty());
    when(joining.ask(any(), any(), ArgumentMatchers.<Class<Message.Reply>>any(), any()))
        .thenAnswer(
            call -> {
              if (call.getArgument(2) == Message.AskResult.class) made.add(call.getArgument(3));
              return call.getArgument(2) == Message.AskResult.class
                  ? new CompletableFuture<>()
                  : CompletableFuture.completedFuture(
                      Optional.of(
                          new Message.ConfirmResult(
                              1, new Message.ConfirmResult.Found(BOB, "Bob", "factions"))));
            });
    when(plugin.network()).thenReturn(joining);
    return made;
  }
}

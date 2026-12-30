package dev.cyr1en.promptpaper.approval;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.DispatchTarget;
import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.logic.transform.TemplateCompiler;
import dev.cyr1en.promptpaper.command.ApprovalAnswerCommand;
import dev.cyr1en.promptpaper.command.CancelCommand;
import dev.cyr1en.promptpaper.command.ResponseCommand;
import dev.cyr1en.promptpaper.engine.InterceptResult;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionStage;
import dev.cyr1en.promptpaper.preset.ApprovalGateDefinition;
import dev.cyr1en.promptpaper.preset.SelfApprovalPolicy;
import dev.cyr1en.promptpaper.testutil.QueuedPlayerMock;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * Alice runs a command behind gate g0 (Carol) and gate g1 (Bob). While Carol has not answered,
 * Alice waits and Bob is reserved. What they are told, and what {@code /commandprompter cancel}
 * does for each of them.
 */
@DisplayName("Messages and cancel for a waiting initiator and a reserved approver")
class ApprovalWaitingPlayersTest extends ApprovalFlowTestBase {

  private static final String PROMPT_COMMAND = "give <#text prompt: 'Amount:'> diamond";

  private CancelCommand cancel;
  private PlayerMock alice;
  private PlayerMock carol;
  private PlayerMock bob;

  @BeforeEach
  void setUpPlayers() {
    cancel = new CancelCommand(plugin);
    alice = createPlayer("Alice");
    carol = createPlayer("Carol");
    bob = createPlayer("Bob");
  }

  private static PostCommandMeta onCancel(String command) {
    return new PostCommandMeta(command, new int[0], 0, true, DispatchTarget.PASSTHROUGH, false);
  }

  private void startTwoGateCommand() {
    runGated(
        alice,
        "give Alice diamond",
        List.of(onCancel("notify withdrawn")),
        gate("g0", "Carol"),
        gate("g1", "Bob"));
    messages(alice);
    messages(carol);
    messages(bob);
  }

  @Test
  @DisplayName("A reserved approver is told who reserved them, not that they have a prompt")
  void reservedApproverIsToldWhoReservedThem() {
    startTwoGateCommand();

    var result = engine.interceptResult(bob, PROMPT_COMMAND);

    assertEquals(InterceptResult.RejectedActiveSession.INSTANCE, result);
    assertEquals(List.of("prompt.error.approval_reserved [initiator=Alice]"), messages(bob));
  }

  @Test
  @DisplayName("The waiting initiator is told their command waits and how to withdraw it")
  void waitingInitiatorIsToldToCancel() {
    startTwoGateCommand();

    var result = engine.interceptResult(alice, PROMPT_COMMAND);

    assertEquals(InterceptResult.RejectedActiveSession.INSTANCE, result);
    assertEquals(List.of("prompt.error.approval_waiting"), messages(alice));
  }

  @Test
  @DisplayName("A real prompt session still gets the generic active-session message")
  void promptSessionKeepsGenericMessage() {
    PlayerMock dave = createPlayer("Dave");
    assertTrue(engine.interceptResult(dave, PROMPT_COMMAND) instanceof InterceptResult.Started);
    messages(dave);

    engine.interceptResult(dave, PROMPT_COMMAND);

    assertEquals(List.of("prompt.error.session_active"), messages(dave));
  }

  @Test
  @DisplayName("Cancel withdraws the initiator's waiting command and releases every reservation")
  void cancelWithdrawsWaitingCommand() {
    startTwoGateCommand();
    var instance = registry.getByInitiator(alice.getUniqueId()).orElseThrow();
    var carolsNonce = capabilityRegistry.getByTarget(carol.getUniqueId()).orElseThrow().nonce();

    cancel.executeCancel(alice);

    assertEquals(List.of("command.cancel.approval_withdrawn"), messages(alice));
    assertEquals(ExecutionStage.CANCELLED, instance.getStage());
    assertEquals(
        List.of("notify withdrawn"), commandExecutions, "on-cancel runs, primary does not");
    assertFalse(registry.hasActiveExecution(alice.getUniqueId()));
    assertEquals(0, leaseRegistry.size(), "Carol and Bob are released");
    assertEquals(0, capabilityRegistry.size());
    assertEquals(0, approvalCoordinator.boundPlansCount());
    assertTrue(approvalCoordinator.pendingApprovalTargets().isEmpty());

    // Carol had been shown the request; Bob had not.
    assertEquals(List.of("command.approval.withdrawn [initiator=Alice]"), messages(carol));
    assertEquals(List.of(), messages(bob));

    // The old button, the typed command and the timeout no longer do anything.
    new ResponseCommand(plugin).executeResponse(carol, carolsNonce, "confirm");
    ApprovalAnswerCommand.approve(plugin).executeAnswer(carol);
    assertEquals(List.of("command.approval.none_pending"), messages(carol));
    server.getScheduler().performTicks(60 * 20 + 1);
    assertEquals(List.of("notify withdrawn"), commandExecutions);

    // Everyone can prompt again.
    for (PlayerMock player : List.of(alice, carol, bob)) {
      assertTrue(
          engine.interceptResult(player, PROMPT_COMMAND) instanceof InterceptResult.Started,
          player.getName());
    }
  }

  @Test
  @DisplayName("Cancel cannot release a reserved approver; it tells them they are reserved")
  void reservedApproverCannotCancelOut() {
    startTwoGateCommand();
    var instance = registry.getByInitiator(alice.getUniqueId()).orElseThrow();

    cancel.executeCancel(bob);
    cancel.executeCancel(carol);

    assertEquals(List.of("prompt.error.approval_reserved [initiator=Alice]"), messages(bob));
    assertEquals(List.of("prompt.error.approval_reserved [initiator=Alice]"), messages(carol));
    assertEquals(ExecutionStage.PRE_DISPATCH_GATES, instance.getStage());
    assertTrue(leaseRegistry.isLeased(bob.getUniqueId()));
    assertTrue(capabilityRegistry.isTargetBusy(carol.getUniqueId()));
    assertTrue(commandExecutions.isEmpty());

    // The presented approver answers with deny instead.
    ApprovalAnswerCommand.deny(plugin).executeAnswer(carol);
    assertEquals(List.of("refused g0", "notify withdrawn"), commandExecutions);
    assertEquals(0, leaseRegistry.size());
  }

  @Test
  @DisplayName("Cancel with nothing to cancel keeps the no-active-prompt message")
  void cancelWithNothingKeepsNotice() {
    cancel.executeCancel(bob);

    assertEquals(List.of("command.cancel.no_active_prompt"), messages(bob));
  }

  @Test
  @DisplayName("Withdrawing a self-approval gate does not notify the initiator as an approver")
  void withdrawingOwnSelfGateNotifiesOnlyOnce() {
    var selfGate =
        new ApprovalGateDefinition(
            "self",
            TemplateCompiler.compile("Alice"),
            TemplateCompiler.compile("Confirm?"),
            60,
            SelfApprovalPolicy.REQUIRE_CONFIRM,
            null);
    runGated(alice, "give Alice diamond", List.of(), selfGate);
    messages(alice);

    cancel.executeCancel(alice);

    assertEquals(List.of("command.cancel.approval_withdrawn"), messages(alice));
    assertEquals(0, leaseRegistry.size());
    assertTrue(commandExecutions.isEmpty());
  }

  @Test
  @DisplayName(
      "A reload tells the waiting initiator and the approver that it took the request back")
  void reloadTellsBothThatTheRequestIsGone() {
    startTwoGateCommand();

    startReload();
    performTicks(5);

    assertEquals(List.of("command.reload.execution_cancelled"), messages(alice));
    assertEquals(List.of("command.reload.approval_cancelled"), messages(carol));
    assertEquals(List.of(), messages(bob));
    assertEquals(List.of(), commandExecutions);
  }

  @Test
  @DisplayName("A command approved before the reload gets to its player is not called cancelled")
  void approvalBeforeTheReloadClearsThePlayerCounts() {
    alice = new QueuedPlayerMock(server, "Alma");
    server.addPlayer(alice);
    runGated(alice, "give Alice diamond", List.of(), gate("g0", "Carol"));
    messages(alice);
    messages(carol);

    startReload();
    ApprovalAnswerCommand.approve(plugin).executeAnswer(carol);
    performTicks(5);

    assertEquals(List.of("give Alice diamond"), commandExecutions);
    assertFalse(messages(alice).contains("command.reload.execution_cancelled"));
    assertFalse(messages(carol).contains("command.reload.approval_cancelled"));
  }
}

package dev.cyr1en.promptpaper.approval;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.logic.transform.TemplateCompiler;
import dev.cyr1en.promptcore.plan.ExecutionPlanDefinition;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptpaper.command.ApprovalAnswerCommand;
import dev.cyr1en.promptpaper.command.ResponseCommand;
import dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionId;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionPlanInstance;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionStage;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationRateLimiter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

@DisplayName("Answering an approval request with /commandprompter approve and deny")
class ApprovalTypedAnswerTest extends ApprovalFlowTestBase {

  private ApprovalAnswerCommand approve;
  private ApprovalAnswerCommand deny;

  @BeforeEach
  void setUpCommands() {
    approve = ApprovalAnswerCommand.approve(plugin);
    deny = ApprovalAnswerCommand.deny(plugin);
  }

  @Test
  @DisplayName("Typed approve has the effect of the Approve button")
  void typedApproveRunsThePrimaryCommand() {
    PlayerMock alice = createPlayer("Alice");
    PlayerMock bob = createPlayer("Bob");
    var instance = runGated(alice, "give Alice diamond", List.of(), gate("g", "Bob"));

    approve.executeAnswer(bob);

    assertEquals(List.of("give Alice diamond"), commandExecutions);
    assertTrue(instance.isTerminal());
    assertEquals(0, leaseRegistry.size());
    assertEquals(0, capabilityRegistry.size());
  }

  @Test
  @DisplayName("Typed deny has the effect of the Deny button: no primary, on-deny runs")
  void typedDenyRunsOnDeny() {
    PlayerMock alice = createPlayer("Alice");
    PlayerMock bob = createPlayer("Bob");
    var instance = runGated(alice, "give Alice diamond", List.of(), gate("g", "Bob"));

    deny.executeAnswer(bob);

    assertEquals(List.of("refused g"), commandExecutions);
    assertEquals(ExecutionStage.CANCELLED, instance.getStage());
    assertEquals(0, leaseRegistry.size());
  }

  @Test
  @DisplayName("A player with no request shown to them is told so and nothing is answered")
  void noPresentedRequestGetsMessage() {
    PlayerMock alice = createPlayer("Alice");
    PlayerMock carol = createPlayer("Carol");
    PlayerMock bob = createPlayer("Bob");
    PlayerMock dave = createPlayer("Dave");
    // Bob is reserved for g1 but has not been shown it: Carol must answer g0 first.
    var instance =
        runGated(alice, "give Alice diamond", List.of(), gate("g0", "Carol"), gate("g1", "Bob"));
    messages(bob);
    messages(dave);

    approve.executeAnswer(bob);
    deny.executeAnswer(dave);

    assertEquals(List.of("command.approval.none_pending"), messages(bob));
    assertEquals(List.of("command.approval.none_pending"), messages(dave));
    assertTrue(commandExecutions.isEmpty());
    assertEquals(ExecutionStage.PRE_DISPATCH_GATES, instance.getStage());
    assertTrue(capabilityRegistry.isTargetBusy(carol.getUniqueId()));
    assertTrue(leaseRegistry.isLeased(bob.getUniqueId()), "Bob stays reserved for g1");

    // Once g0 is approved, g1 reaches Bob and his typed answer counts.
    approve.executeAnswer(carol);
    approve.executeAnswer(bob);
    assertEquals(List.of("give Alice diamond"), commandExecutions);
  }

  @Test
  @DisplayName("A request cannot be answered twice")
  void secondAnswerFindsNothing() {
    PlayerMock alice = createPlayer("Alice");
    PlayerMock bob = createPlayer("Bob");
    runGated(alice, "give Alice diamond", List.of(), gate("g", "Bob"));

    approve.executeAnswer(bob);
    messages(bob);
    deny.executeAnswer(bob);

    assertEquals(List.of("command.approval.none_pending"), messages(bob));
    assertEquals(List.of("give Alice diamond"), commandExecutions);
  }

  @Test
  @DisplayName("An expired request cannot be answered")
  void expiredRequestCannotBeAnswered() {
    PlayerMock alice = createPlayer("Alice");
    PlayerMock bob = createPlayer("Bob");
    var instance = runGated(alice, "give Alice diamond", List.of(), gate("g", "Bob"));
    when(capabilityClock.instant())
        .thenReturn(START.plus(ApprovalCoordinator.capabilityBackstopTtl(60)));
    messages(bob);

    approve.executeAnswer(bob);

    assertEquals(List.of("command.approval.none_pending"), messages(bob));
    assertTrue(commandExecutions.isEmpty());
    assertEquals(ExecutionStage.PRE_DISPATCH_GATES, instance.getStage());
  }

  @Test
  @DisplayName("The answer goes through the button's path and its rate limit")
  void typedAnswerUsesResponsePathAndRateLimit() {
    PlayerMock alice = createPlayer("Alice");
    PlayerMock bob = createPlayer("Bob");
    var limiter = new ConfirmationRateLimiter();
    when(plugin.getRateLimiter()).thenReturn(limiter);
    runGated(alice, "give Alice diamond", List.of(), gate("g", "Bob"));
    for (int i = 0; i < limiter.maxAttempts(); i++) {
      new ResponseCommand(plugin).executeResponse(bob, "a_wrong" + i, "confirm");
    }

    approve.executeAnswer(bob);

    assertTrue(commandExecutions.isEmpty(), "A rate-limited typed answer is dropped like a click");
    assertTrue(capabilityRegistry.isTargetBusy(bob.getUniqueId()));
  }

  @Test
  @DisplayName("The gate callback of a typed answer runs outside the coordinator monitor")
  void typedAnswerCallbackRunsOutsideMonitor() {
    PlayerMock alice = createPlayer("Alice");
    PlayerMock bob = createPlayer("Bob");
    var instance =
        new ExecutionPlanInstance(
            ExecutionId.create(),
            new InputCompletion(
                alice.getUniqueId(),
                1L,
                1L,
                List.of(),
                "give",
                new ExecutionPlanDefinition(
                    TemplateCompiler.compile("give"),
                    List.of(new PreDispatchGateSpec.Approval("g")),
                    List.of()),
                new PresetSnapshot(Map.of(), Map.of(), Map.of("g", gate("g", "Bob")), Map.of(), 1L),
                DispatchContextSnapshot.player()),
            ExecutionStage.PRE_DISPATCH_GATES);
    registry.register(instance);
    var heldLock = new ArrayList<Boolean>();
    approvalCoordinator.evaluateGate(
        alice,
        instance,
        new PreDispatchGateSpec.Approval("g"),
        0,
        result -> heldLock.add(Thread.holdsLock(approvalCoordinator)));

    deny.executeAnswer(bob);

    assertEquals(List.of(false), heldLock);
  }

  @Test
  @DisplayName("The request message offers the typed commands")
  void requestMessageMentionsTypedCommands() {
    PlayerMock alice = createPlayer("Alice");
    PlayerMock bob = createPlayer("Bob");
    messages(bob);

    runGated(alice, "give Alice diamond", List.of(), gate("g", "Bob"));

    var received = messages(bob);
    assertEquals(1, received.size());
    assertTrue(received.getFirst().startsWith("Approve g?"), received.getFirst());
    assertTrue(received.getFirst().endsWith("command.approval.typed_hint"), received.getFirst());
  }

  @Test
  @DisplayName("Console gets the players-only message")
  void consoleIsRefused() {
    var console = mock(CommandSender.class);

    approve.executeAnswer(console);

    verify(console).sendMessage(Component.text("command.error.players_only"));
  }

  @Test
  @DisplayName("The commands need no permission")
  void commandsNeedNoPermission() {
    var sender = mock(CommandSender.class);
    assertTrue(approve.allowed(sender));
    assertTrue(deny.allowed(sender));
  }
}

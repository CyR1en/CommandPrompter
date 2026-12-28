package dev.cyr1en.promptpaper.approval;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.logic.transform.TemplateCompiler;
import dev.cyr1en.promptcore.plan.ExecutionPlanDefinition;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.preset.ApprovalGateDefinition;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.SelfApprovalPolicy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** A gate can ask the player who was picked, and tell what is known about them. */
class ApprovalPickedPlayerTest extends ApprovalFlowTestBase {

  private PlayerMock alice;
  private PlayerMock bob;

  @BeforeEach
  void setUpPlayers() {
    alice = createPlayer("Alice");
    bob = createPlayer("Bob");
  }

  private void run(String target, String message, PickedPlayer picked) {
    var gate =
        new ApprovalGateDefinition(
            "ask",
            TemplateCompiler.compile(target),
            TemplateCompiler.compile(message),
            60,
            SelfApprovalPolicy.AUTO_APPROVE,
            null);
    var completion =
        new InputCompletion(
                alice.getUniqueId(),
                1L,
                1L,
                List.of("Bob"),
                "give Bob",
                new ExecutionPlanDefinition(
                    TemplateCompiler.compile("give Bob"),
                    List.of(new PreDispatchGateSpec.Approval("ask")),
                    List.of()),
                new PresetSnapshot(Map.of(), Map.of(), Map.of("ask", gate), Map.of(), 1L),
                DispatchContextSnapshot.player(),
                List.of())
            .withPickedPlayers(Map.of(0, picked));
    executionCoordinator.coordinate(alice, completion);
  }

  @Test
  void theTargetOfAGateCanBeTheUuidOfThePickedPlayer() {
    run("{0.uuid}", "May I?", new PickedPlayer(bob.getUniqueId(), "Bob", ""));

    assertTrue(capabilityRegistry.getByTarget(bob.getUniqueId()).isPresent());
    assertEquals(List.of(), commandExecutions, "the command waits for Bob");
  }

  @Test
  void theMessageOfAGateTellsWhatIsKnownAboutThePickedPlayer() {
    run(
        "Bob",
        "To {0} on {0.server:upper} as {0.uuid}?",
        new PickedPlayer(bob.getUniqueId(), "Bob", "survival"));

    var shown = String.join("\n", messages(bob));
    assertTrue(shown.contains("To Bob on SURVIVAL as " + bob.getUniqueId() + "?"), shown);
  }

  @Test
  void aGateWithoutTheServerItAsksAboutDoesNotRunTheCommand() {
    run("Bob", "On {0.server}?", new PickedPlayer(bob.getUniqueId(), "Bob", ""));

    assertEquals(List.of(), commandExecutions);
    assertTrue(capabilityRegistry.getByTarget(bob.getUniqueId()).isEmpty());
  }
}

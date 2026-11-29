package dev.cyr1en.promptpaper.execution.coordinator;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.DispatchTarget;
import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.SessionResult;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchOutcome;
import dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionStage;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.ExecutionPolicy;
import dev.cyr1en.promptpaper.preset.PostCommand;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * The pre-dispatch refusal of a command that references a console preset uses the same rule as the
 * dispatcher: only {@code promptpaper.pcm.console} grants it.
 */
@DisplayName("Pre-dispatch console preset check follows promptpaper.pcm.console")
class ConsolePresetPreDispatchAuthorityTest extends MockBukkitTest {

  private ExecutionRegistry registry;
  private PromptEngine engine;

  @BeforeEach
  void setup() {
    registry = new ExecutionRegistry();
    org.mockito.Mockito.lenient().when(plugin.getExecutionRegistry()).thenReturn(registry);
    engine = new PromptEngine(plugin, scheduler, null, registry);
  }

  private record Run(boolean ran, List<String> primary, List<String> actions) {}

  private Run coordinate(PlayerMock player) {
    var reward =
        new PostCommand(
            "reward", "give {player} diamond", ExecutionPolicy.ON_COMPLETE, ExecuteAs.CONSOLE, 0);
    var snapshot = new PresetSnapshot(Map.of(), Map.of("reward", reward), Map.of(), Map.of(), 1L);
    var pcm = new PostCommandMeta("reward", new int[0], 0, false, DispatchTarget.PLAYER, true);
    var primary = new ArrayList<String>();
    var actions = new ArrayList<String>();
    var coordinator =
        new ExecutionCoordinator(
            plugin,
            engine,
            registry,
            (req, cb) -> {
              primary.add(req.command());
              cb.onComplete(DispatchOutcome.success());
            },
            (req, cb) -> {
              actions.add(req.command());
              cb.onComplete(DispatchOutcome.success());
            },
            p -> (task, retired) -> task.run());
    var sessionResult = new SessionResult("pay 5", List.of(), List.of(), List.of(pcm));
    var completion =
        InputCompletion.of(
            player.getUniqueId(),
            1L,
            1L,
            sessionResult,
            null,
            snapshot,
            DispatchContextSnapshot.player(),
            List.of(pcm));
    var instance = coordinator.coordinate(player, completion, sessionResult);
    if (instance.isPresent()) {
      assertEquals(ExecutionStage.COMPLETED, instance.get().getStage());
    }
    return new Run(instance.isPresent(), primary, actions);
  }

  @Test
  @DisplayName("promptpaper.consoledelegate alone is refused before the primary runs")
  void consoleDelegatePermissionAloneIsRefused() {
    var player = createPlayer("DelegateOnly");
    player.addAttachment(plugin, "promptpaper.consoledelegate", true);

    var run = coordinate(player);

    assertFalse(run.ran());
    assertTrue(run.primary().isEmpty(), "Primary command must not run");
    assertTrue(run.actions().isEmpty());
  }

  @Test
  @DisplayName("An op whose promptpaper.pcm.console is negated is refused before the primary runs")
  void opWithNegatedNodeIsRefused() {
    var player = createPlayer("NegatedOp");
    player.setOp(true);
    player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, false);

    var run = coordinate(player);

    assertFalse(run.ran());
    assertTrue(run.primary().isEmpty(), "Primary command must not run");
    assertTrue(run.actions().isEmpty());
  }

  @Test
  @DisplayName("A player holding promptpaper.pcm.console runs the primary and the console preset")
  void explicitGrantRuns() {
    var player = createPlayer("Granted");
    player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);

    var run = coordinate(player);

    assertTrue(run.ran());
    assertEquals(List.of("pay 5"), run.primary());
    assertEquals(List.of("give Granted diamond"), run.actions());
  }
}

package dev.cyr1en.promptpaper.execution.coordinator;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.DispatchTarget;
import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.logic.transform.TemplateCompiler;
import dev.cyr1en.promptcore.plan.ExecutionPlanDefinition;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchOutcome;
import dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.ExecutionPolicy;
import dev.cyr1en.promptpaper.preset.PostCommand;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The last check before a console command runs also covers {@code {N.server}}, for a finished
 * command whose pick was not checked in the prompt.
 */
class PickedPlayerDispatchTest extends MockBukkitTest {

  private static final String COMMAND = "log {0.server}";

  /** The console commands that run, after a pick on this server. */
  private List<String> run(String pickedServer, List<PreDispatchGateSpec> gates) {
    var registry = new ExecutionRegistry();
    var actions = new ArrayList<String>();
    var coordinator =
        new ExecutionCoordinator(
            plugin,
            new PromptEngine(plugin, scheduler, null, registry),
            registry,
            (request, callback) -> callback.onComplete(DispatchOutcome.success()),
            (request, callback) -> {
              actions.add(request.command());
              callback.onComplete(DispatchOutcome.success());
            },
            (p, instance, spec, gateIndex, callback) ->
                callback.onResult(
                    PreDispatchGateResult.denied(
                        TrustedPresetAction.of(COMMAND, ExecuteAs.CONSOLE))),
            p -> (task, retired) -> task.run());
    var player = createPlayer("Ann");
    player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);
    var after =
        new PostCommand("after", COMMAND, ExecutionPolicy.ON_COMPLETE, ExecuteAs.CONSOLE, 0, false);
    var completion =
        new InputCompletion(
                player.getUniqueId(),
                1L,
                1L,
                List.of("Bob"),
                "tpa Bob",
                new ExecutionPlanDefinition(TemplateCompiler.compile("tpa Bob"), gates, List.of()),
                new PresetSnapshot(Map.of(), Map.of("after", after), Map.of(), Map.of(), 1L),
                DispatchContextSnapshot.player(),
                List.of(
                    new PostCommandMeta(
                        "after", new int[0], 0, false, DispatchTarget.PLAYER, true)))
            .withPickedPlayers(Map.of(0, new PickedPlayer(UUID.randomUUID(), "Bob", pickedServer)));
    coordinator.coordinate(player, completion);
    return actions;
  }

  @Test
  void aConsolePostCommandDoesNotRunWithAServerOfTwoWords() {
    assertEquals(List.of("log survival"), run("survival", List.of()));
    assertEquals(List.of(), run("my server", List.of()));
  }

  @Test
  void aConsoleOnDenyCommandDoesNotRunWithAServerOfTwoWords() {
    var gate = List.<PreDispatchGateSpec>of(new PreDispatchGateSpec.Approval("ask"));

    assertEquals(List.of("log survival"), run("survival", gate));
    assertEquals(List.of(), run("my server", gate));
  }
}

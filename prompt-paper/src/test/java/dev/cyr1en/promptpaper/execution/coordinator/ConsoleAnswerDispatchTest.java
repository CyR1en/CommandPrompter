package dev.cyr1en.promptpaper.execution.coordinator;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.DispatchTarget;
import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.SessionResult;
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
import dev.cyr1en.promptpaper.preset.ConditionalPostCommandDefinition;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.ExecutionPolicy;
import dev.cyr1en.promptpaper.preset.PostCommand;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * The second line of defence: a console preset action is not dispatched when an answer it inserts
 * is not a single argument, unless the action sets {@code allow_args}.
 */
@DisplayName("Console preset actions refuse answers that are not a single argument")
class ConsoleAnswerDispatchTest extends MockBukkitTest {

  private ExecutionRegistry registry;
  private PromptEngine engine;
  private PlayerMock player;

  @BeforeEach
  void setup() {
    registry = new ExecutionRegistry();
    org.mockito.Mockito.lenient().when(plugin.getExecutionRegistry()).thenReturn(registry);
    engine = new PromptEngine(plugin, scheduler, null, registry);
    player = createPlayer("Initiator");
    player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);
  }

  private record Run(List<String> primary, List<String> actions) {}

  private Run runPostCommand(PresetSnapshot snapshot, String presetId, List<String> answers) {
    var pcm = new PostCommandMeta(presetId, new int[0], 0, false, DispatchTarget.PLAYER, true);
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
    var sessionResult = new SessionResult("pay 5", answers, List.of(pcm), List.of());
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
    coordinator.coordinate(player, completion, sessionResult);
    return new Run(primary, actions);
  }

  private static PresetSnapshot postCommands(PostCommand... commands) {
    var map = new java.util.LinkedHashMap<String, PostCommand>();
    for (var command : commands) map.put(command.id(), command);
    return new PresetSnapshot(Map.of(), map, Map.of(), Map.of(), 1L);
  }

  private static PostCommand gift(ExecuteAs as, boolean allowArgs) {
    return new PostCommand(
        "gift", "give {0} diamond 1", ExecutionPolicy.ON_COMPLETE, as, 0, allowArgs);
  }

  @Test
  void consolePostCommandIsNotDispatchedWithASelectorAnswer() {
    var run = runPostCommand(postCommands(gift(ExecuteAs.CONSOLE, false)), "gift", List.of("@a"));

    assertEquals(List.of(), run.actions());
  }

  @Test
  void consolePostCommandIsNotDispatchedWithAMultiArgumentAnswer() {
    var run =
        runPostCommand(
            postCommands(gift(ExecuteAs.CONSOLE, false)),
            "gift",
            List.of("Steve diamond_block 64"));

    assertEquals(List.of(), run.actions());
  }

  @Test
  void consolePostCommandRunsWithASingleArgument() {
    var run =
        runPostCommand(postCommands(gift(ExecuteAs.CONSOLE, false)), "gift", List.of("Steve"));

    assertEquals(List.of("give Steve diamond 1"), run.actions());
  }

  @Test
  void allowArgsOnThePresetLiftsTheRule() {
    var run = runPostCommand(postCommands(gift(ExecuteAs.CONSOLE, true)), "gift", List.of("@a"));

    assertEquals(List.of("give @a diamond 1"), run.actions());
  }

  @Test
  void aPlayerPostCommandIsUnaffected() {
    var run = runPostCommand(postCommands(gift(ExecuteAs.PLAYER, false)), "gift", List.of("@a"));

    assertEquals(List.of("give @a diamond 1"), run.actions());
  }

  @Test
  void anUnreferencedAnswerDoesNotMatter() {
    var log =
        new PostCommand("log", "say {1}", ExecutionPolicy.ON_COMPLETE, ExecuteAs.CONSOLE, 0, false);
    var run = runPostCommand(postCommands(log), "log", List.of("free text here", "Steve"));

    assertEquals(List.of("say Steve"), run.actions());
  }

  @Test
  void consoleBranchOfAConditionalPostCommandIsNotDispatchedWithAnUnsafeAnswer() {
    var conditional =
        ConditionalPostCommandDefinition.compile(
            "cond",
            "{0} equals \"Steve diamond\"",
            ExecutionPolicy.ON_COMPLETE,
            TrustedPresetAction.of("give {0} diamond", ExecuteAs.CONSOLE),
            null);
    var snapshot =
        new PresetSnapshot(Map.of(), Map.of(), Map.of(), Map.of("cond", conditional), 1L);

    var run = runPostCommand(snapshot, "cond", List.of("Steve diamond"));

    assertEquals(List.of(), run.actions());
  }

  @Test
  void allowArgsOnAConditionalBranchLiftsTheRule() {
    var conditional =
        ConditionalPostCommandDefinition.compile(
            "cond",
            "{0} equals \"Steve diamond\"",
            ExecutionPolicy.ON_COMPLETE,
            TrustedPresetAction.of("give {0}", ExecuteAs.CONSOLE).withAllowArgs(true),
            null);
    var snapshot =
        new PresetSnapshot(Map.of(), Map.of(), Map.of(), Map.of("cond", conditional), 1L);

    var run = runPostCommand(snapshot, "cond", List.of("Steve diamond"));

    assertEquals(List.of("give Steve diamond"), run.actions());
  }

  private List<String> runOnDeny(TrustedPresetAction onDeny, List<String> answers) {
    var actions = new ArrayList<String>();
    PreDispatchGateHandler gateHandler =
        (p, instance, spec, gateIndex, callback) ->
            callback.onResult(PreDispatchGateResult.denied(onDeny));
    var coordinator =
        new ExecutionCoordinator(
            plugin,
            engine,
            registry,
            (req, cb) -> cb.onComplete(DispatchOutcome.success()),
            (req, cb) -> {
              actions.add(req.command());
              cb.onComplete(DispatchOutcome.success());
            },
            gateHandler,
            p -> (task, retired) -> task.run());
    var plan =
        new ExecutionPlanDefinition(
            TemplateCompiler.compile("primary"),
            List.of(new PreDispatchGateSpec.Approval("gate_1")),
            List.of());
    var completion =
        new InputCompletion(
            player.getUniqueId(),
            1L,
            1L,
            answers,
            "primary",
            plan,
            PresetSnapshot.empty(),
            DispatchContextSnapshot.player());
    coordinator.coordinate(player, completion);
    return actions;
  }

  @Test
  void consoleOnDenyActionIsNotDispatchedWithAnUnsafeAnswer() {
    var actions = runOnDeny(TrustedPresetAction.of("kick {0}", ExecuteAs.CONSOLE), List.of("@a"));

    assertEquals(List.of(), actions);
  }

  @Test
  void consoleOnDenyActionWithAllowArgsIsDispatched() {
    var actions =
        runOnDeny(
            TrustedPresetAction.of("kick {0}", ExecuteAs.CONSOLE).withAllowArgs(true),
            List.of("@a"));

    assertEquals(List.of("kick @a"), actions);
  }

  @Test
  void playerOnDenyActionIsUnaffected() {
    var actions = runOnDeny(TrustedPresetAction.of("msg {0} no", ExecuteAs.PLAYER), List.of("@a"));

    assertEquals(List.of("msg @a no"), actions);
  }
}

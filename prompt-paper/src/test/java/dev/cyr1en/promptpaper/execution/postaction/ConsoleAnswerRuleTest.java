package dev.cyr1en.promptpaper.execution.postaction;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.DispatchTarget;
import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.logic.AnswerRef;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import dev.cyr1en.promptpaper.execution.runtime.SessionAnswers;
import dev.cyr1en.promptpaper.preset.ApprovalGateDefinition;
import dev.cyr1en.promptpaper.preset.ConditionalPostCommandDefinition;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.ExecutionPolicy;
import dev.cyr1en.promptpaper.preset.PostCommand;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.SelfApprovalPolicy;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ConsoleAnswerRuleTest {

  private static PostCommandMeta preset(String id) {
    return new PostCommandMeta(id, new int[0], 0, false, DispatchTarget.PLAYER, true);
  }

  private static PostCommand post(String id, String command, ExecuteAs as, boolean allowArgs) {
    return new PostCommand(id, command, ExecutionPolicy.ON_COMPLETE, as, 0, allowArgs);
  }

  /** The guarded references to answers. */
  private static Set<Integer> guardedAnswerIndices(
      PresetSnapshot snapshot,
      List<PostCommandMeta> postCommands,
      List<PreDispatchGateSpec> gates,
      TemplateSyntax syntax) {
    return ConsoleAnswerRule.guardedReferences(snapshot, postCommands, gates, syntax).stream()
        .filter(ref -> ref.part() == AnswerRef.Part.ANSWER)
        .map(AnswerRef::index)
        .collect(Collectors.toSet());
  }

  private static SessionAnswers answers(String... answers) {
    return new SessionAnswers(List.of(answers), Map.of());
  }

  private static Set<Integer> guarded(PresetSnapshot snapshot, String... pcmIds) {
    return guardedAnswerIndices(
        snapshot,
        java.util.Arrays.stream(pcmIds).map(ConsoleAnswerRuleTest::preset).toList(),
        List.of(),
        TemplateSyntax.DEFAULT);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "@a",
        "@e[type=minecraft:player]",
        "Steve diamond_block 64",
        "Steve\tdiamond",
        "Steve diamond",
        "",
        "&a@a"
      })
  void unsafeAnswersBreakTheRule(String answer) {
    assertTrue(ConsoleAnswerRule.isUnsafe(answer, false), answer);
    assertTrue(ConsoleAnswerRule.isUnsafe(answer, true), answer);
  }

  @Test
  void anAnswerThatSanitisesToNothingBreaksTheRuleWhenSanitised() {
    assertTrue(ConsoleAnswerRule.isUnsafe("&a", true));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Steve", "minecraft:diamond", "42", "a@b"})
  void singleArgumentsPass(String answer) {
    assertFalse(ConsoleAnswerRule.isUnsafe(answer, false), answer);
    assertFalse(ConsoleAnswerRule.isUnsafe(answer, true), answer);
  }

  @Test
  void consolePostCommandGuardsEveryAnswerItReferences() {
    var snapshot =
        new PresetSnapshot(
            Map.of(),
            Map.of(
                "gift",
                post(
                    "gift", "give {0} {input:3:upper} {player} {input}", ExecuteAs.CONSOLE, false)),
            Map.of(),
            Map.of(),
            1L);

    assertEquals(Set.of(0, 2), guarded(snapshot, "gift"));
  }

  @Test
  void playerPostCommandAndAllowArgsGuardNothing() {
    var snapshot =
        new PresetSnapshot(
            Map.of(),
            Map.of(
                "as_player", post("as_player", "msg {0} hi", ExecuteAs.PLAYER, false),
                "opted_out", post("opted_out", "say {1}", ExecuteAs.CONSOLE, true)),
            Map.of(),
            Map.of(),
            1L);

    assertEquals(Set.of(), guarded(snapshot, "as_player", "opted_out"));
  }

  @Test
  void anUnreferencedConsolePresetGuardsNothing() {
    var snapshot =
        new PresetSnapshot(
            Map.of(),
            Map.of("gift", post("gift", "give {0} diamond 1", ExecuteAs.CONSOLE, false)),
            Map.of(),
            Map.of(),
            1L);

    assertEquals(Set.of(), guarded(snapshot));
  }

  @Test
  void consoleBranchesOfAConditionalPostCommandAreGuarded() {
    var conditional =
        ConditionalPostCommandDefinition.compile(
            "cond",
            "{0} equals \"x\"",
            ExecutionPolicy.ON_COMPLETE,
            TrustedPresetAction.of("give {1} diamond", ExecuteAs.CONSOLE),
            TrustedPresetAction.of("msg {player} {2}", ExecuteAs.PLAYER));
    var optedOut =
        ConditionalPostCommandDefinition.compile(
            "cond_free",
            "{0} equals \"x\"",
            ExecutionPolicy.ON_COMPLETE,
            TrustedPresetAction.of("say {3}", ExecuteAs.CONSOLE).withAllowArgs(true),
            null);
    var snapshot =
        new PresetSnapshot(
            Map.of(), Map.of(), Map.of(), Map.of("cond", conditional, "cond_free", optedOut), 1L);

    assertEquals(Set.of(1), guarded(snapshot, "cond", "cond_free"));
  }

  @Test
  void consoleOnDenyActionOfAGateIsGuarded() {
    var gate =
        ApprovalGateDefinition.of(
            "gate",
            "{0}",
            "approve?",
            30,
            SelfApprovalPolicy.AUTO_APPROVE,
            TrustedPresetAction.of("kick {1}", ExecuteAs.CONSOLE));
    var snapshot = new PresetSnapshot(Map.of(), Map.of(), Map.of("gate", gate), Map.of(), 1L);

    assertEquals(
        Set.of(1),
        guardedAnswerIndices(
            snapshot,
            List.of(),
            List.of(new PreDispatchGateSpec.Approval("gate")),
            TemplateSyntax.DEFAULT));
  }

  @Test
  void firstUnsafeAnswerChecksOnlyReferencedAnswers() {
    var template =
        ActionTemplateCompiler.compile(
            "give {1} diamond", TemplateSyntax.DEFAULT, ActionTrustLevel.TRUSTED_PRESET);

    assertTrue(
        ConsoleAnswerRule.firstUnsafeAnswer(template, answers("free text", "Steve")).isEmpty());
    assertEquals(
        1, ConsoleAnswerRule.firstUnsafeAnswer(template, answers("Steve", "@a")).getAsInt());
  }
}

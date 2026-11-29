package dev.cyr1en.promptpaper.execution.postaction;

import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptcore.session.PromptSession;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateSegment;
import dev.cyr1en.promptpaper.execution.postaction.template.CompiledActionTemplate;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import java.util.Collections;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;

/**
 * The single-argument rule for answers that a command run as console receives.
 *
 * <p>An answer dispatched with console privileges must stay one literal argument: not empty (no
 * argument, which shifts the later ones), no whitespace (extra arguments) and no leading {@code @}
 * (entity selectors). It applies to every answer a preset action that runs as console references,
 * unless that action sets {@code allow_args}, and to every answer of a session started by a
 * delegate command, unless the prompt tag carries {@code -allowargs}.
 */
public final class ConsoleAnswerRule {

  private ConsoleAnswerRule() {}

  /**
   * Whether the answer breaks the rule.
   *
   * @param answer the answer as given, before sanitising
   * @param sanitize whether the prompt sanitises its answers before submitting them
   */
  public static boolean isUnsafe(String answer, boolean sanitize) {
    if (answer == null) return false;
    var submitted = sanitize ? PromptSession.sanitize(answer) : answer;
    // Check both forms so stripping decorations cannot expose a selector.
    return submitted.isEmpty()
        || isMultiArgumentOrSelector(answer)
        || isMultiArgumentOrSelector(PromptSession.sanitize(answer));
  }

  private static boolean isMultiArgumentOrSelector(String answer) {
    return answer.startsWith("@")
        || answer.chars().anyMatch(ConsoleAnswerRule::isArgumentSeparator);
  }

  private static boolean isArgumentSeparator(int ch) {
    return Character.isWhitespace(ch) || Character.isSpaceChar(ch);
  }

  /**
   * The answer indices ({@code {N}}, {@code {input:N}}) that the rule protects in a session: those
   * referenced by a preset post-command, a conditional post-command branch or an approval gate's
   * on-deny action that runs as console without {@code allow_args}. Unknown presets and templates
   * that do not compile are skipped; they fail on their own before anything is dispatched.
   */
  public static Set<Integer> guardedAnswerIndices(
      PresetSnapshot snapshot,
      List<PostCommandMeta> postCommands,
      List<PreDispatchGateSpec> gates,
      TemplateSyntax syntax) {
    if (snapshot == null) return Set.of();
    var effectiveSyntax = syntax != null ? syntax : TemplateSyntax.DEFAULT;
    var indices = new TreeSet<Integer>();
    if (postCommands != null) {
      for (var pcm : postCommands) {
        if (pcm == null || !pcm.isPreset()) continue;
        snapshot
            .getPostCommand(pcm.command())
            .filter(def -> def.executeAs() == ExecuteAs.CONSOLE && !def.allowArgs())
            .ifPresent(def -> addReferencedIndices(def.command(), effectiveSyntax, indices));
        snapshot
            .getConditionalPostCommand(pcm.command())
            .ifPresent(
                def -> {
                  addGuarded(def.ifTrueAction(), effectiveSyntax, indices);
                  addGuarded(def.ifFalseAction(), effectiveSyntax, indices);
                });
      }
    }
    if (gates != null) {
      for (var gate : gates) {
        if (gate instanceof PreDispatchGateSpec.Approval approval) {
          snapshot
              .getApprovalGate(approval.presetId())
              .ifPresent(def -> addGuarded(def.onDenyAction(), effectiveSyntax, indices));
        }
      }
    }
    return Collections.unmodifiableSet(indices);
  }

  private static void addGuarded(
      TrustedPresetAction action, TemplateSyntax syntax, Set<Integer> indices) {
    if (action == null || action.executeAs() != ExecuteAs.CONSOLE || action.allowArgs()) return;
    addReferencedIndices(action.command().source(), syntax, indices);
  }

  private static void addReferencedIndices(
      String source, TemplateSyntax syntax, Set<Integer> indices) {
    try {
      indices.addAll(
          referencedAnswerIndices(
              ActionTemplateCompiler.compile(source, syntax, ActionTrustLevel.TRUSTED_PRESET)));
    } catch (RuntimeException e) {
      // A template that does not compile is refused when the action is resolved.
    }
  }

  /** The answer indices a compiled template references; {@code {input}} is index 0. */
  public static Set<Integer> referencedAnswerIndices(CompiledActionTemplate template) {
    var indices = new TreeSet<Integer>();
    for (var segment : template.segments()) {
      if (segment instanceof ActionTemplateSegment.Reference reference) {
        reference.reference().numericIndex().ifPresent(indices::add);
      }
    }
    return indices;
  }

  /**
   * The first answer index the template references whose bound answer breaks the rule, checked
   * right before a console action is dispatched.
   */
  public static OptionalInt firstUnsafeAnswer(
      CompiledActionTemplate template, List<String> answers) {
    if (template == null || answers == null) return OptionalInt.empty();
    for (int index : referencedAnswerIndices(template)) {
      if (index < answers.size() && isUnsafe(answers.get(index), false)) {
        return OptionalInt.of(index);
      }
    }
    return OptionalInt.empty();
  }
}

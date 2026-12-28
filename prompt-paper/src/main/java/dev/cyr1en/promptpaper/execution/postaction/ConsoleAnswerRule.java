package dev.cyr1en.promptpaper.execution.postaction;

import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.logic.AnswerRef;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptcore.session.PromptSession;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateSegment;
import dev.cyr1en.promptpaper.execution.postaction.template.CompiledActionTemplate;
import dev.cyr1en.promptpaper.execution.runtime.SessionAnswers;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Collectors;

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
    return guardedReferences(snapshot, postCommands, gates, syntax).stream()
        .filter(ref -> ref.part() == AnswerRef.Part.ANSWER)
        .map(AnswerRef::index)
        .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * Everything the rule protects in a session: the answers of {@link #guardedAnswerIndices}, and
   * what the same actions reference about picked players, such as {@code {N.server}}.
   */
  public static Set<AnswerRef> guardedReferences(
      PresetSnapshot snapshot,
      List<PostCommandMeta> postCommands,
      List<PreDispatchGateSpec> gates,
      TemplateSyntax syntax) {
    if (snapshot == null) return Set.of();
    var effectiveSyntax = syntax != null ? syntax : TemplateSyntax.DEFAULT;
    var references = new HashSet<AnswerRef>();
    if (postCommands != null) {
      for (var pcm : postCommands) {
        if (pcm == null || !pcm.isPreset()) continue;
        snapshot
            .getPostCommand(pcm.command())
            .filter(def -> def.executeAs() == ExecuteAs.CONSOLE && !def.allowArgs())
            .ifPresent(def -> addReferences(def.command(), effectiveSyntax, references));
        snapshot
            .getConditionalPostCommand(pcm.command())
            .ifPresent(
                def -> {
                  addGuarded(def.ifTrueAction(), effectiveSyntax, references);
                  addGuarded(def.ifFalseAction(), effectiveSyntax, references);
                });
      }
    }
    if (gates != null) {
      for (var gate : gates) {
        if (gate instanceof PreDispatchGateSpec.Approval approval) {
          snapshot
              .getApprovalGate(approval.presetId())
              .ifPresent(def -> addGuarded(def.onDenyAction(), effectiveSyntax, references));
        }
      }
    }
    return references;
  }

  /**
   * What the post-commands written in the command line itself reference. A delegate command runs
   * them as console.
   */
  public static Set<AnswerRef> inlineReferences(
      List<PostCommandMeta> postCommands, TemplateSyntax syntax) {
    var references = new HashSet<AnswerRef>();
    for (var pcm : postCommands) {
      if (!pcm.isPreset()) addReferences(pcm.command(), syntax, references);
    }
    return references;
  }

  private static void addGuarded(
      TrustedPresetAction action, TemplateSyntax syntax, Set<AnswerRef> references) {
    if (action == null || action.executeAs() != ExecuteAs.CONSOLE || action.allowArgs()) return;
    addReferences(action.command().source(), syntax, references);
  }

  private static void addReferences(
      String source, TemplateSyntax syntax, Set<AnswerRef> references) {
    try {
      references.addAll(
          references(
              ActionTemplateCompiler.compile(source, syntax, ActionTrustLevel.TRUSTED_PRESET)));
    } catch (RuntimeException e) {
      // A template that does not compile is refused when the action is resolved.
    }
  }

  /** What a compiled template references of the answers; {@code {input}} is answer 0. */
  private static Set<AnswerRef> references(CompiledActionTemplate template) {
    var references = new LinkedHashSet<AnswerRef>();
    for (var segment : template.segments()) {
      if (segment instanceof ActionTemplateSegment.Reference reference) {
        reference.reference().answerRef().ifPresent(references::add);
      }
    }
    return references;
  }

  /** As {@link #firstUnsafeAnswer(CompiledActionTemplate, SessionAnswers)}, without any picks. */
  public static OptionalInt firstUnsafeAnswer(
      CompiledActionTemplate template, List<String> answers) {
    return firstUnsafeAnswer(template, new SessionAnswers(answers, Map.of()));
  }

  /**
   * The first answer index for which the template would insert a value that breaks the rule, be it
   * the answer or something about the player picked for it. Checked right before a console action
   * is dispatched.
   */
  public static OptionalInt firstUnsafeAnswer(
      CompiledActionTemplate template, SessionAnswers answers) {
    if (template == null) return OptionalInt.empty();
    return references(template).stream()
        .filter(ref -> isUnsafe(answers.get(ref), false))
        .mapToInt(AnswerRef::index)
        .findFirst();
  }
}

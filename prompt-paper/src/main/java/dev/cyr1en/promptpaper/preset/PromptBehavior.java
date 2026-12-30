package dev.cyr1en.promptpaper.preset;

import com.google.gson.annotations.SerializedName;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.logic.condition.ConditionCompileOptions;
import dev.cyr1en.promptcore.logic.condition.ConditionCompiler;
import java.util.HashMap;
import java.util.Map;

/** Execution options persisted with a prompt, independent of its presentation type. */
public record PromptBehavior(
    @SerializedName("validator") String validatorAlias,
    @SerializedName("answer_type") PromptTag.AnswerType answerType,
    Integer timeout,
    Map<String, String> flags,
    @SerializedName("break_if") String breakIf,
    boolean sensitive) {

  public PromptBehavior(
      String validatorAlias,
      PromptTag.AnswerType answerType,
      Integer timeout,
      Map<String, String> flags,
      String breakIf) {
    this(validatorAlias, answerType, timeout, flags, breakIf, false);
  }

  public PromptBehavior {
    answerType = answerType == null ? PromptTag.AnswerType.NONE : answerType;
    flags = flags == null ? Map.of() : Map.copyOf(flags);
    if (validatorAlias != null && validatorAlias.isBlank()) {
      throw new IllegalArgumentException("validator must not be blank");
    }
    if (timeout != null && (timeout < 1 || timeout > 3600)) {
      throw new IllegalArgumentException("timeout must be between 1 and 3600 seconds");
    }
    if (breakIf != null) ConditionCompiler.compile(breakIf, ConditionCompileOptions.forPreset());
  }

  public static PromptBehavior fromTag(PromptTag tag) {
    var flags = new HashMap<>(tag.flags());
    // Has a field of its own in the definition of a player prompt.
    flags.remove(PromptTag.FOLLOW_FLAG);
    if (tag.validatorAlias() == null
        && tag.type() == PromptTag.AnswerType.NONE
        && tag.timeout() == null
        && flags.isEmpty()
        && tag.breakIf() == null) return null;
    if (tag.sensitive()) flags.remove(PromptTag.SENSITIVE_FLAG);
    return new PromptBehavior(
        tag.validatorAlias(),
        tag.type(),
        tag.timeout(),
        flags,
        tag.breakIf() == null ? null : tag.breakIf().source(),
        tag.sensitive());
  }

  public PromptTag apply(PromptTag tag, boolean sanitize, Integer fallbackTimeout) {
    var effectiveFlags = flags;
    if (sensitive) {
      effectiveFlags = new HashMap<>(flags);
      effectiveFlags.put(PromptTag.SENSITIVE_FLAG, "true");
    }
    return new PromptTag(
        tag.rawTag(),
        tag.key(),
        tag.filter(),
        tag.displayText(),
        sanitize,
        validatorAlias,
        answerType,
        tag.subTags(),
        tag.preset(),
        tag.title(),
        timeout != null ? timeout : fallbackTimeout,
        effectiveFlags,
        breakIf == null
            ? null
            : ConditionCompiler.compile(breakIf, ConditionCompileOptions.forPreset()));
  }
}

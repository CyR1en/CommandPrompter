package dev.cyr1en.promptcore.logic.condition;

import java.util.Objects;

/**
 * Immutable options governing the compilation of condition expressions.
 *
 * @param allowPapiRefs whether PlaceholderAPI references (e.g. {@code %vault_eco_balance%}) are
 *     permitted
 * @param answerRefOpen opening delimiter of an answer reference; brace references are always
 *     recognized as well
 * @param answerRefClose closing delimiter of an answer reference
 */
public record ConditionCompileOptions(
    boolean allowPapiRefs, String answerRefOpen, String answerRefClose) {

  public static final String DEFAULT_ANSWER_REF_OPEN = "{";
  public static final String DEFAULT_ANSWER_REF_CLOSE = "}";

  private static final ConditionCompileOptions INLINE_DEFAULT = new ConditionCompileOptions(false);
  private static final ConditionCompileOptions PRESET_DEFAULT = new ConditionCompileOptions(true);

  public ConditionCompileOptions {
    Objects.requireNonNull(answerRefOpen, "answerRefOpen must not be null");
    Objects.requireNonNull(answerRefClose, "answerRefClose must not be null");
    if (answerRefOpen.isEmpty() || answerRefClose.isEmpty()) {
      throw new IllegalArgumentException("answer reference delimiters must not be empty");
    }
  }

  public ConditionCompileOptions(boolean allowPapiRefs) {
    this(allowPapiRefs, DEFAULT_ANSWER_REF_OPEN, DEFAULT_ANSWER_REF_CLOSE);
  }

  /**
   * Returns a copy that also recognizes answer references written with the configured template
   * delimiters (for example {@code [[0]]}). Brace references such as {@code {0}} stay valid.
   */
  public ConditionCompileOptions withAnswerRefDelimiters(String open, String close) {
    return new ConditionCompileOptions(allowPapiRefs, open, close);
  }

  boolean hasCustomAnswerRefDelimiters() {
    return !answerRefOpen.equals(DEFAULT_ANSWER_REF_OPEN)
        || !answerRefClose.equals(DEFAULT_ANSWER_REF_CLOSE);
  }

  /** Default options for untrusted/inline condition expressions (PAPI references disallowed). */
  public static ConditionCompileOptions defaultOptions() {
    return INLINE_DEFAULT;
  }

  /** Options for inline condition expressions (PAPI references disallowed). */
  public static ConditionCompileOptions forInline() {
    return INLINE_DEFAULT;
  }

  /** Options for trusted preset condition expressions (PAPI references permitted). */
  public static ConditionCompileOptions forPreset() {
    return PRESET_DEFAULT;
  }
}

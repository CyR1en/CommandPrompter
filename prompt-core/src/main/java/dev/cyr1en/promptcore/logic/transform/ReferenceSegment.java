package dev.cyr1en.promptcore.logic.transform;

import dev.cyr1en.promptcore.logic.AnswerRef;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * A compiled reference segment pointing to a bound variable with an optional transformer.
 *
 * @param key the reference key (e.g. "0", "0.uuid", "player")
 * @param transformer the transformer to execute on the bound value
 */
public record ReferenceSegment(String key, Transformer transformer) implements TemplateSegment {

  public ReferenceSegment {
    Objects.requireNonNull(key, "key must not be null");
    Objects.requireNonNull(transformer, "transformer must not be null");
    if (key.isBlank()) {
      throw new IllegalArgumentException("Reference key must not be blank");
    }
  }

  /** The answer, or the player picked for it, that this segment refers to. */
  public Optional<AnswerRef> answerRef() {
    return AnswerRef.parse(key);
  }

  /**
   * The key as a number, if it is one.
   *
   * @deprecated Use {@link #answerRef()}, which also reads {@code {N.uuid}} and {@code {N.server}}.
   */
  @Deprecated
  public OptionalInt numericIndex() {
    try {
      return OptionalInt.of(Integer.parseInt(key));
    } catch (NumberFormatException e) {
      return OptionalInt.empty();
    }
  }
}

package dev.cyr1en.promptcore.logic.transform;

import dev.cyr1en.promptcore.logic.AnswerRef;
import java.util.Objects;
import java.util.Optional;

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
}

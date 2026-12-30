package dev.cyr1en.promptcore.logic.condition;

import dev.cyr1en.promptcore.logic.AnswerRef;
import java.util.Objects;
import java.util.Set;

/**
 * An operand referencing a collected answer by zero-based index, {@code {N}}, or the player picked
 * for it, {@code {N.uuid}} and {@code {N.server}}.
 */
public record AnswerRefOperand(AnswerRef ref) implements ValueOperand {

  public AnswerRefOperand {
    Objects.requireNonNull(ref, "ref cannot be null");
  }

  /** Preserves backward compatibility for callers prior to {@code {N.uuid}} support. */
  public AnswerRefOperand(int index) {
    this(new AnswerRef(index, AnswerRef.Part.ANSWER));
  }

  public int index() {
    return ref.index();
  }

  @Override
  public String resolve(ConditionBindings bindings) throws ConditionEvaluationException {
    Objects.requireNonNull(bindings, "bindings cannot be null");
    var answer =
        bindings
            .getAnswer(ref)
            .orElseThrow(
                () ->
                    new ConditionEvaluationException(
                        "Missing or unresolvable answer reference: {" + ref + "}"));
    if (answer.length() > MAX_OPERAND_LENGTH) {
      throw new ConditionEvaluationException(
          "Resolved answer {"
              + ref
              + "} length ("
              + answer.length()
              + ") exceeds maximum limit of "
              + MAX_OPERAND_LENGTH);
    }
    return answer;
  }

  @Override
  public void collectAnswerIndices(Set<Integer> indices) {
    indices.add(ref.index());
  }

  @Override
  public String toString() {
    return "{" + ref + "}";
  }
}

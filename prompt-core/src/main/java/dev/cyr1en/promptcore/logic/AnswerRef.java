package dev.cyr1en.promptcore.logic;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * What a template or a condition names: {@code {N}} is an answer, and {@code {N.uuid}} and {@code
 * {N.server}} are about the player who was picked for that answer.
 *
 * @param index the zero-based answer index
 */
public record AnswerRef(int index, Part part) {

  public enum Part {
    ANSWER(""),
    UUID(".uuid"),
    SERVER(".server");

    private final String suffix;

    Part(String suffix) {
      this.suffix = suffix;
    }
  }

  private static final Pattern PICKED = Pattern.compile("\\d+\\.(?:uuid|server)");

  public AnswerRef {
    Objects.requireNonNull(part, "part must not be null");
    if (index < 0) {
      throw new IllegalArgumentException("Answer index must be non-negative: " + index);
    }
  }

  /** Reads a reference without its delimiters, such as {@code 0} or {@code 0.uuid}. */
  public static Optional<AnswerRef> parse(String key) {
    var part = Part.ANSWER;
    var digits = key;
    if (PICKED.matcher(key).matches()) {
      part = key.endsWith(Part.UUID.suffix) ? Part.UUID : Part.SERVER;
      digits = key.substring(0, key.length() - part.suffix.length());
    }
    try {
      int index = Integer.parseInt(digits);
      return index < 0 ? Optional.empty() : Optional.of(new AnswerRef(index, part));
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
  }

  @Override
  public String toString() {
    return index + part.suffix;
  }
}

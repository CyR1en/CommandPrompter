package dev.cyr1en.promptui.pane;

import org.jetbrains.annotations.NotNull;

/**
 * Generates a {@link Mask} from a glyph pattern.
 *
 * <p>A pattern is a series of lines where '1' means enabled and '0' means disabled. The pattern can
 * repeat naturally or be wrapped to fit a target container size.
 *
 * <h3>Example</h3>
 *
 * <pre>{@code
 * Pattern pattern = new Pattern(
 *     "111111111",
 *     "100000001",
 *     "100000001",
 *     "111111111"
 * );
 * Mask mask = pattern.generateMask(9, 6);
 * }</pre>
 */
public final class Pattern {

  private final String[] lines;

  /**
   * Creates a pattern from one or more glyph lines. Each line should contain {@code '1'} (enabled)
   * and {@code '0'} (disabled) characters.
   *
   * @throws IllegalArgumentException if there are no lines, or the lines are empty or of different
   *     lengths
   */
  public Pattern(@NotNull String... lines) {
    if (lines.length == 0) {
      throw new IllegalArgumentException("A pattern needs at least one line");
    }
    int width = lines[0].length();
    if (width == 0) {
      throw new IllegalArgumentException("Pattern lines must not be empty");
    }
    for (String line : lines) {
      if (line.length() != width) {
        throw new IllegalArgumentException("All pattern lines must have the same length");
      }
    }
    this.lines = lines.clone();
  }

  /** Generates a mask of the given dimensions by repeating this pattern. */
  @NotNull
  public Mask generateMask(int targetLength, int targetHeight) {
    Mask mask = new Mask(targetLength, targetHeight);
    int patternWidth = lines[0].length();
    int patternHeight = lines.length;

    for (int y = 0; y < targetHeight; y++) {
      String line = lines[y % patternHeight];
      for (int x = 0; x < targetLength; x++) {
        char c = line.charAt(x % patternWidth);
        mask.setEnabled(x, y, c == '1');
      }
    }
    return mask;
  }

  /** Alias for {@link #generateMask(int, int)}. */
  @NotNull
  public Mask generateMaskWrapping(int targetLength, int targetHeight) {
    return generateMask(targetLength, targetHeight);
  }

  /** Generates a mask by repeating the pattern naturally. */
  @NotNull
  public Mask generateMaskRepeating(int targetLength, int targetHeight) {
    return generateMask(targetLength, targetHeight);
  }
}

package dev.cyr1en.promptcore.logic.transform;

import java.util.Locale;

/**
 * Transformer that title-cases the first character/code point (using root locale) and lowercases
 * the remainder.
 */
public record CapitalizeTransformer() implements Transformer {

  public static final CapitalizeTransformer INSTANCE = new CapitalizeTransformer();

  @Override
  public SingleTransformResult transform(String input, MathMode mathMode) {
    if (input == null || input.isEmpty()) {
      return SingleTransformResult.success("");
    }
    int firstCp = input.codePointAt(0);
    int charCount = Character.charCount(firstCp);
    String firstUpper = titleCase(firstCp);
    if (input.length() == charCount) {
      return SingleTransformResult.success(firstUpper);
    }
    String rest = input.substring(charCount).toLowerCase(Locale.ROOT);
    return SingleTransformResult.success(firstUpper + rest);
  }

  /**
   * Title-cases one code point: digraphs use their title-case form (dž to Dž), and characters whose
   * upper case expands keep only the first upper-case letter (ß to Ss, ﬁ to Fi).
   */
  private static String titleCase(int cp) {
    int title = Character.toTitleCase(cp);
    if (title != cp) {
      return new String(Character.toChars(title));
    }
    String upper = new String(Character.toChars(cp)).toUpperCase(Locale.ROOT);
    int head = Character.charCount(upper.codePointAt(0));
    return upper.substring(0, head) + upper.substring(head).toLowerCase(Locale.ROOT);
  }

  @Override
  public String name() {
    return "capitalize";
  }
}

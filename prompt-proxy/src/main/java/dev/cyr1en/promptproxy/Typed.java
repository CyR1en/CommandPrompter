package dev.cyr1en.promptproxy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What a typed line fixes: the words before its first tag and after its last one. A server may only
 * fill in what is between them.
 */
record Typed(List<String> before, List<String> after) {

  /** Reads a typed line, or returns null if it has no tag, or only one that is its label. */
  static Typed read(String line, String open, String close) {
    int first = line.indexOf(open);
    while (first >= 0 && escaped(line, first)) first = line.indexOf(open, first + open.length());
    int last = line.lastIndexOf(close);
    if (first < 0 || last < first + open.length()) return null;
    // A word that touches a tag changes with the answer, as in minecraft:<Which?>.
    var before = line.substring(0, line.lastIndexOf(' ', first) + 1);
    int rest = line.indexOf(' ', last + close.length());
    var typed = new Typed(words(before), rest < 0 ? List.of() : words(line.substring(rest)));
    return typed.before.isEmpty() ? null : typed;
  }

  /** Letters and digits aside, what commands contain anyway: names, nodes, times, places, text. */
  private static final String ORDINARY = "_-.:/*=,+@#~^!?&;\u00a7";

  private static final int LONGEST_TAG = 16;

  /**
   * Whether a server may use these around its prompts. Beyond what a server checks itself, each
   * needs a character that commands without a prompt hardly ever contain. With {@code _}, a hacked
   * server could rewrite the middle of {@code lp user some_name parent add some_group}.
   */
  static boolean tags(String open, String close) {
    return tag(open) && tag(close) && !open.startsWith(close) && !close.startsWith(open);
  }

  private static boolean tag(String text) {
    return text.length() <= LONGEST_TAG
        && text.chars().noneMatch(c -> blank(c) || Character.isISOControl(c) || quote(c))
        && text.codePoints()
            .anyMatch(c -> !Character.isLetterOrDigit(c) && ORDINARY.indexOf(c) < 0);
  }

  private static boolean blank(int c) {
    return Character.isWhitespace(c) || Character.isSpaceChar(c);
  }

  private static boolean quote(int c) {
    return c == '"' || c == '\'';
  }

  /** The command a line starts with, as both proxies look it up. */
  static String label(String line) {
    return line.split(" ", 2)[0].toLowerCase(Locale.ROOT);
  }

  /** Whether this is the typed command with only its tags filled in. */
  boolean fits(String line) {
    var words = words(line);
    int last = words.size() - after.size();
    return last >= before.size()
        && words.subList(0, before.size()).equals(before)
        && words.subList(last, words.size()).equals(after);
  }

  private static boolean escaped(String line, int at) {
    int backslashes = 0;
    while (at > backslashes && line.charAt(at - backslashes - 1) == '\\') backslashes++;
    return backslashes % 2 == 1;
  }

  /** Without backslashes, because the server removes the ones that escape a character. */
  private static List<String> words(String text) {
    var words = new ArrayList<>(List.of(text.replace("\\", "").split(" +")));
    words.removeIf(String::isEmpty);
    return words;
  }
}

package dev.cyr1en.promptnetwork;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Splits a preset command into fixed text and gaps, without knowing what fills a gap.
 *
 * <p>The server that ran the prompts fills in {@code {0}}, {@code {1:upper}} or {@code
 * %player_name%} and sends only the results. The side that runs the command puts them into its own
 * copy of the text. This must find the same gaps as {@code ActionTemplateCompiler}.
 */
public final class Holes {
  public record Part(String text, boolean hole) {}

  private static final Pattern TOKEN =
      Pattern.compile("[a-zA-Z0-9_](?:[a-zA-Z0-9_.:-]{0,62}[a-zA-Z0-9_])?");

  private Holes() {}

  /**
   * @throws IllegalArgumentException if a server would not accept the text either
   */
  public static List<Part> split(String s) {
    if (s.chars().anyMatch(c -> c < ' ' || c == 0x7F)) {
      throw new IllegalArgumentException("control character");
    }
    var parts = new ArrayList<Part>();
    var run = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\\') {
        if (++i == s.length()) throw new IllegalArgumentException("dangling escape");
        char next = s.charAt(i);
        if (next == '%' || next == '"') {
          flush(run, parts);
          parts.add(new Part(String.valueOf(next), false));
        } else if (next == '{' || next == '}' || next == '\\') run.append(next);
        else throw unknownEscape(next);
      } else if (c == '}') {
        throw new IllegalArgumentException("stray }");
      } else if (c == '{') {
        flush(run, parts);
        int end = close(s, i + 1);
        parts.add(new Part(s.substring(i, end + 1), true));
        i = end;
      } else run.append(c);
    }
    flush(run, parts);
    return parts;
  }

  /** Puts the values into the gaps, in order. */
  public static String fill(List<Part> parts, List<String> values) {
    var out = new StringBuilder();
    var next = values.iterator();
    for (var part : parts) out.append(part.hole() ? next.next() : part.text());
    return out.toString();
  }

  private static int close(String s, int from) {
    boolean quoted = false;
    for (int i = from; i < s.length(); i++) {
      char c = s.charAt(i);
      if (quoted && c == '\\') {
        if (++i == s.length()) break;
        char next = s.charAt(i);
        if (next != '"' && next != '\\') throw unknownEscape(next);
      } else if (c == '"') quoted = !quoted;
      else if (!quoted && c == '}') return i;
      else if (!quoted && (c == '{' || c == '\\')) break;
    }
    throw new IllegalArgumentException("unclosed placeholder");
  }

  private static IllegalArgumentException unknownEscape(char next) {
    return new IllegalArgumentException("unknown escape \\" + next);
  }

  private static void flush(StringBuilder run, List<Part> parts) {
    var text = run.toString();
    run.setLength(0);
    int from = 0;
    for (int open = text.indexOf('%'); open >= 0; ) {
      int end = text.indexOf('%', open + 1);
      if (end < 0) break;
      if (TOKEN.matcher(text.substring(open + 1, end)).matches()) {
        if (open > from) parts.add(new Part(text.substring(from, open), false));
        parts.add(new Part(text.substring(open, end + 1), true));
        from = end + 1;
        open = text.indexOf('%', from);
      } else open = text.indexOf('%', open + 1);
    }
    if (from < text.length()) parts.add(new Part(text.substring(from), false));
  }
}

package dev.cyr1en.promptpaper.util;

import dev.cyr1en.promptcore.TagFilter;
import java.util.Locale;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;

/**
 * A {@link TagFilter} that skips MiniMessage formatting tags.
 *
 * <p>When the prompt delimiters are angle brackets ({@code < >}), MiniMessage tags like {@code
 * <red>}, {@code </red>}, {@code <gradient:gold:yellow>}, and {@code <bold>} use the same syntax
 * and would be incorrectly parsed as prompt tags. This filter detects them by deserializing the tag
 * content with a standard MiniMessage instance and comparing the result to plain text.
 *
 * <p>Both opening tags ({@code red}) and closing tags ({@code /red}) are detected. A closing tag is
 * recognized when the content starts with {@code /} and the remainder (without the slash) is a
 * valid MiniMessage tag.
 *
 * <p>MiniMessage accepts any argument on a decoration tag ({@code <i:anything>} is italic) and on
 * {@code <newline>}, so a prompt whose key is also such a tag name, above all the built-in item key
 * {@code i}, would be swallowed. Those tags only count as markup bare or with a boolean argument
 * ({@code true}, {@code false}, {@code on}, {@code off}); {@code <i:Pick an item>} is a prompt.
 *
 * <p>The filter is stateless and thread-safe.
 */
public final class MiniMessageTagFilter implements TagFilter {

  private static final MiniMessage MINI =
      MiniMessage.builder().tags(StandardTags.defaults()).build();

  /** Decoration tag names and aliases; their only meaningful argument is a boolean. */
  private static final Set<String> DECORATION_TAGS =
      Set.of(
          "bold",
          "b",
          "italic",
          "i",
          "em",
          "underlined",
          "u",
          "strikethrough",
          "st",
          "obfuscated",
          "obf");

  /** Tags that take no argument at all. */
  private static final Set<String> NO_ARGUMENT_TAGS = Set.of("newline", "br");

  private static final Set<String> BOOLEAN_ARGUMENTS = Set.of("true", "false", "on", "off");

  /**
   * Returns {@code true} if the tag content (text between the delimiters) is a MiniMessage
   * formatting tag that should be skipped.
   *
   * <p>For closing tags (content starting with {@code /}), the slash is stripped before checking.
   *
   * @param content the raw text between the delimiters (e.g. {@code "red"}, {@code "/red"}, {@code
   *     "gradient:gold:yellow"})
   * @return {@code true} if this is a MiniMessage tag, {@code false} otherwise
   */
  @Override
  public boolean test(String content) {
    if (content == null || content.isBlank()) return false;

    // Handle closing tags: </red> → content is "/red"
    var toCheck = content.startsWith("/") ? content.substring(1) : content;
    if (toCheck.isBlank()) return false;
    if (isPromptWithTagName(toCheck)) return false;

    // Reconstruct the tag with angle brackets so MiniMessage can parse it.
    var reconstructed = "<" + toCheck + ">";
    try {
      var parsed = MINI.deserialize(reconstructed);
      // If deserialization produced something different from plain text, it's a MiniMessage tag.
      return !Component.text(reconstructed).equals(parsed);
    } catch (Exception e) {
      // If MiniMessage throws, it's not a valid tag — don't skip it.
      return false;
    }
  }

  /**
   * Whether {@code content} is a tag name that MiniMessage would accept with any argument, followed
   * by an argument that tag does not actually use, which makes it prompt text rather than markup.
   */
  private static boolean isPromptWithTagName(String content) {
    int colon = content.indexOf(':');
    if (colon < 0) return false;
    var name = content.substring(0, colon).toLowerCase(Locale.ROOT);
    var argument = content.substring(colon + 1).toLowerCase(Locale.ROOT);
    if (NO_ARGUMENT_TAGS.contains(name)) return true;
    return DECORATION_TAGS.contains(name) && !BOOLEAN_ARGUMENTS.contains(argument);
  }
}

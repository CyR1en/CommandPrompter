package dev.cyr1en.promptpaper.screen.dialog;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandException;
import org.bukkit.entity.Player;

/**
 * Looks up tab-completion suggestions for a {@code d:tab} prompt by delegating to the server's
 * Bukkit {@link org.bukkit.command.CommandMap}. Returns an empty list on any failure (null input,
 * no match, no permission).
 */
public final class TabCompletionService {

  /**
   * Returns completions for the last token of the given command line, or an empty list if the input
   * is invalid or the command is unknown.
   *
   * <p>When the line ends in an unfinished token (the prompt is glued to text, as in {@code give @p
   * minecraft:<d:tab>}), the server suggests whole tokens ({@code minecraft:diamond}) but the
   * answer is inserted after that text. Each suggestion is therefore returned without the
   * unfinished part, and a suggestion that does not continue it is dropped.
   */
  public List<String> complete(Player player, String cmdLine) {
    if (player == null || cmdLine == null || cmdLine.isEmpty()) {
      return new ArrayList<>();
    }
    try {
      var map = Bukkit.getServer().getCommandMap();
      var raw = map.tabComplete(player, cmdLine);
      return raw == null ? new ArrayList<>() : continuations(raw, unfinishedToken(cmdLine));
    } catch (CommandException | IllegalArgumentException e) {
      return new ArrayList<>();
    }
  }

  /** The text after the line's last whitespace; empty when the line ends in whitespace. */
  static String unfinishedToken(String cmdLine) {
    int end = cmdLine.length();
    int start = end;
    while (start > 0 && !Character.isWhitespace(cmdLine.charAt(start - 1))) start--;
    return cmdLine.substring(start, end);
  }

  static List<String> continuations(List<String> suggestions, String unfinished) {
    var result = new ArrayList<String>(suggestions.size());
    for (var suggestion : suggestions) {
      if (suggestion == null) continue;
      if (unfinished.isEmpty()) {
        result.add(suggestion);
      } else if (suggestion.length() > unfinished.length()
          && suggestion.regionMatches(true, 0, unfinished, 0, unfinished.length())) {
        result.add(suggestion.substring(unfinished.length()));
      }
    }
    return result;
  }
}

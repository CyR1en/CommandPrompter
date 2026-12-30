package dev.cyr1en.promptpaper.execution.postaction;

import dev.cyr1en.promptnetwork.Holes;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchSanitizer;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateLimits;
import java.util.List;

/**
 * What a command with a {@code run_on} accepts as values for its gaps.
 *
 * <p>These are the proxy's rules too. It refuses a player's whole command when one of the orders
 * with it breaks them, so they are checked before an order is sent and again where it runs.
 */
final class SharedCommand {
  private SharedCommand() {}

  /** The finished command. */
  static String line(String command, List<String> values) {
    return DispatchSanitizer.stripLeadingSlash(Holes.fill(Holes.split(command), values));
  }

  /**
   * Why these values cannot go into this command, or null when they can.
   *
   * @param guarded whether it runs as console without {@code allow_args}
   */
  static String problem(String command, boolean guarded, List<String> values) {
    var gaps =
        Holes.split(command).stream().filter(Holes.Part::hole).map(Holes.Part::text).toList();
    if (values.size() != gaps.size()) {
      return "it has " + gaps.size() + " placeholders, not " + values.size();
    }
    var line = line(command, values);
    if (line.length() > ActionTemplateLimits.MAX_OUTPUT_LENGTH) return "the command is too long";
    if (line.chars().anyMatch(Character::isISOControl)) return "a value has control characters";
    if (!guarded) return null;
    for (int i = 0; i < gaps.size(); i++) {
      // All of them, not only answers: any text could come as the player's name. PlaceholderAPI
      // values may need spaces.
      if (gaps.get(i).startsWith("{") && ConsoleAnswerRule.isUnsafe(values.get(i), false)) {
        return "the value of " + gaps.get(i) + " is not a single argument";
      }
    }
    return null;
  }
}

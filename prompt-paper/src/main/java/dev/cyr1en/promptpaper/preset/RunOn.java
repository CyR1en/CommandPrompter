package dev.cyr1en.promptpaper.preset;

import dev.cyr1en.promptnetwork.Message;
import java.util.regex.Pattern;

/**
 * Where a command of the network's {@code presets.json} runs instead of on the server that
 * prompted.
 *
 * @param answer the answer whose picked player says which server it is, or null for the proxy
 */
public record RunOn(Integer answer) {
  public static final RunOn PROXY = new RunOn(null);

  private static final Pattern PICKED = Pattern.compile("\\{(\\d{1,9})\\.server}");

  /** Reads {@code "proxy"} or {@code "{0.server}"}. */
  static RunOn parse(String text) {
    if (text.equals("proxy")) return PROXY;
    var picked = PICKED.matcher(text);
    if (picked.matches()) return new RunOn(Integer.valueOf(picked.group(1)));
    throw new IllegalArgumentException(
        "run_on must be \"proxy\" or \"{0.server}\", got: \"" + text + "\"");
  }

  public boolean onProxy() {
    return answer == null;
  }

  /** The player is not on the other server, so only its console can run the command there. */
  static void check(RunOn runOn, ExecuteAs executeAs) {
    if (runOn != null && !runOn.onProxy() && executeAs != ExecuteAs.CONSOLE) {
      throw new IllegalArgumentException(
          "run_on \"" + runOn + "\" needs \"execute_as\": \"console\"");
    }
  }

  /**
   * What both sides call a command that runs there. By this, the one that runs it knows whether it
   * has the same command in its own copy of the file.
   *
   * @param guarded whether each answer has to be a single argument
   */
  public String hash(ExecuteAs executeAs, boolean guarded, int delayTicks, String command) {
    boolean console = executeAs == ExecuteAs.CONSOLE;
    return Message.Order.hashOf(toString(), console, guarded, delayTicks, command);
  }

  @Override
  public String toString() {
    return onProxy() ? "proxy" : "{" + answer + ".server}";
  }
}

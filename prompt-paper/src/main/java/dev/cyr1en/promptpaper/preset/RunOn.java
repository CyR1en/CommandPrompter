package dev.cyr1en.promptpaper.preset;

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

  @Override
  public String toString() {
    return onProxy() ? "proxy" : "{" + answer + ".server}";
  }
}

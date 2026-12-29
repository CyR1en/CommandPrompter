package dev.cyr1en.promptproxy.velocity;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A finished command that runs now. A player can have several, even with the same line, because a
 * delayed command of an earlier prompt may run as well.
 */
final class Running {
  private final Object player;
  private final String line;

  /** Whether Velocity could not make sense of this line, by the thread that last ran it. */
  private final Map<Thread, Boolean> misread = new ConcurrentHashMap<>();

  Running(Object player, String line) {
    this.player = player;
    this.line = asRun(line);
  }

  /** Call this for every command that Velocity runs, on the thread that runs it. */
  void ran(Object source, String command, boolean misread) {
    if (player == source && line.equals(asRun(command))) {
      this.misread.put(Thread.currentThread(), misread);
    }
  }

  /**
   * Call this as soon as the command is over. The thread that ran it notices that first, unless the
   * command was too quick, and so knows it from another one with the same line.
   */
  boolean wasMisread() {
    var here = misread.get(Thread.currentThread());
    return here != null ? here : misread.containsValue(true);
  }

  /**
   * The line as Velocity reads it: case matters in the arguments, but not in the command's name.
   */
  private static String asRun(String line) {
    var parts = line.trim().split(" ", 2);
    parts[0] = parts[0].toLowerCase(Locale.ENGLISH);
    return String.join(" ", parts);
  }
}

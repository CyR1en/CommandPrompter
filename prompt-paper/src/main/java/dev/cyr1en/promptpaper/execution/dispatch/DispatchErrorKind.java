package dev.cyr1en.promptpaper.execution.dispatch;

/** Categorized failure reasons for command dispatch operations. */
public enum DispatchErrorKind {
  /** Request parameters or arguments were invalid, blank, or null. */
  INVALID_REQUEST,
  /** Action requested console execution without necessary provenance or player permission. */
  UNAUTHORIZED_CONSOLE,
  /** Permission attachment definition was null, blank, or invalid. */
  INVALID_ATTACHMENT,
  /** Platform failed to create or allocate permission attachment on player. */
  ATTACHMENT_CREATION_FAILED,
  /** Bukkit dispatch returned boolean false. */
  DISPATCH_RETURNED_FALSE,
  /** Bukkit dispatch threw an unhandled exception. */
  EXCEPTION_THROWN,
  /** Target or initiator player entity scheduler was retired or unavailable. */
  SCHEDULER_RETIRED,
  /** A plugin, on this server or on the proxy, cancelled the finished command. It never ran. */
  CANCELLED_BY_LISTENER,
  /** The execution ended before the scheduled command could be dispatched. */
  EXECUTION_CANCELLED,
  /** The proxy could not be asked, or not in time, so the command did not run. */
  PROXY_SILENT,
  /** The command belongs to the proxy, which did not run it. */
  PROXY_REFUSED,
  /** The proxy had the word to run the command, and did not say what became of it. */
  UNCONFIRMED;

  /**
   * Whether nobody knows if the command runs. Then neither the commands for a finished prompt nor
   * those for a cancelled one are right.
   */
  public boolean mayHaveRun() {
    return this == UNCONFIRMED;
  }

  /** What to tell the player instead of the detail, which is English, or null. */
  public String messageKey() {
    return switch (this) {
      case PROXY_SILENT -> "network.command.no_answer";
      case PROXY_REFUSED -> "network.command.refused";
      case UNCONFIRMED -> "network.command.unconfirmed";
      default -> null;
    };
  }
}

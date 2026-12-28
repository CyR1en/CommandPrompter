package dev.cyr1en.promptui.api;

import java.util.Objects;

/**
 * Why a {@link PromptNetwork} has no answer. The arguments were fine, so the same question may work
 * at another time.
 *
 * @since 3.5.0
 */
public class PromptNetworkException extends RuntimeException {

  /** What went wrong. Later versions may add more. */
  public enum Reason {
    /**
     * There was no answer in time, the viewer has left this server, or CommandPrompter is disabled.
     * The proxy also stays silent if other servers had to be asked for the same viewer more than 50
     * times in a second.
     */
    NO_ANSWER,
    /**
     * The filter names a server, but this server is not linked to a proxy. That can also happen to
     * the first player after a restart, whose link takes a moment.
     */
    NO_PROXY,
    /**
     * The filter names something that is neither a server nor a group of servers. A server that the
     * viewer may not know about looks the same.
     */
    UNKNOWN_SERVER,
    /** Something broke, for example in the plugin behind a filter. The cause says what. */
    FAILED
  }

  private final Reason reason;

  public PromptNetworkException(Reason reason, String message) {
    this(reason, message, null);
  }

  public PromptNetworkException(Reason reason, String message, Throwable cause) {
    super(message, cause);
    this.reason = Objects.requireNonNull(reason, "reason must not be null");
  }

  public Reason reason() {
    return reason;
  }
}

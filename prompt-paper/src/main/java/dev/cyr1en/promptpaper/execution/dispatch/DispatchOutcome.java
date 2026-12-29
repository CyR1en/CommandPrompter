package dev.cyr1en.promptpaper.execution.dispatch;

import java.util.Objects;
import java.util.Optional;

/**
 * Immutable result of a command dispatch invocation.
 *
 * @param elsewhere the proxy has the {@link PrimaryDispatchRequest#orders()} of the command, so
 *     nothing is left to send
 * @param whenOver what to do when nothing that belongs to the command has to run at once any more.
 *     It may run more than once, on any thread.
 */
public record DispatchOutcome(
    boolean isSuccess,
    DispatchError error,
    String rewrittenCommand,
    boolean elsewhere,
    Runnable whenOver) {
  private static final Runnable NOTHING = () -> {};

  public DispatchOutcome(boolean isSuccess, DispatchError error, String rewrittenCommand) {
    this(isSuccess, error, rewrittenCommand, false, NOTHING);
  }

  public DispatchOutcome {
    Objects.requireNonNull(whenOver, "whenOver must not be null");
    if (!isSuccess && error == null) {
      error = DispatchError.of(DispatchErrorKind.DISPATCH_RETURNED_FALSE, "dispatch failed");
    }
  }

  public static DispatchOutcome success() {
    return new DispatchOutcome(true, null, null);
  }

  /** Success for a command that a listener replaced; carries the command that actually ran. */
  public static DispatchOutcome success(String rewrittenCommand) {
    return new DispatchOutcome(true, null, rewrittenCommand);
  }

  /** Success for a command that the proxy took, together with its orders. */
  public static DispatchOutcome successElsewhere(Runnable whenOver) {
    return new DispatchOutcome(true, null, null, true, whenOver);
  }

  /** This outcome for a command whose orders the proxy has. */
  public DispatchOutcome withOrdersElsewhere() {
    return new DispatchOutcome(isSuccess, error, rewrittenCommand, true, whenOver);
  }

  public static DispatchOutcome cancelledByListener() {
    return failure(DispatchErrorKind.CANCELLED_BY_LISTENER, "cancelled by a command listener");
  }

  /** Bukkit had nothing to run. It does not say which of the two reasons it was. */
  public static DispatchOutcome notHere(String command) {
    return failure(
        DispatchErrorKind.DISPATCH_RETURNED_FALSE,
        "this server does not know /" + command.split(" ", 2)[0] + ", or did not allow it");
  }

  public static DispatchOutcome failure(DispatchError error) {
    Objects.requireNonNull(error, "error must not be null for failure outcome");
    return new DispatchOutcome(false, error, null);
  }

  public static DispatchOutcome failure(DispatchErrorKind kind, String detail) {
    return failure(DispatchError.of(kind, detail));
  }

  public static DispatchOutcome failure(DispatchErrorKind kind, Throwable cause) {
    return failure(DispatchError.of(kind, cause));
  }

  public boolean isFailure() {
    return !isSuccess;
  }

  public boolean isCancelledByListener() {
    return error != null && error.kind() == DispatchErrorKind.CANCELLED_BY_LISTENER;
  }

  public Optional<DispatchError> optionalError() {
    return Optional.ofNullable(error);
  }
}

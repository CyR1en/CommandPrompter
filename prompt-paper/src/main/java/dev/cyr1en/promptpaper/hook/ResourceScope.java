package dev.cyr1en.promptpaper.hook;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.function.Consumer;

/**
 * Thread-safe, strictly idempotent LIFO cleanup scope owned by a single hook activation.
 *
 * <p>Cleanups run in reverse registration order with per-item fault isolation so one throwing
 * teardown step can never skip subsequent cleanups. If a cleanup is added after the scope is
 * already closed, it is executed immediately and {@link #add} returns {@code false}.
 */
public final class ResourceScope implements AutoCloseable {

  private final Object lock = new Object();
  private final Deque<AutoCloseable> cleanups = new ArrayDeque<>();
  private final Consumer<Throwable> onError;
  private boolean closed;

  public ResourceScope(Consumer<Throwable> onError) {
    this.onError = Objects.requireNonNull(onError, "onError");
  }

  /**
   * Registers a cleanup callback to run when this scope closes.
   *
   * @return {@code true} if the scope was still open and accepted the cleanup, or {@code false} if
   *     the scope was already closed (in which case {@code cleanup} has been executed immediately)
   */
  public boolean add(AutoCloseable cleanup) {
    Objects.requireNonNull(cleanup, "cleanup");
    boolean alreadyClosed;
    synchronized (lock) {
      alreadyClosed = closed;
      if (!alreadyClosed) {
        cleanups.push(cleanup);
      }
    }
    if (alreadyClosed) {
      runIsolated(cleanup);
      return false;
    }
    return true;
  }

  /** Returns {@code true} once this scope has begun or completed closing. */
  public boolean isClosed() {
    synchronized (lock) {
      return closed;
    }
  }

  /** Closes all registered cleanups in LIFO order. Calling more than once is a no-op. */
  @Override
  public void close() {
    List<AutoCloseable> toRun;
    synchronized (lock) {
      if (closed) return;
      closed = true;
      toRun = new ArrayList<>(cleanups);
      cleanups.clear();
    }
    for (var cleanup : toRun) {
      runIsolated(cleanup);
    }
  }

  private void runIsolated(AutoCloseable cleanup) {
    try {
      cleanup.close();
    } catch (ServiceConfigurationError | LinkageError | Exception e) {
      try {
        onError.accept(e);
      } catch (ServiceConfigurationError | LinkageError | RuntimeException ignored) {
        // Never let a failing error reporter abort remaining cleanups.
      }
    }
  }
}

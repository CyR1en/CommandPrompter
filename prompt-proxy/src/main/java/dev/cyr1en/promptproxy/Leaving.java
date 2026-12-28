package dev.cyr1en.promptproxy;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Keeps a player on their server while it still has something to do for a command that ran. Of the
 * moves to another server, only the last one waits for that.
 */
final class Leaving {
  /**
   * @param run the number of the request
   * @param over completes when the server is done, or after a while
   */
  private record Stay(long run, CompletableFuture<Void> over) {}

  /** For the last command that ran. Most of the time it is over. */
  private volatile Stay stay = new Stay(0, CompletableFuture.completedFuture(null));

  /** The move that waits, or null. Completes with whether it goes on. */
  private final AtomicReference<CompletableFuture<Boolean>> move = new AtomicReference<>();

  /**
   * Whether a move that waited had to make way for another one. After that, this server keeps
   * nobody. Otherwise a hacked one could keep its player for good, because it can start such a move
   * through BungeeCord's own plugin channel whenever they want to go.
   */
  private volatile boolean madeWay;

  /**
   * Whether a move waits. Until that is over, nothing that their server starts for the player may
   * run. The move would not wait for it, and it could put another move in its place.
   */
  boolean waits() {
    return move.get() != null;
  }

  /** Keeps the player here for a command that is about to run. Returns what ends this. */
  Runnable keep(long run) {
    if (madeWay) return () -> {};
    var next = new Stay(run, new CompletableFuture<>());
    stay = next;
    return () -> next.over().complete(null);
  }

  /** The server is done with this command. */
  void done(long run) {
    var last = stay;
    if (last.run() == run) last.over().complete(null);
  }

  /** The player wants to go elsewhere. See {@link NetworkCore#mayLeave}. */
  CompletableFuture<Boolean> ask() {
    var next = new CompletableFuture<Boolean>();
    replace(next);
    stay.over()
        .thenRun(
            () -> {
              if (move.compareAndSet(next, null)) next.complete(true);
            });
    return next;
  }

  /** The move that waits is over. */
  void drop() {
    replace(null);
  }

  private void replace(CompletableFuture<Boolean> next) {
    var earlier = move.getAndSet(next);
    if (earlier == null) return;
    madeWay = true;
    earlier.complete(false);
  }
}

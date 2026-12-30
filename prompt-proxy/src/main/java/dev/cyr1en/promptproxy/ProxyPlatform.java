package dev.cyr1en.promptproxy;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * The few things the shared code needs from a proxy. {@code P} is that proxy's player type.
 *
 * <p>Any thread may call any of this, and the answers may arrive on any thread.
 */
public interface ProxyPlatform<P> {
  UUID id(P player);

  String name(P player);

  P byId(UUID id);

  /** Names of everyone on the proxy, also of those who are on no server yet. */
  Collection<String> players();

  /** Whether this connection is still open. False before the event that says the player left. */
  boolean online(P player);

  boolean allowed(P player, String permission);

  /** Whether the player may go to another server with the proxy's own {@code /server}. */
  boolean mayUseServerCommand(P player);

  Collection<String> servers();

  /** Names of the servers this player may join. */
  Collection<String> servers(P player);

  CompletionStage<Boolean> ping(String server);

  CompletionStage<List<String>> complete(P player, String line);

  /** Whether the proxy would run this label itself if the player typed it. */
  boolean owns(P player, String label);

  /** Whether the proxy has this command at all, even if some players may not use it. */
  boolean has(String label);

  /**
   * Asks the other plugins on the proxy whether the player may run this line. Completes with the
   * line to run, which they may have changed, with an empty one if they leave it to the player's
   * server, or with null if it must not run and the player has been told why. Never fails.
   */
  CompletionStage<String> vet(P player, String line);

  /**
   * Completes once the command has run, with false if there was none to run or it failed. The
   * player has been told about a failure. BungeeCord never says whether a command failed.
   */
  CompletionStage<Boolean> run(P player, String line);

  /**
   * As {@link #vet} and {@link #run}, with the console's permissions. One that fails counts as run,
   * because the console has been told why.
   */
  CompletionStage<Boolean> runAsConsole(String line);

  /**
   * Completes with false as soon as it is clear that the player stays. True may come too early,
   * when the server can still turn them away. The adapter then calls {@link NetworkCore#refused}.
   * Never fails.
   */
  CompletionStage<Boolean> connect(P player, String server);

  /** Must not occupy a thread while it waits. */
  void later(Runnable task, long millis);

  /** The clock that {@link #later} follows. */
  default long nanoTime() {
    return System.nanoTime();
  }

  /** Tells the owner, on the console, about something that needs their attention. */
  void warn(String message);
}

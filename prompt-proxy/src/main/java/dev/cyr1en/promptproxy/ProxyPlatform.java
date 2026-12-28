package dev.cyr1en.promptproxy;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** The few things the shared code needs from a proxy. {@code P} is that proxy's player type. */
public interface ProxyPlatform<P> {
  UUID id(P player);

  String name(P player);

  P byId(UUID id);

  boolean allowed(P player, String permission);

  Collection<String> servers();

  /** Names of the servers this player may join. */
  Collection<String> servers(P player);

  CompletionStage<Boolean> ping(String server);

  CompletionStage<List<String>> complete(P player, String line);

  /** Whether the proxy would run this label itself if the player typed it. */
  boolean owns(P player, String label);

  CompletionStage<Boolean> run(P player, String line);

  void runAsConsole(String line);

  CompletionStage<Boolean> connect(P player, String server);

  void later(Runnable task, long millis);

  void log(String message);
}

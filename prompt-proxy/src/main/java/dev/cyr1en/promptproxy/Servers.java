package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.ServersResult;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** The servers a player can pick from. */
final class Servers<P> {
  private static final long PING_NANOS = TimeUnit.SECONDS.toNanos(10);

  private record Ping(CompletableFuture<Boolean> up, long at) {}

  private final Seats<P> seats;
  private final Map<String, Ping> pings = new ConcurrentHashMap<>();

  Servers(Seats<P> seats) {
    this.seats = seats;
  }

  CompletionStage<?> list(P player, Seat seat, Message.ListServers asked) {
    var config = seats.settings().config();
    var known = seats.known(player, seat);
    var all = known.stream().sorted(config.order()).toList();
    var names = Players.onPage(all, asked.offset(), asked.limit());
    var up = names.stream().map(n -> up(n, known)).toList();
    return CompletableFuture.allOf(up.toArray(CompletableFuture[]::new))
        .thenRun(
            () -> {
              var pinged = up.iterator();
              var rows =
                  names.stream().map(n -> row(n, config, pinged.next().join(), known)).toList();
              seats.send(seat, new ServersResult(asked.request(), all.size(), rows));
            });
  }

  /** Counts only players this viewer may see, so a vanished one does not show up as a number. */
  private ServersResult.Row row(String name, ProxyConfig config, boolean up, Set<String> known) {
    var listed = config.server(name);
    long players = seats.on(name).filter(s -> seats.visible(known, s)).count();
    return new ServersResult.Row(
        name, listed.title(), listed.icon(), up || players > 0, (int) players);
  }

  /**
   * A server with players on it is up. Any other one is pinged, at most every ten seconds. That
   * includes one with players this viewer may not see, who would show in the answer otherwise.
   */
  private CompletableFuture<Boolean> up(String server, Set<String> known) {
    if (seats.on(server).anyMatch(s -> seats.visible(known, s))) {
      return CompletableFuture.completedFuture(true);
    }
    long now = seats.proxy.nanoTime();
    pings.values().removeIf(ping -> now - ping.at() >= PING_NANOS);
    return pings.computeIfAbsent(server, s -> new Ping(ping(s), now)).up();
  }

  private CompletableFuture<Boolean> ping(String server) {
    var done = new CompletableFuture<Boolean>();
    seats.after(Seats.REPLY_MILLIS, () -> done.complete(false));
    seats
        .proxy
        .ping(server)
        .whenComplete(
            (up, error) -> {
              boolean answers = error == null && up;
              // Too late for whoever asked, but the next one should not read that it is down.
              if (!done.complete(answers) && answers) {
                var known = CompletableFuture.completedFuture(true);
                pings.put(server, new Ping(known, seats.proxy.nanoTime()));
              }
            });
    return done;
  }
}

package dev.cyr1en.promptpaper.screen.server;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.ListServers;
import dev.cyr1en.promptnetwork.Message.ServersResult;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.RemoteText;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * Asks the proxy for the servers that one screen offers its player. If there is no list, the player
 * is told why and the screen gets a failure to report.
 */
public final class ServerList {
  /**
   * @param icon the name of a material, which may be empty or unknown here
   * @param here whether the player is on it
   */
  public record Server(
      String name, Component title, String icon, boolean up, int players, boolean here) {}

  /**
   * @param total how many servers all pages have together
   */
  public record Page(int total, List<Server> servers) {}

  /** The proxy sent no servers, and the player knows why. */
  public static final class NoAnswer extends RuntimeException {
    private NoAnswer() {
      super("The proxy sent no servers");
    }
  }

  private final CommandPrompter plugin;
  private final Player player;
  private final boolean wholeNetwork;
  private final AtomicLong question = new AtomicLong();

  /**
   * @param wholeNetwork false to list only the server the player is on
   */
  public ServerList(CommandPrompter plugin, Player player, boolean wholeNetwork) {
    this.plugin = plugin;
    this.player = player;
    this.wholeNetwork = wholeNetwork;
  }

  /**
   * Fetches one page. Only the newest question of a list is answered.
   *
   * @param failed gets a {@link NoAnswer} if the proxy sent nothing, or what went wrong with the
   *     answer
   */
  public void page(int offset, int limit, Consumer<Page> shown, Consumer<Throwable> failed) {
    if (!wholeNetwork) {
      all(servers -> shown.accept(new Page(servers.size(), servers)), failed);
      return;
    }
    long asked = question.incrementAndGet();
    ask(offset, limit, Network.REPLY)
        .thenAccept(
            reply ->
                answer(
                    asked,
                    // Servers can disappear between two pages. Only an empty first page means none.
                    reply.filter(result -> offset > 0 || !result.rows().isEmpty()),
                    result -> shown.accept(new Page(result.total(), servers(result.rows()))),
                    failed));
  }

  /** Fetches every page, all of them within the time that one answer may take. */
  public void all(Consumer<List<Server>> shown, Consumer<Throwable> failed) {
    long asked = question.incrementAndGet();
    rest(asked, System.nanoTime() + Network.REPLY.toNanos(), 0, new LinkedHashMap<>())
        .thenAccept(
            rows ->
                answer(
                    asked,
                    rows.map(
                            found ->
                                wholeNetwork ? found : found.stream().filter(this::here).toList())
                        .filter(found -> !found.isEmpty()),
                    found -> shown.accept(servers(found)),
                    failed));
  }

  /** Drops the answer that is still on its way. */
  public void cancel() {
    question.incrementAndGet();
  }

  private CompletableFuture<Optional<ServersResult>> ask(int offset, int limit, Duration wait) {
    return plugin
        .network()
        .ask(player, wait, ServersResult.class, number -> new ListServers(number, offset, limit));
  }

  /**
   * The rows from this offset on, added to the ones before it. Empty if the question is out of date
   * or the time is up.
   *
   * @param end when the time is up, as {@link System#nanoTime()}
   */
  private CompletableFuture<Optional<List<ServersResult.Row>>> rest(
      long asked, long end, int offset, Map<String, ServersResult.Row> found) {
    var left = Duration.ofNanos(end - System.nanoTime());
    if (question.get() != asked || !left.isPositive()) {
      return CompletableFuture.completedFuture(Optional.empty());
    }
    return ask(offset, Message.PAGE, left)
        .thenCompose(
            reply -> {
              if (reply.isEmpty()) return CompletableFuture.completedFuture(Optional.empty());
              var rows = reply.get().rows();
              // A server that moved to a later page meanwhile is listed once.
              for (var row : rows) found.putIfAbsent(row.name(), row);
              int next = offset + rows.size();
              return rows.isEmpty() || next >= reply.get().total()
                  ? CompletableFuture.completedFuture(Optional.of(List.copyOf(found.values())))
                  : rest(asked, end, next, found);
            });
  }

  private boolean here(ServersResult.Row row) {
    return plugin
        .network()
        .greeting(player.getUniqueId())
        .filter(hello -> hello.server().equals(row.name()))
        .isPresent();
  }

  private List<Server> servers(List<ServersResult.Row> rows) {
    return rows.stream()
        .map(
            row ->
                new Server(
                    row.name(),
                    row.title().equals(row.name())
                        ? Component.text(row.name())
                        : RemoteText.format(row.title(), row.name()),
                    row.icon(),
                    row.up(),
                    row.players(),
                    here(row)))
        .toList();
  }

  private <T> void answer(
      long asked, Optional<T> answer, Consumer<T> shown, Consumer<Throwable> failed) {
    if (question.get() != asked) return;
    if (answer.isEmpty()) {
      var alone = plugin.network().standing(player.getUniqueId()) == Network.Standing.ABSENT;
      var reason = alone ? "server_ui.no_proxy" : "server_ui.no_answer";
      player.sendMessage(plugin.getConfigLoader().getI18n().get(reason, player));
      failed.accept(new NoAnswer());
      return;
    }
    try {
      shown.accept(answer.get());
    } catch (RuntimeException | Error failure) {
      plugin
          .getPluginLogger()
          .err("Unable to show the servers to " + player.getName() + ": " + failure.getMessage());
      failed.accept(failure);
    }
  }
}

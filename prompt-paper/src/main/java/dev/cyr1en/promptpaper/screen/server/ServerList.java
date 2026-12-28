package dev.cyr1en.promptpaper.screen.server;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.ListServers;
import dev.cyr1en.promptnetwork.Message.ServersResult;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.RemoteText;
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

  /** Fetches one page. Only the newest question of a list is answered. */
  public void page(int offset, int limit, Consumer<Page> shown, Consumer<Throwable> failed) {
    if (!wholeNetwork) {
      all(servers -> shown.accept(new Page(servers.size(), servers)), failed);
      return;
    }
    long asked = question.incrementAndGet();
    ask(offset, limit)
        .thenAccept(
            reply -> {
              var page = reply.map(result -> new Page(result.total(), servers(result.rows())));
              // Servers can disappear between two pages. Only an empty first page means none.
              answer(asked, page.filter(p -> offset > 0 || !p.servers().isEmpty()), shown, failed);
            });
  }

  /** Fetches every page. */
  public void all(Consumer<List<Server>> shown, Consumer<Throwable> failed) {
    long asked = question.incrementAndGet();
    rest(0, new LinkedHashMap<>())
        .thenAccept(
            rows -> {
              var servers =
                  rows.map(this::servers)
                      .map(
                          list -> wholeNetwork ? list : list.stream().filter(Server::here).toList())
                      .filter(list -> !list.isEmpty());
              answer(asked, servers, shown, failed);
            });
  }

  /** Drops the answer that is still on its way. */
  public void cancel() {
    question.incrementAndGet();
  }

  private CompletableFuture<Optional<ServersResult>> ask(int offset, int limit) {
    return plugin
        .network()
        .ask(
            player,
            Network.REPLY,
            ServersResult.class,
            number -> new ListServers(number, offset, limit));
  }

  /** The rows from this offset on, added to the ones before it. */
  private CompletableFuture<Optional<List<ServersResult.Row>>> rest(
      int offset, Map<String, ServersResult.Row> found) {
    return ask(offset, Message.PAGE)
        .thenCompose(
            reply -> {
              if (reply.isEmpty()) return CompletableFuture.completedFuture(Optional.empty());
              var rows = reply.get().rows();
              // A server that moved to a later page meanwhile is listed once.
              for (var row : rows) found.putIfAbsent(row.name(), row);
              int next = offset + rows.size();
              return rows.isEmpty() || next >= reply.get().total()
                  ? CompletableFuture.completedFuture(Optional.of(List.copyOf(found.values())))
                  : rest(next, found);
            });
  }

  private List<Server> servers(List<ServersResult.Row> rows) {
    var here = plugin.network().greeting(player.getUniqueId()).map(Message.Hello::server);
    return rows.stream()
        .map(
            row ->
                new Server(
                    row.name(),
                    row.title().isBlank() || row.title().equals(row.name())
                        ? Component.text(row.name())
                        : RemoteText.format(row.title()),
                    row.icon(),
                    row.up(),
                    row.players(),
                    here.filter(row.name()::equals).isPresent()))
        .toList();
  }

  private <T> void answer(
      long asked, Optional<T> answer, Consumer<T> shown, Consumer<Throwable> failed) {
    if (question.get() != asked) return;
    if (answer.isEmpty()) {
      var alone = plugin.network().standing(player.getUniqueId()) == Network.Standing.ABSENT;
      var reason = alone ? "server_ui.no_proxy" : "server_ui.no_answer";
      player.sendMessage(plugin.getConfigLoader().getI18n().get(reason, player));
      failed.accept(new IllegalStateException("The proxy sent no servers"));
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

package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter.Where;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Tells the proxy which players of this server pass a filter, for a viewer who may be on any
 * server. The proxy waits less than a second, so everything here comes from memory.
 */
public final class PlayerAnswers {
  /** A longer filter is not answered. No real one comes close, and each part takes time. */
  static final int LONGEST_WHO = 256;

  private final CommandPrompter plugin;

  public PlayerAnswers(CommandPrompter plugin) {
    this.plugin = plugin;
  }

  public void listen(Network network) {
    network.on(Message.Check.class, this::check);
    network.on(Message.Query.class, this::query);
  }

  /** Who passes a filter, and whether everyone could be asked about it in time. */
  private record Passing(List<UUID> players, boolean complete) {}

  private void check(Player carrier, Message.Check asked) {
    var player = Stream.ofNullable(Bukkit.getPlayer(asked.player())).toList();
    answer(
        carrier,
        passing(asked.who(), new Viewer(asked.viewer(), asked.viewerName()), player)
            .thenApply(
                found ->
                    found.complete()
                        ? new Message.CheckResult(asked.question(), !found.players().isEmpty())
                        : null));
  }

  private void query(Player carrier, Message.Query asked) {
    var players = Bukkit.getOnlinePlayers();
    answer(
        carrier,
        passing(asked.who(), new Viewer(asked.viewer(), asked.viewerName()), players)
            .thenApply(
                found ->
                    new Message.QueryResult(asked.question(), found.complete(), found.players())));
  }

  /**
   * @param answer what to tell the proxy, or null for nothing. It then knows that nobody knows.
   */
  private void answer(Player carrier, CompletableFuture<? extends Message> answer) {
    answer.whenComplete(
        (message, failure) -> {
          if (failure != null) {
            plugin
                .getLogger()
                .log(Level.SEVERE, "Could not tell the proxy who passes a filter", failure);
          } else if (message != null) {
            plugin.network().tell(carrier, message);
          }
        });
  }

  /**
   * Which of these players pass a filter. Nobody passes one with a part that this server does not
   * know, or one that no server sends: where to look is for the proxy to decide.
   */
  private CompletableFuture<Passing> passing(
      String who, Viewer viewer, Collection<? extends Player> players) {
    var heads = plugin.getHeadCache();
    var parts = who.length() > LONGEST_WHO ? null : heads.readFilter(who);
    if (parts == null
        || parts.stream()
            .anyMatch(part -> part.filter() == null || part.filter() instanceof Where)) {
      return CompletableFuture.completedFuture(new Passing(List.of(), true));
    }
    Predicate<Player> visible = player -> !heads.isVanished(player);
    Supplier<Predicate<Player>> filter =
        () ->
            parts.stream()
                .map(part -> part.filter().matcher(viewer))
                .reduce(visible, Predicate::and);
    if (parts.stream().allMatch(part -> part.filter().anyThread())) {
      var passes = filter.get();
      return PlayerExecutor.readHere(
              players, player -> passes.test(player) ? player.getUniqueId() : null)
          .thenApply(all -> new Passing(all, true));
    }
    // A filter may read the viewer, which belongs on their own thread if they are here.
    var here = Bukkit.getPlayer(viewer.id());
    var read =
        here == null
            ? CompletableFuture.completedFuture(List.of(filter.get()))
            : PlayerExecutor.readEach(plugin, List.of(here), x -> filter.get(), late -> null);
    return read.thenCompose(
        found ->
            found.isEmpty()
                ? CompletableFuture.completedFuture(new Passing(List.of(), false))
                : passing(found.getFirst(), players));
  }

  private CompletableFuture<Passing> passing(
      Predicate<Player> filter, Collection<? extends Player> players) {
    var complete = new AtomicBoolean(true);
    return PlayerExecutor.<UUID>readEach(
            plugin,
            players,
            player -> filter.test(player) ? player.getUniqueId() : null,
            late -> {
              complete.set(false);
              return null;
            })
        .thenApply(passing -> new Passing(passing, complete.get()));
  }
}

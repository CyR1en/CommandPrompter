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

  private void check(Player carrier, Message.Check asked) {
    var player = Stream.ofNullable(Bukkit.getPlayer(asked.player())).toList();
    answer(
        carrier,
        passing(asked.who(), new Viewer(asked.viewer(), asked.viewerName()), player)
            .thenApply(passing -> new Message.CheckResult(asked.question(), !passing.isEmpty())));
  }

  private void query(Player carrier, Message.Query asked) {
    var players = Bukkit.getOnlinePlayers();
    answer(
        carrier,
        passing(asked.who(), new Viewer(asked.viewer(), asked.viewerName()), players)
            .thenApply(passing -> new Message.QueryResult(asked.question(), passing)));
  }

  private void answer(Player carrier, CompletableFuture<? extends Message> answer) {
    answer.whenComplete(
        (message, failure) -> {
          if (failure == null) plugin.network().tell(carrier, message);
          else {
            plugin
                .getLogger()
                .log(Level.SEVERE, "Could not tell the proxy who passes a filter", failure);
          }
        });
  }

  /**
   * Which of these players pass a filter. Nobody passes one with a part that this server does not
   * know, or one that no server sends: where to look is for the proxy to decide.
   */
  private CompletableFuture<List<UUID>> passing(
      String who, Viewer viewer, Collection<? extends Player> players) {
    var heads = plugin.getHeadCache();
    var parts = who.length() > LONGEST_WHO ? null : heads.readFilter(who);
    if (parts == null
        || parts.stream()
            .anyMatch(part -> part.filter() == null || part.filter() instanceof Where)) {
      return CompletableFuture.completedFuture(List.of());
    }
    var matchers = parts.stream().map(part -> part.filter().matcher(viewer)).toList();
    return PlayerExecutor.readEach(
        plugin,
        players,
        player ->
            !heads.isVanished(player) && matchers.stream().allMatch(each -> each.test(player))
                ? player.getUniqueId()
                : null);
  }
}

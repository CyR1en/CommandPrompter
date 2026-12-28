package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter.Where;
import java.util.ArrayList;
import java.util.List;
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
    var viewer = new Viewer(asked.viewer(), asked.viewerName());
    boolean passes =
        passing(asked.who(), viewer).stream()
            .anyMatch(player -> player.getUniqueId().equals(asked.player()));
    plugin.network().tell(carrier, new Message.CheckResult(asked.question(), passes));
  }

  private void query(Player carrier, Message.Query asked) {
    var viewer = new Viewer(asked.viewer(), asked.viewerName());
    var passing = passing(asked.who(), viewer).stream().map(Player::getUniqueId).toList();
    plugin.network().tell(carrier, new Message.QueryResult(asked.question(), passing));
  }

  /**
   * Nobody passes a filter with a part that this server does not know, or one that no server sends:
   * where to look is for the proxy to decide.
   */
  private List<Player> passing(String who, Viewer viewer) {
    if (who.length() > LONGEST_WHO) return List.of();
    var heads = plugin.getHeadCache();
    var parts = heads.readFilter(who);
    if (parts.stream().anyMatch(part -> part.filter() == null || part.filter() instanceof Where)) {
      return List.of();
    }
    var passing = new ArrayList<Player>(Bukkit.getOnlinePlayers());
    passing.removeIf(heads::isVanished);
    for (var part : parts) {
      if (passing.isEmpty()) break;
      passing.retainAll(part.filter().filter(viewer));
    }
    return passing;
  }
}

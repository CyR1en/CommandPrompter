package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * The players of this server. It answers at once.
 *
 * <p>Every page is made from the players who are online at that moment. Only the heads of the rows
 * that are shown get built, so a full server costs no more than a full page.
 */
public final class LocalPlayerSource implements PlayerSource {

  private final CommandPrompter plugin;
  private final Player viewer;
  private final String filter;
  private final boolean typed;

  /**
   * @param filter the filter as written in the tag or preset, or null
   * @param typed whether a player typed the tag. Such a tag cannot ask who holds a permission.
   */
  public LocalPlayerSource(CommandPrompter plugin, Player viewer, String filter, boolean typed) {
    this.plugin = plugin;
    this.viewer = viewer;
    this.filter = filter;
    this.typed = typed;
  }

  private record Named(Player player, String name) {}

  @Override
  public CompletionStage<Answer> page(String search, int offset, int limit) {
    var heads = plugin.getHeadCache();
    var config = plugin.getConfigLoader().getPromptConfig();
    var filters = heads.extractFilters(filter);
    if (typed && filters.stream().anyMatch(CacheFilter.PermissionFilter.class::isInstance)) {
      var i18n = plugin.getConfigLoader().getI18n();
      return CompletableFuture.completedFuture(
          new NoPage(i18n.get("player_ui.permission_filter", viewer)));
    }

    var players =
        new ArrayList<Player>(
            Bukkit.getOnlinePlayers().stream().filter(p -> !heads.isVanished(p)).toList());
    for (var each : filters) players.retainAll(each.filter(viewer));

    var configured = filters.isEmpty() ? null : filters.getFirst().getFormat(config);
    var format =
        configured == null || configured.isBlank() || "%s".equals(configured)
            ? config.skullNameFormat()
            : configured;

    // Sorting and searching go by the name on the head, with its placeholders as they are now.
    List<Player> matching = players;
    if (search != null || config.sorted()) {
      var named = players.stream().map(p -> new Named(p, heads.shownName(p, format)));
      if (search != null) {
        var term = search.toLowerCase(Locale.ROOT);
        named = named.filter(p -> p.name().toLowerCase(Locale.ROOT).contains(term));
      }
      if (config.sorted()) {
        named = named.sorted(Comparator.comparing(Named::name, String.CASE_INSENSITIVE_ORDER));
      }
      matching = named.map(Named::player).toList();
    }

    var server = server();
    var rows =
        matching.stream()
            .skip(offset)
            .limit(limit)
            .map(
                p ->
                    new Row(
                        new PickedPlayer(p.getUniqueId(), p.getName(), server),
                        () -> heads.getHeadFor(p, format).orElse(null)))
            .toList();
    return CompletableFuture.completedFuture(new Page(rows, matching.size(), List.of()));
  }

  @Override
  public CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player) {
    var heads = plugin.getHeadCache();
    var target = Bukkit.getPlayer(player.id());
    var valid =
        target != null
            && target.isOnline()
            && !heads.isVanished(target)
            && heads.extractFilters(filter).stream()
                .allMatch(each -> each.filter(viewer).contains(target));
    return CompletableFuture.completedFuture(
        valid
            ? Optional.of(new PickedPlayer(target.getUniqueId(), target.getName(), server()))
            : Optional.empty());
  }

  /** What the proxy calls this server, or empty without one. */
  private String server() {
    return plugin.network().greeting(viewer.getUniqueId()).map(Message.Hello::server).orElse("");
  }
}

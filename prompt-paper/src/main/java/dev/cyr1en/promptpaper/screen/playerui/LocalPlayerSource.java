package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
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
  private List<CacheFilter> filters;

  /** Who matches {@link #matchingSearch}, in order. Null when it has to be found anew. */
  private List<UUID> matching;

  private String matchingSearch;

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
    if (typed && filters().stream().anyMatch(CacheFilter.PermissionFilter.class::isInstance)) {
      var i18n = plugin.getConfigLoader().getI18n();
      return CompletableFuture.completedFuture(
          new NoPage(i18n.get("player_ui.permission_filter", viewer)));
    }
    if (matching == null || offset == 0 || !Objects.equals(search, matchingSearch)) list(search);
    var rows = rows(offset, limit);
    if (rows.isEmpty() && offset > 0) {
      // Everyone on this page left since the list was made.
      list(search);
      rows = rows(offset, limit);
    }
    return CompletableFuture.completedFuture(new Page(rows, matching.size(), List.of()));
  }

  /** The filter, read once: reading it logs which parts cannot work. */
  private List<CacheFilter> filters() {
    if (filters == null) filters = plugin.getHeadCache().extractFilters(filter);
    return filters;
  }

  /** The format of the names on the heads: that of the first filter, if it has one. */
  private String nameFormat() {
    var config = plugin.getConfigLoader().getPromptConfig();
    var configured = filters().isEmpty() ? null : filters().getFirst().getFormat(config);
    return configured == null || configured.isBlank() || "%s".equals(configured)
        ? config.skullNameFormat()
        : configured;
  }

  /** Finds everyone who matches now, in the order in which they are shown. */
  private void list(String search) {
    var heads = plugin.getHeadCache();
    var config = plugin.getConfigLoader().getPromptConfig();
    var players =
        new ArrayList<Player>(
            Bukkit.getOnlinePlayers().stream().filter(p -> !heads.isVanished(p)).toList());
    for (var each : filters()) players.retainAll(each.filter(Viewer.of(viewer)));

    // Sorting and searching go by the name on the head, with its placeholders as they are now.
    List<Player> found = players;
    if (search != null || config.sorted()) {
      var format = nameFormat();
      var named = players.stream().map(p -> new Named(p, heads.shownName(p, format)));
      if (search != null) {
        var term = search.toLowerCase(Locale.ROOT);
        named = named.filter(p -> p.name().toLowerCase(Locale.ROOT).contains(term));
      }
      if (config.sorted()) {
        named = named.sorted(Comparator.comparing(Named::name, String.CASE_INSENSITIVE_ORDER));
      }
      found = named.map(Named::player).toList();
    }
    matching = found.stream().map(Player::getUniqueId).toList();
    matchingSearch = search;
  }

  /** The players of one part of the list who are still here. */
  private List<Row> rows(int offset, int limit) {
    var heads = plugin.getHeadCache();
    var format = nameFormat();
    var server = server();
    return matching.stream()
        .skip(offset)
        .limit(limit)
        .map(Bukkit::getPlayer)
        .filter(p -> p != null && !heads.isVanished(p))
        .map(
            p ->
                new Row(
                    new PickedPlayer(p.getUniqueId(), p.getName(), server),
                    () -> heads.getHeadFor(p, format).orElse(null)))
        .toList();
  }

  @Override
  public CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player) {
    var heads = plugin.getHeadCache();
    var target = Bukkit.getPlayer(player.id());
    var valid =
        target != null
            && target.isOnline()
            && !heads.isVanished(target)
            && filters().stream().allMatch(each -> each.filter(Viewer.of(viewer)).contains(target));
    if (!valid) matching = null;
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

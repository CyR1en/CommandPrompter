package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * The players of this server. It answers at once, except on Folia, where whether a player matches
 * and what they are called is found out on the thread that owns them.
 *
 * <p>Every page is made from the players who are online at that moment. Only the heads of that page
 * get built, so a full server costs no more than a full page.
 */
public final class LocalPlayerSource implements PlayerSource {

  private final CommandPrompter plugin;
  private final Player viewer;
  private final String filter;
  private final boolean typed;
  private List<CacheFilter> filters;

  /** Null when it has to be found anew who matches. */
  private volatile Matching matching;

  /** Who matches a search, in order, and whether the filter could be asked about everyone. */
  private record Matching(String search, List<UUID> players, boolean complete) {}

  private record Named(UUID id, String name) {}

  /**
   * One page of anything that is made from a player.
   *
   * @param silent the name of this server if someone is missing, as in {@link Page}
   */
  record Part<T>(List<T> rows, int total, List<String> silent) {}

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

  @Override
  public CompletionStage<Answer> page(String search, int offset, int limit) {
    if (typed && filters().stream().anyMatch(CacheFilter.PermissionFilter.class::isInstance)) {
      var i18n = plugin.getConfigLoader().getI18n();
      return CompletableFuture.completedFuture(
          new NoPage(i18n.get("player_ui.permission_filter", viewer)));
    }
    var heads = plugin.getHeadCache();
    var format = nameFormat();
    var server = server();
    return part(
            search,
            offset,
            limit,
            server,
            player -> row(player, server, heads.getHeadFor(player, format)),
            player -> row(player, server, heads.getLastHeadOf(player)))
        .thenApply(part -> new Page(part.rows(), part.total(), part.silent()));
  }

  private static Row row(Player player, String server, Optional<ItemStack> head) {
    return head.map(item -> new Row(picked(player, server), () -> item)).orElse(null);
  }

  /** As {@link #page}, for whoever needs no heads. */
  CompletionStage<Part<PickedPlayer>> players(String search, int offset, int limit) {
    var server = server();
    Function<Player, PickedPlayer> row = player -> picked(player, server);
    return part(search, offset, limit, server, row, row);
  }

  /**
   * @param row makes the row of a player, on their thread, or returns null to leave them out
   * @param late does the same on any thread, for a player whose own does not answer
   */
  private <T> CompletableFuture<Part<T>> part(
      String search,
      int offset,
      int limit,
      String server,
      Function<Player, T> row,
      Function<Player, T> late) {
    Function<Matching, CompletableFuture<Part<T>>> cut =
        found -> {
          var players =
              found.players().stream()
                  .skip(offset)
                  .limit(limit)
                  .map(Bukkit::getPlayer)
                  .filter(Objects::nonNull)
                  .toList();
          var silent = found.complete() ? List.<String>of() : List.of(server);
          return PlayerExecutor.readEach(plugin, players, row, late)
              .thenApply(rows -> new Part<>(rows, found.players().size(), silent));
        };
    var passes = passes();
    var known = matching;
    if (known == null || offset == 0 || !Objects.equals(search, known.search())) {
      return find(search, passes).thenCompose(cut);
    }
    return cut.apply(known)
        .thenCompose(
            part ->
                part.rows().isEmpty()
                    // Everyone on this page left since the list was made.
                    ? find(search, passes).thenCompose(cut)
                    : CompletableFuture.completedFuture(part));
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

  /**
   * The test for whom the viewer may pick now. Each player takes it on their own thread, unless
   * {@link #anyThread}.
   */
  private Predicate<Player> passes() {
    var heads = plugin.getHeadCache();
    var asker = Viewer.of(viewer);
    Predicate<Player> visible = player -> !heads.isVanished(player);
    return filters().stream().map(each -> each.matcher(asker)).reduce(visible, Predicate::and);
  }

  /**
   * Whether any thread may take the test. It then only asks who somebody is and who is vanished.
   */
  private boolean anyThread() {
    return filters().stream().allMatch(CacheFilter::anyThread);
  }

  /** Finds everyone who matches now, in the order in which they are shown. */
  private CompletableFuture<Matching> find(String search, Predicate<Player> passes) {
    var heads = plugin.getHeadCache();
    var format = nameFormat();
    boolean sorted = plugin.getConfigLoader().getPromptConfig().sorted();
    // Sorting and searching go by the name on the head, with its placeholders as they are now.
    boolean named = search != null || sorted;
    boolean anyThread = anyThread();
    var complete = new AtomicBoolean(true);
    Function<Player, Named> match =
        player ->
            passes.test(player)
                ? new Named(player.getUniqueId(), named ? heads.shownName(player, format) : "")
                : null;
    Function<Player, Named> late =
        player -> {
          if (!anyThread) {
            complete.set(false);
            return null;
          }
          return passes.test(player) ? new Named(player.getUniqueId(), player.getName()) : null;
        };
    var everyone = Bukkit.getOnlinePlayers();
    var matches =
        anyThread && !named
            ? PlayerExecutor.readHere(everyone, match)
            : PlayerExecutor.readEach(plugin, everyone, match, late);
    return matches.thenApply(
        found -> {
          var players = found.stream();
          if (search != null) {
            var term = search.toLowerCase(Locale.ROOT);
            players = players.filter(p -> p.name().toLowerCase(Locale.ROOT).contains(term));
          }
          if (sorted) {
            players =
                players.sorted(Comparator.comparing(Named::name, String.CASE_INSENSITIVE_ORDER));
          }
          var ids = players.map(Named::id).toList();
          return matching = new Matching(search, ids, complete.get());
        });
  }

  @Override
  public CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player) {
    var passes = passes();
    var server = server();
    Function<Player, PickedPlayer> pick =
        target -> target.isOnline() && passes.test(target) ? picked(target, server) : null;
    var target = Stream.ofNullable(Bukkit.getPlayer(player.id())).toList();
    var found =
        anyThread()
            ? PlayerExecutor.readHere(target, pick)
            : PlayerExecutor.readEach(
                plugin,
                target,
                pick,
                late -> {
                  throw new CompletionException(new TimeoutException());
                });
    return found.thenApply(
        valid -> {
          if (valid.isEmpty()) matching = null;
          return valid.stream().findFirst();
        });
  }

  private static PickedPlayer picked(Player player, String server) {
    return new PickedPlayer(player.getUniqueId(), player.getName(), server);
  }

  /** What the proxy calls this server, or empty without one. */
  private String server() {
    return plugin.network().greeting(viewer.getUniqueId()).map(Message.Hello::server).orElse("");
  }
}

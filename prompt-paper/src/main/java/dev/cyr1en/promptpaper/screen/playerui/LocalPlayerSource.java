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
import java.util.concurrent.atomic.AtomicReference;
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

  /**
   * The last search that was begun, however long an earlier one takes. Null when it has to be found
   * anew who matches.
   */
  private final AtomicReference<Search> last = new AtomicReference<>();

  private record Search(String text, CompletableFuture<Matching> found) {}

  /** Who matches, in order, and whether the filter could be asked about everyone. */
  private record Matching(List<UUID> players, boolean complete) {}

  private record Named(UUID id, String name) {}

  /**
   * One page without heads.
   *
   * @param silent the name of this server if someone is missing, as in {@link Page}
   */
  record Part(List<PickedPlayer> rows, int total, List<String> silent) {}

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
    Function<Matching, CompletableFuture<Page>> cut =
        found ->
            PlayerExecutor.readEach(
                    plugin,
                    online(found.players().stream().skip(offset).limit(limit)).toList(),
                    player -> row(player, server, heads.getHeadFor(player, format)),
                    player -> row(player, server, heads.getLastHeadOf(player)))
                .thenApply(rows -> new Page(rows, found.players().size(), silent(found, server)));
    var passes = passes();
    var known = last.get();
    var page =
        known == null
                || offset == 0
                || !Objects.equals(search, known.text())
                || known.found().isCompletedExceptionally()
            ? findAgain(known, search, passes).thenCompose(cut)
            : known
                .found()
                .thenCompose(cut)
                .thenCompose(
                    old ->
                        old.rows().isEmpty()
                            // Everyone on this page left since the list was made.
                            ? findAgain(known, search, passes).thenCompose(cut)
                            : CompletableFuture.completedFuture(old));
    return page.thenApply(Function.identity());
  }

  /**
   * The pages after this one use the result too, unless something newer has replaced {@code old}.
   */
  private CompletableFuture<Matching> findAgain(
      Search old, String search, Predicate<Player> passes) {
    var found = find(search, passes);
    last.compareAndSet(old, new Search(search, found));
    return found;
  }

  private Row row(Player player, String server, Optional<ItemStack> head) {
    var heads = plugin.getHeadCache();
    return head.map(
            item ->
                new Row(
                    picked(player, server),
                    () -> player.isOnline() && !heads.isVanished(player) ? item : null))
        .orElse(null);
  }

  /** As {@link #page}, for whoever needs no heads. */
  CompletionStage<Part> players(String search, int offset, int limit) {
    var heads = plugin.getHeadCache();
    var server = server();
    return find(search, passes())
        .thenApply(
            found -> {
              // Some may have left or vanished while others were asked.
              var all =
                  online(found.players().stream())
                      .filter(player -> !heads.isVanished(player))
                      .toList();
              var rows = all.stream().skip(offset).limit(limit);
              return new Part(
                  rows.map(player -> picked(player, server)).toList(),
                  all.size(),
                  silent(found, server));
            });
  }

  private static Stream<Player> online(Stream<UUID> players) {
    return players.map(Bukkit::getPlayer).filter(Objects::nonNull);
  }

  private static List<String> silent(Matching found, String server) {
    return found.complete() ? List.of() : List.of(server);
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
          return new Matching(players.map(Named::id).toList(), complete.get());
        });
  }

  @Override
  public CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player) {
    // Unless the click counts, the list may show someone who can no longer be picked.
    last.set(null);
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
    return found.thenApply(valid -> valid.stream().findFirst());
  }

  private static PickedPlayer picked(Player player, String server) {
    return new PickedPlayer(player.getUniqueId(), player.getName(), server);
  }

  /** What the proxy calls this server, or empty without one. */
  private String server() {
    return plugin.network().greeting(viewer.getUniqueId()).map(Message.Hello::server).orElse("");
  }
}

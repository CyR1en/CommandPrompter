package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.network.Network.Standing;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.preset.PlayerUiPrompt;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter.NetworkFilter;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter.PermissionFilter;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter.SelfFilter;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter.ServerFilter;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter.Where;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache.FilterPart;
import dev.cyr1en.promptpaper.screen.playerui.NetworkPlayerSource.Scope;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * The players that a PlayerUI prompt lists. When the menu opens, the filter and the command decide
 * whether they are those of this server or of the network.
 */
public final class PromptPlayerSource implements PlayerSource {

  private final CommandPrompter plugin;
  private final Player viewer;
  private final PlayerUiPrompt prompt;
  private final CommandOrigin origin;
  private final boolean typed;
  private final boolean mayListNetwork;

  /** Null until {@link #source()} is first asked for it, which is when the menu opens. */
  private PlayerSource source;

  /** There is no list, whatever is asked. */
  private record Refused(Component reason) implements PlayerSource {
    @Override
    public CompletionStage<Answer> page(String search, int offset, int limit) {
      return CompletableFuture.completedFuture(new NoPage(reason));
    }

    @Override
    public CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player) {
      return CompletableFuture.completedFuture(Optional.empty());
    }
  }

  /**
   * @param origin who wrote the command. One that belongs to the proxy lists the whole network,
   *     unless its filter says otherwise.
   * @param typed whether a player typed the tag. Such a tag cannot ask who holds a permission.
   * @param mayListNetwork whether the prompt may list other servers. If not, it lists this one, as
   *     long as its filter names no other.
   */
  public PromptPlayerSource(
      CommandPrompter plugin,
      Player viewer,
      PlayerUiPrompt prompt,
      CommandOrigin origin,
      boolean typed,
      boolean mayListNetwork) {
    this.plugin = plugin;
    this.viewer = viewer;
    this.prompt = prompt;
    this.origin = origin;
    this.typed = typed;
    this.mayListNetwork = mayListNetwork;
  }

  @Override
  public CompletionStage<Answer> page(String search, int offset, int limit) {
    return source().page(search, offset, limit);
  }

  @Override
  public CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player) {
    return source().confirm(player);
  }

  private PlayerSource source() {
    if (source == null) source = choose();
    return source;
  }

  private PlayerSource choose() {
    return switch (choose(plugin, viewer, prompt.filter(), origin, typed, mayListNetwork)) {
      case Here(var who) -> {
        warnOfMistakes(FilterPart::unfinishedServer);
        yield new LocalPlayerSource(plugin, viewer, who, typed);
      }
      case Scope scope -> {
        warnOfMistakes(FilterPart::unusable);
        yield new NetworkPlayerSource(plugin, viewer, scope, typed ? null : promptName());
      }
      case Refusal refusal ->
          new Refused(plugin.getConfigLoader().getI18n().get(refusal.message, viewer));
    };
  }

  /** What the console calls the prompt. */
  private String promptName() {
    return prompt.inline()
        ? "the tag <p:%s:%s>".formatted(prompt.filter(), prompt.promptText())
        : "the preset " + prompt.id();
  }

  /**
   * Tells the console about parts that this server cannot read: other servers list nobody for them.
   * In a list of this server they are skipped, which only matters if they were to name another.
   */
  private void warnOfMistakes(Predicate<FilterPart> mistake) {
    // A player can type any number of them.
    if (typed) return;
    var heads = plugin.getHeadCache();
    var mistakes =
        heads.readFilter(prompt.filter()).stream()
            .filter(mistake)
            .map(part -> "'" + part.text().strip() + "'")
            .collect(Collectors.joining(", "));
    if (mistakes.isEmpty()) return;
    heads.warnOnce(
        (prompt.inline() ? "" : prompt.id()) + " " + prompt.filter(),
        "The filter of "
            + promptName()
            + " has parts that this server cannot use: "
            + mistakes
            + ". Check the spelling, the ; at the end and that the plugin for it is installed");
  }

  /** Where to look for the players that a filter means. */
  sealed interface Choice permits Here, Scope, Refusal {}

  /**
   * On this server.
   *
   * @param who the filter without the parts that say where to look
   */
  record Here(String who) implements Choice {}

  /** Nowhere, for a reason. */
  enum Refusal implements Choice {
    ONLY_HERE("player_ui.only_here"),
    NO_PROXY("player_ui.no_proxy"),
    NO_PERMISSION("player_ui.no_permission"),
    PERMISSION_FILTER("player_ui.permission_filter"),
    TOO_LONG("player_ui.filter_too_long");

    private final String message;

    Refusal(String message) {
      this.message = message;
    }
  }

  /** Any thread may call this. The parameters are those of the constructor. */
  static Choice choose(
      CommandPrompter plugin,
      Player viewer,
      String filter,
      CommandOrigin origin,
      boolean typed,
      boolean mayListNetwork) {
    var parts = plugin.getHeadCache().readFilter(filter);
    var servers =
        parts.stream()
            .map(FilterPart::filter)
            .filter(ServerFilter.class::isInstance)
            .flatMap(part -> ((ServerFilter) part).servers().stream())
            .toList();
    boolean named = !servers.isEmpty();
    boolean asksNetwork = named || has(parts, NetworkFilter.class);
    boolean onlyHere =
        parts.stream().anyMatch(part -> part.filter() != null && part.filter().onlyHere());
    if (asksNetwork && onlyHere) return Refusal.ONLY_HERE;

    boolean alone = plugin.network().standing(viewer.getUniqueId()) == Standing.ABSENT;
    if (named && alone) return Refusal.NO_PROXY;
    if (named && !mayListNetwork) return Refusal.NO_PERMISSION;
    boolean wantsNetwork = asksNetwork || origin == CommandOrigin.PROXY && !onlyHere;
    if (!wantsNetwork || alone || !mayListNetwork) return new Here(who(parts, FilterPart::text));

    var asker = Viewer.of(viewer);
    var who =
        who(
            parts.stream().filter(part -> !(part.filter() instanceof SelfFilter)).toList(),
            part ->
                part.filter() == null ? part.text() : part.filter().elsewhere(part.text(), asker));
    if (typed && has(plugin.getHeadCache().readFilter(who), PermissionFilter.class)) {
      return Refusal.PERMISSION_FILTER;
    }
    if (who.length() > PlayerAnswers.LONGEST_WHO) return Refusal.TOO_LONG;
    return new Scope(servers, has(parts, SelfFilter.class), who);
  }

  private static boolean has(List<FilterPart> parts, Class<? extends CacheFilter> kind) {
    return parts.stream().map(FilterPart::filter).anyMatch(kind::isInstance);
  }

  /**
   * The filter without the parts that say where to look. The spaces keep the parts around a missing
   * one from being read as one.
   */
  private static String who(List<FilterPart> parts, Function<FilterPart, String> written) {
    return parts.stream()
        .filter(part -> !(part.filter() instanceof Where))
        .map(written)
        .collect(Collectors.joining(" "));
  }
}

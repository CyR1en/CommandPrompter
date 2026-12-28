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
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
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

  /** Null until the menu opens. */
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
    if (source == null) source = choose();
    return source.page(search, offset, limit);
  }

  @Override
  public CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player) {
    return source.confirm(player);
  }

  private PlayerSource choose() {
    var parts = plugin.getHeadCache().readFilter(prompt.filter());
    var servers =
        parts.stream()
            .map(FilterPart::filter)
            .filter(ServerFilter.class::isInstance)
            .flatMap(filter -> ((ServerFilter) filter).servers().stream())
            .toList();
    boolean named = !servers.isEmpty();
    boolean asksNetwork = named || has(parts, NetworkFilter.class);
    boolean onlyHere =
        parts.stream().anyMatch(part -> part.filter() != null && part.filter().onlyHere());
    if (asksNetwork && onlyHere) return refused("player_ui.only_here");

    boolean alone = plugin.network().standing(viewer.getUniqueId()) == Standing.ABSENT;
    if (named && alone) return refused("player_ui.no_proxy");
    if (named && !mayListNetwork) return refused("player_ui.no_permission");
    boolean wantsNetwork = asksNetwork || origin == CommandOrigin.PROXY && !onlyHere;
    boolean here = !wantsNetwork || alone || !mayListNetwork;
    if (!typed) warnOfMistakes(parts, here);
    if (here) {
      return new LocalPlayerSource(plugin, viewer, who(parts, FilterPart::text), typed);
    }

    var asker = Viewer.of(viewer);
    var who =
        who(
            parts.stream().filter(part -> !(part.filter() instanceof SelfFilter)).toList(),
            part ->
                part.filter() == null ? part.text() : part.filter().elsewhere(part.text(), asker));
    if (typed && has(plugin.getHeadCache().readFilter(who), PermissionFilter.class)) {
      return refused("player_ui.permission_filter");
    }
    if (who.length() > PlayerAnswers.LONGEST_WHO) return refused("player_ui.filter_too_long");
    return new NetworkPlayerSource(
        plugin,
        viewer,
        new NetworkPlayerSource.Scope(servers, has(parts, SelfFilter.class), who),
        typed ? null : promptName());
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
  private void warnOfMistakes(List<FilterPart> parts, boolean here) {
    var mistakes =
        parts.stream()
            .filter(part -> here ? part.unfinishedServer() : part.unusable())
            .map(part -> "'" + part.text().strip() + "'")
            .collect(Collectors.joining(", "));
    if (mistakes.isEmpty()) return;
    plugin
        .getHeadCache()
        .warnOnce(
            (prompt.inline() ? "" : prompt.id()) + " " + prompt.filter(),
            "The filter of "
                + promptName()
                + " has parts that this server cannot use: "
                + mistakes
                + ". Check the spelling, the ; at the end and that the plugin for it is installed");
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

  private PlayerSource refused(String reason) {
    return new Refused(plugin.getConfigLoader().getI18n().get(reason, viewer));
  }
}

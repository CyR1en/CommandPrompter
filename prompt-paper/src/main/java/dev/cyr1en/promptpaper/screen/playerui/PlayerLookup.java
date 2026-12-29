package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptnetwork.Message.Confirm;
import dev.cyr1en.promptnetwork.Message.ConfirmResult;
import dev.cyr1en.promptnetwork.Message.ListResult;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.Network.Standing;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.screen.playerui.NetworkPlayerSource.Scope;
import dev.cyr1en.promptpaper.screen.playerui.PromptPlayerSource.Here;
import dev.cyr1en.promptpaper.screen.playerui.PromptPlayerSource.Refusal;
import dev.cyr1en.promptui.api.PromptNetwork;
import dev.cyr1en.promptui.api.PromptNetworkException;
import dev.cyr1en.promptui.api.PromptNetworkException.Reason;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Answers other plugins with the players that a PlayerUI prompt would list for the same viewer in a
 * command of the proxy.
 */
public final class PlayerLookup implements PromptNetwork {
  private final CommandPrompter plugin;
  private final Set<CompletableFuture<?>> open = ConcurrentHashMap.newKeySet();

  public PlayerLookup(CommandPrompter plugin) {
    this.plugin = plugin;
  }

  /** Fails what is still open: the server drops the tasks of a disabled plugin without a word. */
  public void stop() {
    open.forEach(answer -> answer.completeExceptionally(noAnswer()));
  }

  @Override
  public boolean linked(Player viewer) {
    Objects.requireNonNull(viewer, "viewer must not be null");
    return plugin.network().linked(viewer);
  }

  private Standing standing(Player viewer) {
    return plugin.network().standing(viewer.getUniqueId());
  }

  @Override
  public CompletionStage<Page> players(Player viewer, Query query) {
    Objects.requireNonNull(viewer, "viewer must not be null");
    var filter = query.filter();
    for (var part : plugin.getHeadCache().readFilter(filter)) {
      if (part.filter() == null) throw unusable(filter, "'" + part.text() + "' is not a filter");
    }
    var search = query.search().isEmpty() ? null : query.search();
    int offset = query.offset();
    int limit = query.limit();
    return switch (PromptPlayerSource.choose(
        plugin, viewer, filter, CommandOrigin.PROXY, false, true)) {
      case Here(var who) -> {
        // The proxy would refuse it, and an author may only have tried it without one.
        if (who.length() > PlayerAnswers.LONGEST_WHO) throw tooLong(filter);
        yield onViewer(
            viewer,
            () ->
                new LocalPlayerSource(plugin, viewer, who, false)
                    .players(search, offset, limit)
                    .thenApply(PlayerLookup::page));
      }
      case Scope scope ->
          onViewer(
              viewer,
              () ->
                  NetworkPlayerSource.list(
                          plugin, viewer, scope, search, offset, limit, offset == 0)
                      .thenApply(reply -> page(reply.orElseThrow(PlayerLookup::noAnswer))));
      case Refusal refusal ->
          switch (refusal) {
            case ONLY_HERE ->
                throw unusable(
                    filter, "it asks for other servers and for something only known here");
            case TOO_LONG -> throw tooLong(filter);
            case NO_PROXY ->
                onViewer(
                    viewer,
                    () ->
                        CompletableFuture.failedFuture(
                            new PromptNetworkException(
                                Reason.NO_PROXY,
                                "The filter '"
                                    + filter
                                    + "' names a server, but there is no proxy")));
            case NO_PERMISSION, PERMISSION_FILTER ->
                throw new IllegalStateException(refusal + " is only for typed tags");
          };
    };
  }

  private static IllegalArgumentException unusable(String filter, String why) {
    return new IllegalArgumentException("The filter '" + filter + "' cannot work: " + why);
  }

  private static IllegalArgumentException tooLong(String filter) {
    return unusable(filter, "it is too long");
  }

  private static Page page(LocalPlayerSource.Part<PickedPlayer> here) {
    var players = here.rows().stream().map(PlayerLookup::networkPlayer).toList();
    return new Page(players, here.total(), here.silent());
  }

  private static Page page(ListResult result) {
    if (result.unknownServer() != null) {
      throw new PromptNetworkException(
          Reason.UNKNOWN_SERVER,
          "'" + result.unknownServer() + "' is neither a server nor a group that the viewer knows");
    }
    var players =
        result.rows().stream()
            .map(row -> new NetworkPlayer(row.id(), row.name(), row.server()))
            .toList();
    return new Page(players, result.total(), result.silent());
  }

  private static NetworkPlayer networkPlayer(PickedPlayer player) {
    return new NetworkPlayer(player.id(), player.name(), player.server());
  }

  @Override
  public CompletionStage<Optional<NetworkPlayer>> find(Player viewer, String nameOrId) {
    Objects.requireNonNull(viewer, "viewer must not be null");
    Objects.requireNonNull(nameOrId, "nameOrId must not be null");
    return onViewer(
        viewer,
        () ->
            standing(viewer) == Standing.ABSENT
                ? here(viewer, nameOrId)
                : anywhere(viewer, nameOrId));
  }

  private CompletionStage<Optional<NetworkPlayer>> here(Player viewer, String nameOrId) {
    var player = online(nameOrId);
    if (player == null) return CompletableFuture.completedFuture(Optional.empty());
    return new LocalPlayerSource(plugin, viewer, null, false)
        .confirm(new PickedPlayer(player.getUniqueId(), player.getName(), ""))
        .thenApply(found -> found.map(PlayerLookup::networkPlayer));
  }

  private static Player online(String nameOrId) {
    try {
      return Bukkit.getPlayer(UUID.fromString(nameOrId));
    } catch (IllegalArgumentException e) {
      return Bukkit.getPlayerExact(nameOrId);
    }
  }

  private CompletionStage<Optional<NetworkPlayer>> anywhere(Player viewer, String nameOrId) {
    return plugin
        .network()
        .ask(
            viewer,
            Network.REPLY,
            ConfirmResult.class,
            request -> new Confirm(request, nameOrId, List.of(), ""))
        .thenApply(
            reply -> {
              var result = reply.orElseThrow(PlayerLookup::noAnswer);
              if (result.silent()) throw noAnswer();
              return Optional.ofNullable(result.found())
                  .map(found -> new NetworkPlayer(found.id(), found.name(), found.server()));
            });
  }

  private static PromptNetworkException noAnswer() {
    return new PromptNetworkException(
        Reason.NO_ANSWER,
        "There was no answer in time, or the viewer has left, or CommandPrompter is disabled");
  }

  private static PromptNetworkException explained(Throwable failure) {
    return failure instanceof PromptNetworkException known
        ? known
        : new PromptNetworkException(Reason.FAILED, "Could not look for players", failure);
  }

  /**
   * Asks on the viewer's scheduler, where every answer arrives too.
   *
   * @return a stage that fails with a {@link PromptNetworkException} itself, not with a wrapper
   *     around it
   */
  private <T> CompletionStage<T> onViewer(Player viewer, Supplier<CompletionStage<T>> question) {
    var answer = new CompletableFuture<T>();
    open.add(answer);
    answer.whenComplete((value, failure) -> open.remove(answer));
    var onViewer = PlayerExecutor.forPlayer(plugin, viewer);
    Runnable gone = () -> answer.completeExceptionally(noAnswer());
    onViewer.execute(
        () ->
            CompletableFuture.completedFuture(viewer)
                .thenCompose(
                    asker -> {
                      // A disabled plugin has no hooks that know who is vanished.
                      if (!plugin.isEnabled() || !asker.isOnline()) throw noAnswer();
                      return question.get();
                    })
                .whenComplete(
                    (value, failure) ->
                        onViewer.execute(
                            () -> {
                              if (failure == null) answer.complete(value);
                              else answer.completeExceptionally(explained(failure.getCause()));
                            },
                            gone)),
        gone);
    return answer;
  }
}

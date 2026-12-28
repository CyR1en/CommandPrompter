package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptnetwork.Message.Confirm;
import dev.cyr1en.promptnetwork.Message.ConfirmResult;
import dev.cyr1en.promptnetwork.Message.ListPlayers;
import dev.cyr1en.promptnetwork.Message.ListResult;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.network.RemoteText;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.ComponentUtil;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** The players of every server behind the proxy, or of some of them. The proxy makes the pages. */
final class NetworkPlayerSource implements PlayerSource {
  private final CommandPrompter plugin;
  private final Player viewer;
  private final Scope scope;
  private final String prompt;

  /**
   * Whether the next list has to be made from new answers: for a new menu, and from the moment a
   * click is checked. A refused click means that the list is wrong, and the menu asks for the next
   * one without waiting for a late check.
   */
  private boolean fresh = true;

  /**
   * What the proxy is asked for.
   *
   * @param servers names of servers or groups, or none for the whole network
   * @param withoutViewer whether the viewer is left out
   * @param who the part of the filter that each server checks for its own players
   */
  record Scope(List<String> servers, boolean withoutViewer, String who)
      implements PromptPlayerSource.Choice {}

  /**
   * @param prompt what the console calls the prompt with this filter, or null for a typed tag. A
   *     player could fill the log with those, and is told what is wrong anyway.
   */
  NetworkPlayerSource(CommandPrompter plugin, Player viewer, Scope scope, String prompt) {
    this.plugin = plugin;
    this.viewer = viewer;
    this.scope = scope;
    this.prompt = prompt;
  }

  @Override
  public CompletionStage<Answer> page(String search, int offset, int limit) {
    boolean asksAgain = fresh;
    return list(plugin, viewer, scope, search, offset, limit, asksAgain)
        .thenApply(
            reply -> {
              if (reply.isEmpty()) return noPage("player_ui.no_answer");
              if (asksAgain) fresh = false;
              return answer(reply.get());
            });
  }

  /**
   * Asks the proxy for a part of a list.
   *
   * @param search what the viewer searches for, or null
   * @param fresh whether the servers have to check the filter again
   * @return empty if the proxy does not answer
   */
  static CompletableFuture<Optional<ListResult>> list(
      CommandPrompter plugin,
      Player viewer,
      Scope scope,
      String search,
      int offset,
      int limit,
      boolean fresh) {
    return plugin
        .network()
        .ask(
            viewer,
            Network.REPLY,
            ListResult.class,
            request ->
                new ListPlayers(
                    request,
                    search == null ? "" : search,
                    offset,
                    limit,
                    scope.withoutViewer(),
                    fresh,
                    scope.servers(),
                    scope.who()));
  }

  private Answer answer(ListResult result) {
    var unknown = result.unknownServer();
    if (unknown == null) {
      var rows = result.rows().stream().map(this::row).toList();
      return new Page(rows, result.total(), result.silent());
    }
    if (prompt != null) {
      plugin
          .getHeadCache()
          .warnOnce(
              prompt + " " + unknown,
              "The filter of "
                  + prompt
                  + " names '"
                  + unknown
                  + "', which is neither a server nor a group that "
                  + viewer.getName()
                  + " may know about");
    }
    return noPage(
        "player_ui.unknown_server",
        Placeholder.of("server", MiniMessage.miniMessage().escapeTags(unknown)));
  }

  private NoPage noPage(String reason, Placeholder... values) {
    return new NoPage(plugin.getConfigLoader().getI18n().get(reason, viewer, values));
  }

  private Row row(ListResult.Row row) {
    return new Row(new PickedPlayer(row.id(), row.name(), row.server()), () -> head(row));
  }

  private ItemStack head(ListResult.Row row) {
    var name =
        RemoteText.format(row.label(), row.name())
            .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    var head = plugin.getHeadCache().remoteHead(row.id(), row.name(), row.skin(), name);
    var line = plugin.getConfigLoader().getPromptConfig().serverLine();
    if (line != null && !line.isBlank()) head.lore(List.of(serverLine(line, row.server())));
    return head;
  }

  /** The configured line with the server's name in it, which stays plain text. */
  private Component serverLine(String line, String server) {
    var parser =
        MiniMessage.builder()
            .editTags(
                tags -> tags.tag("server_name", Tag.selfClosingInserting(Component.text(server))))
            .build();
    var expanded = PapiTextUtil.expandForPlayer(plugin, viewer, line);
    return ComponentUtil.mini("<!italic>" + expanded.replace("%server%", "<server_name>"), parser);
  }

  @Override
  public CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player) {
    fresh = true;
    return plugin
        .network()
        .ask(
            viewer,
            Network.REPLY,
            ConfirmResult.class,
            request -> new Confirm(request, player.id().toString(), scope.servers(), scope.who()))
        .thenApply(
            reply -> {
              var result = reply.filter(answer -> !answer.silent());
              if (result.isEmpty()) throw new CompletionException(new TimeoutException());
              return result
                  .map(ConfirmResult::found)
                  .map(found -> new PickedPlayer(found.id(), found.name(), found.server()));
            });
  }
}

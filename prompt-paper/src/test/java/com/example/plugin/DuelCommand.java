package com.example.plugin;

import dev.cyr1en.promptui.api.PromptNetwork;
import dev.cyr1en.promptui.api.PromptNetwork.NetworkPlayer;
import dev.cyr1en.promptui.api.PromptNetwork.Query;
import dev.cyr1en.promptui.api.PromptNetworkException;
import java.util.stream.Collectors;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** /duel lists who can be challenged, /duel Bob says where Bob is. */
public final class DuelCommand implements CommandExecutor {
  private final PromptNetwork network;

  /** Create it with {@code new DuelCommand(api.network())}. */
  public DuelCommand(PromptNetwork network) {
    this.network = network;
  }

  @Override
  public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
    if (!(sender instanceof Player player)) return false;
    if (args.length == 0) list(player);
    else locate(player, args[0]);
    return true;
  }

  private void list(Player player) {
    // Everyone on the network who may join duels, without the player who asks.
    var firstPage = new Query("", "permduels.join;s", 0, Query.MAX_LIMIT);
    network
        .players(player, firstPage)
        .whenComplete(
            (page, failure) -> {
              if (failure != null) {
                explain(player, failure);
                return;
              }
              var names =
                  page.players().stream()
                      .map(NetworkPlayer::name)
                      .collect(Collectors.joining(", "));
              player.sendMessage(page.total() + " can duel: " + names);
            });
  }

  private void locate(Player player, String name) {
    network
        .find(player, name)
        .whenComplete(
            (found, failure) -> {
              if (failure != null) explain(player, failure);
              else if (found.isEmpty()) player.sendMessage(name + " is not online.");
              else if (found.get().server().isEmpty()) player.sendMessage(name + " is here.");
              else player.sendMessage(name + " is on " + found.get().server() + ".");
            });
  }

  private static void explain(Player player, Throwable failure) {
    if (failure instanceof PromptNetworkException e) {
      player.sendMessage(
          switch (e.reason()) {
            case NO_ANSWER -> "The network did not answer. Try again.";
            case NO_PROXY -> "This only works on a network.";
            case UNKNOWN_SERVER -> "That server does not exist.";
            default -> "That did not work.";
          });
    } else {
      player.sendMessage("That did not work.");
    }
  }
}

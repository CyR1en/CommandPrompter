package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import org.bukkit.inventory.ItemStack;

/**
 * Where the players in one {@link PlayerUIScreen} come from. A source belongs to one viewer and one
 * filter.
 *
 * <p>The screen asks on the viewer's scheduler. An answer that is already there is used at once.
 * Any other may arrive on any thread. The screen drops it when it comes after {@link
 * Network#REPLY}, after a newer question, or after the menu closed.
 */
public interface PlayerSource {

  /**
   * Asks for a part of the list. A source that is asked for a part past the end answers with no
   * rows and the right total.
   *
   * <p>The list may be as old as the last request for its first part, so that nobody is left out or
   * shown twice while the viewer turns the pages.
   *
   * @param search what the viewer searches for, or null
   * @param offset how many matching players to leave out
   * @param limit how many rows the menu has room for
   */
  CompletionStage<Answer> page(String search, int offset, int limit);

  /**
   * Checks a click: the list may be old by the time a player is picked from it.
   *
   * @return the player as they are now, or empty if they may no longer be picked. It fails with a
   *     {@link TimeoutException} if nobody could tell in time.
   */
  CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player);

  /** What a source says when asked for a page. */
  sealed interface Answer permits Page, NoPage {}

  /**
   * One page.
   *
   * @param total how many players match on all pages
   * @param silentServers the servers that did not say in time who of their players matches. Whoever
   *     they did not answer for is missing. This server has an empty name without a proxy.
   */
  record Page(List<Row> rows, int total, List<String> silentServers) implements Answer {
    public Page {
      rows = List.copyOf(rows);
      silentServers = List.copyOf(silentServers);
    }
  }

  /** There is no list, for a reason that the viewer is told. */
  record NoPage(Component reason) implements Answer {
    public NoPage {
      Objects.requireNonNull(reason, "reason must not be null");
    }
  }

  /**
   * One player.
   *
   * @param head makes the item, once the row is shown. It returns null if the player has gone or
   *     vanished since.
   */
  record Row(PickedPlayer player, Supplier<ItemStack> head) {}
}

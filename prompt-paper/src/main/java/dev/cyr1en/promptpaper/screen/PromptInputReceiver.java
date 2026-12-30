package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptpaper.listener.PromptInputListener;
import io.papermc.paper.math.BlockPosition;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

/**
 * A prompt screen that takes its player's input from server events. {@link PromptInputListener}
 * calls it on the player's scheduler, except for {@link #onChat}. Each method does nothing unless
 * the screen uses that input.
 */
public interface PromptInputReceiver {

  /**
   * Takes a sign change the player sent.
   *
   * @param position the position of the edited sign
   * @param lines the lines the player submitted
   * @return whether the change answers this prompt; the event is then cancelled
   */
  default boolean onSignChange(BlockPosition position, List<Component> lines) {
    return false;
  }

  /** The player died or changed worlds, so the server drops the change of a sign opened before. */
  default void onSignUnreachable() {}

  /** Takes a click made while this prompt's inventory is on screen, in either inventory. */
  default void onInventoryClick(InventoryClickEvent event) {}

  /** Takes a drag made while this prompt's inventory is on screen, in either inventory. */
  default void onInventoryDrag(InventoryDragEvent event) {}

  /** Takes the close of this prompt's inventory. */
  default void onInventoryClose(InventoryCloseEvent event) {}

  /**
   * The server sent a screen-clearing event (such as closing or opening an inventory, death, or a
   * world change) that dismisses a Paper dialog on the client without firing its button callbacks.
   *
   * @param reason cancellation reason to record
   * @param cancelPending when {@code true} (for example, player death), also cancel a dialog whose
   *     deferred open has not yet shown on the client; when {@code false}, ignore pending opens so
   *     closing a previous menu before showing the dialog does not self-cancel
   */
  default void onDialogDismissed(CancelReason reason, boolean cancelPending) {}

  /**
   * Takes a chat message the player sent. Paper fires chat events on a thread of their own, so this
   * can run at the same time as every other method.
   *
   * @param message the message the player typed
   * @return whether the prompt was waiting for this message; the event is then cancelled
   */
  default boolean onChat(Component message) {
    return false;
  }
}

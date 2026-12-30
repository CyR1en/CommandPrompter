package dev.cyr1en.promptpaper.listener;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptpaper.screen.PromptInputReceiver;
import dev.cyr1en.promptpaper.screen.PromptInventoryHolder;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import io.papermc.paper.event.packet.UncheckedSignChangeEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.inventory.Inventory;

/**
 * Passes server events that carry prompt input to the prompt screen they are for. It is registered
 * once and holds no state of its own.
 *
 * <p>An inventory event goes to the screen that owns the inventory, so a prompt that is still on
 * screen after its session has ended keeps its items. Every other event goes to the player's active
 * screen.
 */
public class PromptInputListener implements Listener {

  private final ScreenManager screenManager;

  public PromptInputListener(ScreenManager screenManager) {
    this.screenManager = screenManager;
  }

  /**
   * Runs first, so that the prompt gets its answer whatever other plugins do, and a listener that
   * ignores cancelled events never sees the text of an open prompt.
   */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onSignChange(UncheckedSignChangeEvent event) {
    var receiver = screenManager.getInputReceiver(event.getPlayer());
    if (receiver != null && receiver.onSignChange(event.getEditedBlockPosition(), event.lines())) {
      event.setCancelled(true);
    }
  }

  /**
   * Runs first, so that no other plugin sees what the player typed for the prompt. This is not the
   * player's thread. The lookup reads a concurrent map, and the screen claims the message
   * atomically.
   */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onChat(AsyncChatEvent event) {
    var receiver = screenManager.getInputReceiver(event.getPlayer());
    if (receiver != null && receiver.onChat(event.message())) event.setCancelled(true);
  }

  /** The server drops the sign changes of a dead player and clears any open or pending dialog. */
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onDeath(PlayerDeathEvent event) {
    screenInterrupted(event.getPlayer(), true);
  }

  /** The server drops a sign change and clears any open client dialog on a world change. */
  @EventHandler(priority = EventPriority.MONITOR)
  public void onWorldChange(PlayerChangedWorldEvent event) {
    screenInterrupted(event.getPlayer(), false);
  }

  private void screenInterrupted(Player player, boolean cancelPendingDialog) {
    PromptInputReceiver receiver = screenManager.getInputReceiver(player);
    if (receiver != null) {
      receiver.onSignUnreachable();
      receiver.onDialogDismissed(CancelReason.GUI_EXIT, cancelPendingDialog);
    }
  }

  /**
   * Opening an inventory sends a screen packet that replaces an active Paper dialog on the client
   * without firing its button callbacks.
   */
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onInventoryOpen(InventoryOpenEvent event) {
    if (event.getPlayer() instanceof Player player) {
      var receiver = screenManager.getInputReceiver(player);
      if (receiver != null) receiver.onDialogDismissed(CancelReason.GUI_EXIT, false);
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
  public void onInventoryClick(InventoryClickEvent event) {
    var screen = screenOf(event.getInventory());
    if (screen != null) screen.onInventoryClick(event);
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
  public void onInventoryDrag(InventoryDragEvent event) {
    var screen = screenOf(event.getInventory());
    if (screen != null) screen.onInventoryDrag(event);
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onInventoryClose(InventoryCloseEvent event) {
    var screen = screenOf(event.getInventory());
    if (screen != null) screen.onInventoryClose(event);
    if (event.getPlayer() instanceof Player player) {
      var receiver = screenManager.getInputReceiver(player);
      if (receiver != null && receiver != screen) {
        receiver.onDialogDismissed(dismissReason(event.getReason()), false);
      }
    }
  }

  private static CancelReason dismissReason(InventoryCloseEvent.Reason reason) {
    return reason == InventoryCloseEvent.Reason.DISCONNECT
        ? CancelReason.MANUAL
        : CancelReason.GUI_EXIT;
  }

  /**
   * Asks for the holder without a snapshot. {@code getHolder()} copies the block state of a chest,
   * and this runs for the inventory events of every player. A block's or an entity's inventory has
   * a location and is never a prompt. On Folia only the region that owns the block may ask for its
   * holder, and a player can close a chest after a teleport to another region.
   */
  private static PromptInputReceiver screenOf(Inventory inventory) {
    if (inventory == null || inventory.getLocation() != null) return null;
    return inventory.getHolder(false) instanceof PromptInventoryHolder holder
        ? holder.getScreen()
        : null;
  }
}

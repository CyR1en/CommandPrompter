package dev.cyr1en.promptui.gui;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

/**
 * Central event handler for all GUI lifecycle events.
 *
 * <p>A single instance is created per plugin and registered as a Bukkit {@link Listener}. All
 * {@link Gui} instances are tracked and their callbacks are invoked through this listener.
 */
public final class GuiListener implements Listener {

  private final Map<HumanEntity, PlayerDeathEvent> pendingDeaths = new ConcurrentHashMap<>();

  /** Creates and registers this listener with the Bukkit plugin manager. */
  public GuiListener(@NotNull JavaPlugin plugin) {
    plugin.getServer().getPluginManager().registerEvents(this, plugin);
  }

  /**
   * Tracks the GUI when a player opens its inventory. An inventory that is not registered is
   * registered here when its holder is a {@link Gui}, so a GUI that other code opens directly still
   * receives its events and still blocks item transfers. No other handler of this listener asks an
   * inventory for its holder.
   *
   * <p>The inventory is registered and its viewer marked under the GUI's lock, whether or not the
   * lookup found it. On Folia the last viewer can close in another region after the lookup, and
   * that close removes the entry.
   *
   * <p>Runs at {@link EventPriority#MONITOR} so an open that a handler of a lower priority cancels
   * registers neither an inventory nor a viewer. A cancelled open fires no close event, so neither
   * would be released. A {@code MONITOR} handler that cancels after this one still leaves both.
   */
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onInventoryOpen(@NotNull InventoryOpenEvent event) {
    if (event.isCancelled()) return;
    Inventory inventory = event.getInventory();
    Gui gui = Gui.getGui(inventory);
    if (gui == null && inventory.getHolder() instanceof Gui held) {
      gui = held;
    }
    if (gui == null) return;
    HumanEntity player = event.getPlayer();
    synchronized (gui) {
      Gui.addInventory(inventory, gui);
      gui.markViewer(player);
    }
  }

  /**
   * Routes click events to the appropriate GUI callbacks (global, top/bottom, outside) and
   * dispatches to the component for pane-level handling.
   */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onInventoryClick(@NotNull InventoryClickEvent event) {
    Gui gui = Gui.getGui(event.getInventory());
    if (gui == null) return;

    var click = event.getClick();
    boolean readOnlyPlayerInventory = !gui.isPlayerInventoryUsed();
    boolean protectedTransfer =
        (click == ClickType.SWAP_OFFHAND
                && (readOnlyPlayerInventory
                    || gui.getHumanEntityCache().contains(event.getWhoClicked())))
            || (readOnlyPlayerInventory
                && (click == ClickType.NUMBER_KEY
                    || event.getAction() == InventoryAction.COLLECT_TO_CURSOR
                    || event.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY));
    gui.callOnGlobalClick(event);

    InventoryView view = event.getView();
    Inventory top = view.getTopInventory();
    Inventory clicked = event.getClickedInventory();

    if (clicked == null) {
      gui.callOnOutsideClick(event);
      return;
    }

    if (clicked.equals(top)) {
      gui.callOnTopClick(event);
    } else {
      gui.callOnBottomClick(event);
      if (!gui.isPlayerInventoryUsed()) {
        event.setCancelled(true);
      }
    }

    boolean consumed = gui.click(event);
    if (consumed || protectedTransfer) {
      event.setCancelled(true);
    }
  }

  /**
   * Routes drag events to the appropriate GUI callbacks and cancels drags that touch the top
   * inventory.
   */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onInventoryDrag(@NotNull InventoryDragEvent event) {
    Gui gui = Gui.getGui(event.getInventory());
    if (gui == null) return;

    gui.callOnGlobalDrag(event);

    InventoryView view = event.getView();
    Inventory top = view.getTopInventory();

    boolean touchesTop = event.getRawSlots().stream().anyMatch(s -> s < top.getSize());
    boolean touchesBottom = event.getRawSlots().stream().anyMatch(s -> s >= top.getSize());

    if (touchesTop) {
      gui.callOnTopDrag(event);
    }
    if (touchesBottom) {
      gui.callOnBottomDrag(event);
    }

    // Cancel drag on top inventory to prevent item movement
    if (touchesTop || (touchesBottom && !gui.isPlayerInventoryUsed())) {
      event.setCancelled(true);
    }
  }

  /** Fires the close callback, unregisters the GUI, and restores the player's cached inventory. */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onInventoryClose(@NotNull InventoryCloseEvent event) {
    HumanEntity player = event.getPlayer();
    var death = pendingDeaths.remove(player);
    Gui gui = Gui.getGui(event.getInventory());
    if (gui == null) return;

    gui.removeViewer(player);
    var cache = gui.getHumanEntityCache();
    if (event.getReason() == InventoryCloseEvent.Reason.DEATH
        && death != null
        && !death.isCancelled()
        && !death.getKeepInventory()) {
      cache.dropAndForget(player);
    } else {
      cache.restoreAndForget(player);
    }
    Gui.removeInventoryIfUnused(gui);

    try {
      gui.callOnClose(event);
    } finally {
      // Close callbacks are user code and may open the next prompt. The
      // registry/cache cleanup deliberately happens before the callback,
      // while this finally block makes the cleanup idempotent if the
      // callback throws or a second close event is emitted.
      if (!gui.isViewer(player)) {
        gui.removeViewer(player);
        gui.getHumanEntityCache().restoreAndForget(player);
        Gui.removeInventoryIfUnused(gui);
      }
    }
  }

  /** Remembers the death event until Paper closes the GUI and commits to the death. */
  @EventHandler(priority = EventPriority.MONITOR)
  public void onPlayerDeath(@NotNull PlayerDeathEvent event) {
    var player = event.getEntity();
    for (Gui gui : Gui.getActiveGuis()) {
      if (gui.getHumanEntityCache().contains(player)) {
        pendingDeaths.put(player, event);
        return;
      }
    }
  }

  /**
   * Intercepts item pickups for players with an open GUI, adding the item to the cache instead of
   * the player's inventory.
   */
  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onEntityPickupItem(@NotNull EntityPickupItemEvent event) {
    if (!(event.getEntity() instanceof HumanEntity player)) return;
    for (Gui gui : Gui.getActiveGuis()) {
      if (gui.isViewer(player) && gui.getHumanEntityCache().contains(player)) {
        boolean stored = gui.getHumanEntityCache().add(player, event.getItem().getItemStack());
        if (stored) {
          event.getItem().remove();
        }
        // A full snapshot is still protected: cancelling without
        // removing leaves the world item untouched for a later,
        // non-temporary pickup instead of allowing it into the
        // transient inventory.
        event.setCancelled(true);
        break;
      }
    }
  }

  /** Closes all active GUIs. Called on plugin disable. */
  public void closeAll() {
    Set<Gui> guis = new HashSet<>(Gui.getGuis());
    guis.addAll(Gui.getActiveGuis());
    // On a live Folia plugin disable, a platform inventory may belong to another region.
    // Use only our own tracking there. Normal server shutdown owns all players.
    boolean ownsAll = Bukkit.getOnlinePlayers().stream().allMatch(Bukkit::isOwnedByCurrentRegion);
    for (Gui gui : guis) {
      Set<HumanEntity> viewers = new HashSet<>(gui.getViewers());
      if (ownsAll) {
        var inventory = gui.getInventory();
        if (inventory != null) viewers.addAll(inventory.getViewers());
      }
      for (HumanEntity viewer : viewers) {
        if (!Bukkit.isOwnedByCurrentRegion(viewer)) continue;
        try {
          viewer.closeInventory();
        } finally {
          gui.removeViewer(viewer);
          gui.getHumanEntityCache().restoreAndForget(viewer);
        }
      }
      // A close event is not guaranteed during plugin shutdown. Restore
      // any cached entity not present in the platform viewer list too.
      var cache = gui.getHumanEntityCache();
      for (var cached : cache.getCachedEntities()) {
        if (Bukkit.isOwnedByCurrentRegion(cached)) cache.restoreAndForget(cached);
      }
      Gui.removeInventories(gui);
      gui.removeViewerAll();
    }
    pendingDeaths.clear();
    Gui.clearRegistry();
  }
}

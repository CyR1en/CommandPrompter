package dev.cyr1en.promptpaper.screen.confirmation;

import dev.cyr1en.promptcore.CancelReason;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.Objects;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.Plugin;

/**
 * Hardened 27-slot chest GUI implementation of {@link ConfirmationView}.
 *
 * <p>Slots layout by default:
 *
 * <ul>
 *   <li>Slot 11: Confirm button
 *   <li>Slot 13: Info item
 *   <li>Slot 15: Decline button
 *   <li>All other slots: Gray glass filler
 * </ul>
 *
 * <p>Cancels all top and bottom inventory interactions at {@link EventPriority#HIGHEST}. All
 * inventory operations run on the player's entity scheduler. Emits {@link
 * ConfirmationOutcome#Declined} on player ESC/close, {@link ConfirmationOutcome#Cancelled} when the
 * server closes the GUI for another reason, and nothing on programmatic close.
 */
public class ConfirmationGuiView implements ConfirmationView, Listener {

  private final Plugin plugin;
  private final Player player;
  private final ConfirmationGuiConfig config;

  private Consumer<ConfirmationOutcome> callback;
  private Consumer<Throwable> failureCallback;

  private ConfirmationGuiHolder holder;
  private Inventory inventory;

  private boolean open;
  private boolean closeScheduled;
  private boolean listenerRegistered;

  public ConfirmationGuiView(Plugin plugin, Player player) {
    this(plugin, player, ConfirmationGuiConfig.builder().build());
  }

  public ConfirmationGuiView(Plugin plugin, Player player, Component title, Component infoMessage) {
    this(plugin, player, ConfirmationGuiConfig.createDefault(title, infoMessage));
  }

  public ConfirmationGuiView(Plugin plugin, Player player, ConfirmationGuiConfig config) {
    this.plugin = Objects.requireNonNull(plugin, "plugin must not be null");
    this.player = Objects.requireNonNull(player, "player must not be null");
    this.config = Objects.requireNonNull(config, "config must not be null");
  }

  @Override
  public synchronized void open(Consumer<ConfirmationOutcome> callback) {
    if (open || closeScheduled) return;
    this.callback = Objects.requireNonNull(callback, "callback must not be null");

    try {
      this.holder = new ConfirmationGuiHolder(this);
      var title = config.title() != null ? config.title() : Component.empty();
      try {
        this.inventory = Bukkit.createInventory(holder, config.size(), title);
      } catch (Throwable t) {
        var legacyTitle =
            net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                .serialize(title);
        this.inventory = Bukkit.createInventory(holder, config.size(), legacyTitle);
      }
      holder.setInventory(inventory);

      // Populate slots
      for (int i = 0; i < config.size(); i++) {
        if (i == config.confirmSlot()) {
          inventory.setItem(i, config.confirmItem());
        } else if (i == config.infoSlot()) {
          inventory.setItem(i, config.infoItem());
        } else if (i == config.declineSlot()) {
          inventory.setItem(i, config.declineItem());
        } else {
          inventory.setItem(i, config.fillerItem());
        }
      }

      registerListener();
      this.open = true;

      // Open inventory on player entity scheduler
      player
          .getScheduler()
          .run(
              plugin,
              task -> {
                Throwable failure = null;
                synchronized (this) {
                  if (!open) return;
                  try {
                    // Paper returns null when another plugin cancels the open.
                    var opened = player.openInventory(inventory);
                    if (opened == null || !inventory.equals(opened.getTopInventory())) {
                      failure = new IllegalStateException("Inventory opening was cancelled");
                    }
                  } catch (Throwable t) {
                    failure = t;
                  }
                }
                if (failure != null) failDeferredOpen(failure);
              },
              () ->
                  failDeferredOpen(
                      new IllegalStateException(
                          "Entity scheduler retired before the confirmation GUI could be opened")));

    } catch (Throwable t) {
      this.open = false;
      unregisterListener();
      if (failureCallback != null) {
        failureCallback.accept(t);
      } else if (t instanceof RuntimeException re) {
        throw re;
      } else {
        throw new RuntimeException(t);
      }
    }
  }

  /** Reports a failed deferred open so the coordinator can fall back to the next view. */
  private void failDeferredOpen(Throwable failure) {
    Consumer<Throwable> failureCb;
    synchronized (this) {
      if (!open) return;
      this.open = false;
      this.callback = null;
      unregisterListener();
      failureCb = this.failureCallback;
    }
    if (failureCb != null) failureCb.accept(failure);
  }

  @Override
  public synchronized void close() {
    this.callback = null;
    finishOnNextTick(null);
  }

  @Override
  public synchronized boolean isOpen() {
    return open;
  }

  @Override
  public synchronized void onOpenFailure(Consumer<Throwable> failureCallback) {
    this.failureCallback = failureCallback;
  }

  private synchronized void finishOnNextTick(ConfirmationOutcome outcome) {
    if (!open) return;
    open = false;
    closeScheduled = true;

    ScheduledTask task;
    try {
      task =
          player
              .getScheduler()
              .runDelayed(plugin, scheduled -> finishNow(outcome), this::clearPendingClose, 1L);
    } catch (Throwable refused) {
      // A disabled plugin cannot schedule (plugin disable tears screens down this way). Close now:
      // once Bukkit unregisters this view's listener nothing guards the inventory any more.
      finishNow(outcome);
      return;
    }
    if (task == null) {
      clearPendingClose();
    }
  }

  private void finishNow(ConfirmationOutcome outcome) {
    Consumer<ConfirmationOutcome> cb;
    synchronized (this) {
      try {
        if (isMatchingInventory(player.getOpenInventory(), null, player)) {
          player.closeInventory();
        }
        cb = callback;
      } finally {
        clearPendingClose();
      }
    }
    if (cb != null && outcome != null) cb.accept(outcome);
  }

  private synchronized void clearPendingClose() {
    closeScheduled = false;
    callback = null;
    unregisterListener();
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
  public void onInventoryClick(InventoryClickEvent event) {
    if (!isMatchingInventory(event.getView(), event.getInventory(), event.getWhoClicked())) return;

    // interactions
    event.setCancelled(true);
    event.setResult(org.bukkit.event.Event.Result.DENY);

    if (!open) return;

    var clicked = event.getClickedInventory();
    if (clicked == null || !clicked.equals(event.getView().getTopInventory())) {
      return;
    }

    int slot = event.getSlot();
    if (event.getClick() == ClickType.LEFT || event.getClick() == ClickType.RIGHT) {
      if (slot == config.confirmSlot()) {
        finishOnNextTick(ConfirmationOutcome.confirmed());
      } else if (slot == config.declineSlot()) {
        finishOnNextTick(ConfirmationOutcome.declined());
      }
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
  public void onInventoryDrag(InventoryDragEvent event) {
    if (!isMatchingInventory(event.getView(), event.getInventory(), event.getWhoClicked())) return;

    event.setCancelled(true);
    event.setResult(org.bukkit.event.Event.Result.DENY);
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onInventoryClose(InventoryCloseEvent event) {
    if (!isMatchingInventory(event.getView(), event.getInventory(), event.getPlayer())) return;

    Consumer<ConfirmationOutcome> cb = null;
    synchronized (this) {
      if (!open) return;
      this.open = false;
      unregisterListener();
      cb = this.callback;
      this.callback = null;
    }

    if (cb != null) {
      cb.accept(closeOutcome(event.getReason()));
    }
  }

  /**
   * Only the player closing the GUI is an answer. A close forced by the server (disconnect, death,
   * another inventory opening, a plugin) ends the prompt without one, so value mode never submits
   * the decline value on the player's behalf.
   */
  static ConfirmationOutcome closeOutcome(InventoryCloseEvent.Reason reason) {
    return switch (reason) {
      case PLAYER -> ConfirmationOutcome.declined();
      case DISCONNECT -> ConfirmationOutcome.cancelled(CancelReason.MANUAL);
      default -> ConfirmationOutcome.cancelled(CancelReason.GUI_EXIT);
    };
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onPlayerQuit(PlayerQuitEvent event) {
    if (!event.getPlayer().getUniqueId().equals(player.getUniqueId())) return;

    Consumer<ConfirmationOutcome> cb = null;
    synchronized (this) {
      if (!open) {
        this.callback = null;
        unregisterListener();
        return;
      }
      this.open = false;
      unregisterListener();
      cb = this.callback;
      this.callback = null;
    }

    if (cb != null) {
      cb.accept(ConfirmationOutcome.cancelled(CancelReason.MANUAL));
    }
  }

  private boolean isMatchingInventory(InventoryView view, Inventory inv, HumanEntity who) {
    if (who == null || !who.getUniqueId().equals(player.getUniqueId())) return false;
    if (inventory == null) return false;

    var top = view != null ? view.getTopInventory() : null;
    if (top != null) {
      if (top.equals(inventory)) return true;
      if (top.getHolder() instanceof ConfirmationGuiHolder h && h == this.holder) return true;
    }
    if (inv != null) {
      if (inv.equals(inventory)) return true;
      if (inv.getHolder() instanceof ConfirmationGuiHolder h && h == this.holder) return true;
    }
    return false;
  }

  private synchronized void registerListener() {
    if (!listenerRegistered) {
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      listenerRegistered = true;
    }
  }

  private synchronized void unregisterListener() {
    if (listenerRegistered) {
      HandlerList.unregisterAll(this);
      listenerRegistered = false;
    }
  }

  public Inventory getInventory() {
    return inventory;
  }

  public ConfirmationGuiConfig getConfig() {
    return config;
  }

  public Player getPlayer() {
    return player;
  }

  public synchronized boolean isListenerRegistered() {
    return listenerRegistered;
  }
}

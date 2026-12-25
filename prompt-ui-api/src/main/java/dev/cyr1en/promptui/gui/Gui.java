package dev.cyr1en.promptui.gui;

import dev.cyr1en.promptui.inventory.HumanEntityCache;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Abstract base class for all GUI types in the framework.
 *
 * <p>Provides the core lifecycle ({@link #show}, {@link #update}, {@link #click}), event callbacks,
 * and a static registry mapping {@link Inventory} instances to their owning {@link Gui}. A GUI
 * receives events only for registered inventories. An inventory is registered when a built-in GUI
 * creates it, on every {@link #show}, and when it opens while its {@link InventoryHolder} is a
 * {@code Gui}. Clicks, drags and closes never ask an inventory for its holder. Entries are removed
 * when the last viewer closes the inventory.
 */
public abstract class Gui {

  /** Maps inventories to their owning Gui. */
  protected static final ConcurrentMap<Inventory, Gui> GUI_INVENTORIES = new ConcurrentHashMap<>();

  /** GUIs with at least one currently tracked viewer. */
  private static final Set<Gui> ACTIVE_GUIS = ConcurrentHashMap.newKeySet();

  /** The singleton event listener, created lazily on first Gui construction. */
  private static volatile GuiListener listener;

  /** Guards listener creation; on Folia the first GUIs can be built on several region threads. */
  private static final Object LISTENER_LOCK = new Object();

  protected final JavaPlugin plugin;
  protected Inventory inventory;
  protected final HumanEntityCache humanEntityCache = new HumanEntityCache();
  private final Set<HumanEntity> viewers = ConcurrentHashMap.newKeySet();

  private Consumer<InventoryClickEvent> onTopClick;
  private Consumer<InventoryClickEvent> onBottomClick;
  private Consumer<InventoryClickEvent> onGlobalClick;
  private Consumer<InventoryClickEvent> onOutsideClick;
  private Consumer<InventoryDragEvent> onTopDrag;
  private Consumer<InventoryDragEvent> onBottomDrag;
  private Consumer<InventoryDragEvent> onGlobalDrag;
  private Consumer<InventoryCloseEvent> onClose;

  private boolean updating;
  private boolean isPlayerInventoryUsed = true;

  @SuppressWarnings("PMD.AssignmentToNonFinalStatic")
  protected Gui(@NotNull JavaPlugin plugin, @Nullable Inventory inventory) {
    this.plugin = plugin;
    this.inventory = inventory;
    if (listener == null) {
      synchronized (LISTENER_LOCK) {
        if (listener == null) {
          listener = new GuiListener(plugin);
        }
      }
    }
  }

  /**
   * Registers this GUI's inventory and opens it for the given player, caching their inventory when
   * the GUI uses it. Subclasses must call {@code super.show(humanEntity)} after preparing the
   * inventory.
   */
  public void show(@NotNull HumanEntity humanEntity) {
    Inventory target = inventory;
    if (target == null) {
      return;
    }

    // Re-register on every open because a final close removes the association.
    addInventory(target, this);
    boolean wasViewer = isViewer(humanEntity);
    if (wasViewer && humanEntity.getOpenInventory().getTopInventory().equals(target)) {
      return;
    }
    boolean stored = false;
    try {
      stored = prepareOpen(humanEntity);
      if (isViewer(humanEntity)
          && target.equals(humanEntity.getOpenInventory().getTopInventory())) {
        return;
      }
      // Keep the mapping alive if another region closes the last existing viewer during this open.
      synchronized (this) {
        addInventory(target, this);
        markViewer(humanEntity);
      }
      // Paper returns null when opening is cancelled or the inventory is
      // otherwise not viewable. Treat it like an exception so the
      // player's original inventory is never lost.
      if (humanEntity.openInventory(target) == null) {
        throw new IllegalStateException("Inventory opening was cancelled");
      }
    } catch (RuntimeException | Error failure) {
      if (stored) {
        humanEntityCache.restoreAndForget(humanEntity);
      }
      if (!wasViewer) {
        removeViewer(humanEntity);
      }
      removeInventoryIfUnused(this);
      throw failure;
    }
  }

  /** Closes preceding menus and caches the player's inventory if this GUI renders it. */
  public boolean prepareOpen(@NotNull HumanEntity humanEntity) {
    Set<Gui> closed = new HashSet<>();
    Set<Inventory> closedInventories = new HashSet<>();
    var previousInventory = humanEntity.getOpenInventory().getTopInventory();
    while (previousInventory != null) {
      var previous = getGui(previousInventory);
      if (previous == this) break;
      if (!closedInventories.add(previousInventory)
          || (previous != null && !closed.add(previous))) {
        throw new IllegalStateException("Previous GUI reopened during inventory transition");
      }
      humanEntity.closeInventory();
      var nextInventory = humanEntity.getOpenInventory().getTopInventory();
      // Closing the player's own crafting inventory keeps the same view after returning its
      // cursor and crafting items. Other inventories must finish their close before we cache.
      if (previous == null
          && previousInventory.equals(nextInventory)
          && (previousInventory.getType() == InventoryType.CRAFTING
              || previousInventory.getType() == InventoryType.CREATIVE)) break;
      previousInventory = nextInventory;
    }
    // A close callback can open a GUI that the enclosing platform close then displaces.
    for (Gui gui : getActiveGuis()) {
      if (gui != this
          && (gui.isViewer(humanEntity) || gui.humanEntityCache.contains(humanEntity))) {
        gui.humanEntityCache.restoreAndForget(humanEntity);
        gui.removeViewer(humanEntity);
        removeInventoryIfUnused(gui);
      }
    }
    return isPlayerInventoryUsed() && humanEntityCache.storeAndClear(humanEntity);
  }

  /** Updates the GUI contents. Called before showing and when dirty. */
  public abstract void update();

  /**
   * Handles a click event within this GUI.
   *
   * @param event the click event
   * @return true if the click was handled and should be cancelled
   */
  public abstract boolean click(@NotNull InventoryClickEvent event);

  /** Returns whether the player inventory is rendered as part of this GUI's view. */
  public boolean isPlayerInventoryUsed() {
    return isPlayerInventoryUsed;
  }

  /** Sets whether the player inventory is rendered as part of this GUI's view. */
  public void setPlayerInventoryUsed(boolean playerInventoryUsed) {
    this.isPlayerInventoryUsed = playerInventoryUsed;
  }

  public void setOnTopClick(@Nullable Consumer<InventoryClickEvent> onTopClick) {
    this.onTopClick = onTopClick;
  }

  public void setOnBottomClick(@Nullable Consumer<InventoryClickEvent> onBottomClick) {
    this.onBottomClick = onBottomClick;
  }

  public void setOnGlobalClick(@Nullable Consumer<InventoryClickEvent> onGlobalClick) {
    this.onGlobalClick = onGlobalClick;
  }

  public void setOnOutsideClick(@Nullable Consumer<InventoryClickEvent> onOutsideClick) {
    this.onOutsideClick = onOutsideClick;
  }

  public void setOnTopDrag(@Nullable Consumer<InventoryDragEvent> onTopDrag) {
    this.onTopDrag = onTopDrag;
  }

  public void setOnBottomDrag(@Nullable Consumer<InventoryDragEvent> onBottomDrag) {
    this.onBottomDrag = onBottomDrag;
  }

  public void setOnGlobalDrag(@Nullable Consumer<InventoryDragEvent> onGlobalDrag) {
    this.onGlobalDrag = onGlobalDrag;
  }

  public void setOnClose(@Nullable Consumer<InventoryCloseEvent> onClose) {
    this.onClose = onClose;
  }

  protected void callOnTopClick(@NotNull InventoryClickEvent event) {
    if (onTopClick != null) onTopClick.accept(event);
  }

  protected void callOnBottomClick(@NotNull InventoryClickEvent event) {
    if (onBottomClick != null) onBottomClick.accept(event);
  }

  protected void callOnGlobalClick(@NotNull InventoryClickEvent event) {
    if (onGlobalClick != null) onGlobalClick.accept(event);
  }

  protected void callOnOutsideClick(@NotNull InventoryClickEvent event) {
    if (onOutsideClick != null) onOutsideClick.accept(event);
  }

  protected void callOnTopDrag(@NotNull InventoryDragEvent event) {
    if (onTopDrag != null) onTopDrag.accept(event);
  }

  protected void callOnBottomDrag(@NotNull InventoryDragEvent event) {
    if (onBottomDrag != null) onBottomDrag.accept(event);
  }

  protected void callOnGlobalDrag(@NotNull InventoryDragEvent event) {
    if (onGlobalDrag != null) onGlobalDrag.accept(event);
  }

  protected void callOnClose(@NotNull InventoryCloseEvent event) {
    if (onClose != null) onClose.accept(event);
  }

  /**
   * Returns whether this GUI has pending changes requiring re-render. Always returns {@code true};
   * subclasses may override for optimization.
   */
  public boolean isDirty() {
    return true;
  }

  /** Marks the GUI as needing an update before the next render. */
  public void markChanges() {
    // Default: always dirty. Subclasses may override for optimization.
  }

  boolean isUpdating() {
    return updating;
  }

  void setUpdating(boolean updating) {
    this.updating = updating;
  }

  @Nullable
  public Inventory getInventory() {
    return inventory;
  }

  @NotNull
  public JavaPlugin getPlugin() {
    return plugin;
  }

  @NotNull
  public HumanEntityCache getHumanEntityCache() {
    return humanEntityCache;
  }

  /**
   * Registers an inventory as belonging to the supplied GUI. The GUI receives events only for
   * registered inventories. The built-in GUIs register the inventory they create, {@link #show}
   * registers it on every open, and {@link GuiListener} registers an inventory that opens while its
   * holder is a {@code Gui}. A GUI whose inventory has another holder, as an anvil's does, must
   * call this method before each direct open.
   */
  public static void addInventory(@NotNull Inventory inventory, @NotNull Gui gui) {
    synchronized (gui) {
      GUI_INVENTORIES.put(inventory, gui);
    }
  }

  /**
   * Removes an inventory association if it still belongs to the supplied GUI. The conditional form
   * prevents an old GUI from removing a newer mapping.
   */
  public static void removeInventory(@NotNull Inventory inventory, @NotNull Gui gui) {
    synchronized (gui) {
      GUI_INVENTORIES.remove(inventory, gui);
    }
  }

  /** Removes an inventory association without requiring the owning GUI. */
  public static void removeInventory(@NotNull Inventory inventory) {
    GUI_INVENTORIES.remove(inventory);
  }

  /** Removes every inventory association owned by the supplied GUI. */
  public static void removeInventories(@NotNull Gui gui) {
    synchronized (gui) {
      GUI_INVENTORIES.entrySet().removeIf(entry -> entry.getValue() == gui);
    }
  }

  /**
   * Returns the GUI that the inventory is registered to, or {@code null} if it is not registered.
   * The lookup never asks the inventory for its holder, because the server copies a container
   * block's state to answer.
   */
  @Nullable
  public static Gui getGui(@NotNull Inventory inventory) {
    return GUI_INVENTORIES.get(inventory);
  }

  /** Returns the set of all currently tracked GUIs. */
  @NotNull
  public static Set<Gui> getGuis() {
    return Set.copyOf(GUI_INVENTORIES.values());
  }

  /** Returns a stable snapshot of GUIs that currently have viewers. */
  @NotNull
  public static Set<Gui> getActiveGuis() {
    return Set.copyOf(ACTIVE_GUIS);
  }

  /** Marks a viewer as active for this GUI. */
  public synchronized void markViewer(@NotNull HumanEntity humanEntity) {
    viewers.add(humanEntity);
    ACTIVE_GUIS.add(this);
  }

  /** Removes a viewer and reports whether no viewers remain. */
  public synchronized boolean removeViewer(@NotNull HumanEntity humanEntity) {
    viewers.remove(humanEntity);
    if (viewers.isEmpty()) {
      ACTIVE_GUIS.remove(this);
      return true;
    }
    return false;
  }

  /** Removes all tracked viewers from this GUI's active state. */
  public synchronized void removeViewerAll() {
    viewers.clear();
    ACTIVE_GUIS.remove(this);
  }

  /** Returns whether the supplied entity is an active viewer of this GUI. */
  public synchronized boolean isViewer(@NotNull HumanEntity humanEntity) {
    return viewers.contains(humanEntity);
  }

  /** Returns whether at least one viewer is currently active. */
  public synchronized boolean hasViewers() {
    return !viewers.isEmpty();
  }

  /** Returns a stable snapshot of this GUI's active viewers. */
  @NotNull
  public synchronized Set<HumanEntity> getViewers() {
    return Set.copyOf(viewers);
  }

  /** Removes this GUI from the explicit registry only after its final viewer has gone away. */
  public static void removeInventoryIfUnused(@NotNull Gui gui) {
    synchronized (gui) {
      if (!gui.hasViewers()) {
        GUI_INVENTORIES.entrySet().removeIf(entry -> entry.getValue() == gui);
        ACTIVE_GUIS.remove(gui);
      }
    }
  }

  /**
   * Closes every open GUI and forgets the event listener. The owning plugin calls this from {@code
   * onDisable}: Bukkit unregisters the listener right after that, and a GUI still open without it
   * no longer cancels clicks. A GUI built afterwards registers a fresh listener.
   */
  @SuppressWarnings("PMD.AssignmentToNonFinalStatic")
  public static void closeAllGuis() {
    GuiListener current;
    synchronized (LISTENER_LOCK) {
      current = listener;
      listener = null;
    }
    if (current != null) {
      current.closeAll();
    }
  }

  /** Clears the global registry and active set after viewer restoration. */
  public static void clearRegistry() {
    GUI_INVENTORIES.clear();
    ACTIVE_GUIS.clear();
  }
}

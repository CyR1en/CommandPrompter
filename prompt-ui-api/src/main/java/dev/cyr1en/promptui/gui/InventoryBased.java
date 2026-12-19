package dev.cyr1en.promptui.gui;

import org.bukkit.inventory.Inventory;
import org.jetbrains.annotations.NotNull;

/**
 * A GUI that controls its own {@link Inventory} creation.
 *
 * <p>Implementations should register the inventory with {@link Gui#addInventory} when they create
 * it. A GUI receives events only for registered inventories.
 */
public interface InventoryBased {

  /** Creates and returns the inventory for this GUI. */
  @NotNull
  Inventory createInventory();
}

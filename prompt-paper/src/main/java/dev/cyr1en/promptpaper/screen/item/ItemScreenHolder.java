package dev.cyr1en.promptpaper.screen.item;

import dev.cyr1en.promptpaper.screen.PromptInventoryHolder;
import org.bukkit.inventory.Inventory;
import org.jetbrains.annotations.NotNull;

/**
 * Dedicated {@link PromptInventoryHolder} for {@link ItemPromptScreen} inventories. Carries the
 * screen mode so event handlers can identify and route interactions without touching shared or
 * cached holders.
 */
public final class ItemScreenHolder implements PromptInventoryHolder {

  private final ItemScreenMode mode;
  private final ItemPromptScreen screen;
  private Inventory inventory;

  public ItemScreenHolder(ItemScreenMode mode, ItemPromptScreen screen) {
    this.mode = mode;
    this.screen = screen;
  }

  public ItemScreenMode getMode() {
    return mode;
  }

  @Override
  public ItemPromptScreen getScreen() {
    return screen;
  }

  public void setInventory(Inventory inventory) {
    this.inventory = inventory;
  }

  @Override
  public @NotNull Inventory getInventory() {
    return inventory;
  }
}

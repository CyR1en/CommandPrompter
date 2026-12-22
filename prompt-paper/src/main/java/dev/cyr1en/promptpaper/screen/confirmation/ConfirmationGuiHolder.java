package dev.cyr1en.promptpaper.screen.confirmation;

import dev.cyr1en.promptpaper.screen.PromptInventoryHolder;
import org.bukkit.inventory.Inventory;
import org.jetbrains.annotations.NotNull;

/** Dedicated {@link PromptInventoryHolder} for {@link ConfirmationGuiView} inventories. */
public final class ConfirmationGuiHolder implements PromptInventoryHolder {

  private final ConfirmationGuiView view;
  private Inventory inventory;

  public ConfirmationGuiHolder(ConfirmationGuiView view) {
    this.view = view;
  }

  @Override
  public ConfirmationGuiView getScreen() {
    return view;
  }

  public void setInventory(Inventory inventory) {
    this.inventory = inventory;
  }

  @Override
  public @NotNull Inventory getInventory() {
    return inventory;
  }
}

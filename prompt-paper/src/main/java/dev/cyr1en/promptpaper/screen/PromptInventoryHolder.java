package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptpaper.listener.PromptInputListener;
import org.bukkit.inventory.InventoryHolder;

/**
 * The holder of an inventory that shows a prompt. {@link PromptInputListener} finds the prompt
 * through it.
 */
public interface PromptInventoryHolder extends InventoryHolder {

  /** The screen that gets the events of this inventory, also after its session has ended. */
  PromptInputReceiver getScreen();
}

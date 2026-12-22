package dev.cyr1en.promptpaper.listener;

import dev.cyr1en.promptpaper.screen.ScreenManager;
import io.papermc.paper.event.packet.UncheckedSignChangeEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Passes server events that carry prompt input to the player's active screen. It is registered once
 * and holds no state of its own.
 */
public class PromptInputListener implements Listener {

  private final ScreenManager screenManager;

  public PromptInputListener(ScreenManager screenManager) {
    this.screenManager = screenManager;
  }

  /**
   * Runs first, so that the prompt gets its answer whatever other plugins do, and a listener that
   * ignores cancelled events never sees prompt text.
   */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onSignChange(UncheckedSignChangeEvent event) {
    var receiver = screenManager.getInputReceiver(event.getPlayer());
    if (receiver != null && receiver.onSignChange(event.getEditedBlockPosition(), event.lines())) {
      event.setCancelled(true);
    }
  }
}

package dev.cyr1en.promptpaper.listener;

import dev.cyr1en.promptpaper.screen.PromptInputReceiver;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import io.papermc.paper.event.packet.UncheckedSignChangeEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;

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

  /** The server drops the sign changes of a dead player without an event. */
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onDeath(PlayerDeathEvent event) {
    signUnreachable(event.getPlayer());
  }

  /** The server drops a sign change without an event when its chunk is not loaded in this world. */
  @EventHandler(priority = EventPriority.MONITOR)
  public void onWorldChange(PlayerChangedWorldEvent event) {
    signUnreachable(event.getPlayer());
  }

  private void signUnreachable(Player player) {
    PromptInputReceiver receiver = screenManager.getInputReceiver(player);
    if (receiver != null) receiver.onSignUnreachable();
  }
}

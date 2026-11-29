package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.hook.annotations.TargetPlugin;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.kitteh.vanish.VanishPlugin;
import org.kitteh.vanish.event.VanishStatusChangeEvent;

/**
 * Hook for the VanishNoPacket plugin. Checks invisibility via {@link VanishPlugin#getManager()}.
 *
 * <p>Permissions such as {@code vanish.joinvanished} are not vanish state: a staff member who
 * joined vanished and then unvanished keeps them. VanishNoPacket applies join-vanish in its {@code
 * LOW} join listener, so the manager already reports it when the head cache's join handler runs.
 */
@TargetPlugin(pluginName = "VanishNoPacket")
public class VanishNoPacketHook extends VanishHook implements Listener {

  private VanishPlugin vanishPlugin;

  public VanishNoPacketHook(CommandPrompter plugin) {
    super(plugin);
    var jPlugin = Bukkit.getPluginManager().getPlugin("VanishNoPacket");
    if (jPlugin instanceof VanishPlugin vp) this.vanishPlugin = vp;
    else
      plugin.getLogger().warning("VanishNoPacketHook cannot be initialized without VanishNoPacket");
  }

  /** Checks invisibility via VanishNoPacket's manager. */
  @Override
  public boolean isInvisible(Player player) {
    if (vanishPlugin == null) return false;
    return vanishPlugin.getManager().isVanished(player);
  }

  /** Delegates visibility state changes to the shared {@link VanishHook#onStateChange} logic. */
  @EventHandler(priority = EventPriority.NORMAL)
  public void onVisibilityStateChange(VanishStatusChangeEvent event) {
    onStateChange(event.getPlayer(), event::isVanishing);
  }
}

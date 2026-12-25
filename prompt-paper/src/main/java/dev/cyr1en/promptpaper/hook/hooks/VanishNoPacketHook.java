package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.kitteh.vanish.VanishPlugin;
import org.kitteh.vanish.event.VanishStatusChangeEvent;

/**
 * Integration for the VanishNoPacket plugin. Checks live invisibility via {@link
 * VanishPlugin#getManager()} and updates {@code HeadCache} on vanish transitions.
 *
 * <p>Permissions such as {@code vanish.joinvanished} are not vanish state: a staff member who
 * joined vanished and then unvanished keeps them. VanishNoPacket applies join-vanish in its {@code
 * LOW} join listener, so the manager already reports it when the head cache's join handler runs.
 */
public final class VanishNoPacketHook {

  public static final String ID = "vanish-no-packet";

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.builder(ID, "VanishNoPacket").activate(ctx -> activate(ctx)).build();

  private VanishNoPacketHook() {}

  private static boolean activate(HookContext ctx) {
    var pluginInstance = Bukkit.getPluginManager().getPlugin("VanishNoPacket");
    if (!(pluginInstance instanceof VanishPlugin vanishPlugin)) {
      var logger = ctx.logger();
      if (logger != null) {
        logger.debug("VanishNoPacket plugin instance is not a VanishPlugin; declining hook");
      }
      return false;
    }

    ctx.provide(VanishProvider.class, player -> vanishPlugin.getManager().isVanished(player));
    ctx.registerListener(
        new Listener() {
          @EventHandler(priority = EventPriority.NORMAL)
          public void onVisibilityStateChange(VanishStatusChangeEvent event) {
            ctx.vanishStateChanged(event.getPlayer(), event.isVanishing());
          }
        });
    return true;
  }
}

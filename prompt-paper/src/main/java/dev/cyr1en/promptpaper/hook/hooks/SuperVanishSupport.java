package dev.cyr1en.promptpaper.hook.hooks;

import de.myzelyam.api.vanish.PlayerVanishStateChangeEvent;
import de.myzelyam.api.vanish.VanishAPI;
import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Shared integration for PremiumVanish and SuperVanish, which expose the same {@link VanishAPI} and
 * {@link PlayerVanishStateChangeEvent}. PremiumVanish takes priority; when it is active,
 * SuperVanish is skipped declaratively via {@code skipIfActive} so vanish events are never handled
 * twice.
 */
public final class SuperVanishSupport {

  public static final String PREMIUM_ID = "premium-vanish";
  public static final String SUPER_ID = "super-vanish";

  public static final HookDescriptor PREMIUM =
      HookDescriptor.builder(PREMIUM_ID, "PremiumVanish").activate(ctx -> activate(ctx)).build();

  public static final HookDescriptor SUPER =
      HookDescriptor.builder(SUPER_ID, "SuperVanish")
          .skipIfActive(PREMIUM_ID)
          .activate(ctx -> activate(ctx))
          .build();

  private SuperVanishSupport() {}

  private static boolean activate(HookContext ctx) {
    if (!hasApi()) {
      var logger = ctx.logger();
      if (logger != null) {
        logger.warn(
            "Your SuperVanish is another plugin with the same name as the one CommandPrompter knows."
                + " Players it hides are still listed, unless it gives them the metadata"
                + " \"vanished\".");
      }
      return false;
    }
    ctx.provide(VanishProvider.class, player -> VanishAPI.isInvisible(player));
    ctx.registerListener(
        new Listener() {
          @EventHandler(priority = EventPriority.NORMAL)
          public void onVisibilityStateChange(PlayerVanishStateChangeEvent event) {
            var player = Bukkit.getPlayer(event.getUUID());
            if (player == null) return;
            ctx.vanishStateChanged(player, event.isVanishing());
          }
        });
    return true;
  }

  /**
   * Another plugin is called SuperVanish too. Without this check the hook would seem to work, and
   * then fail for every player, who would all count as vanished.
   */
  private static boolean hasApi() {
    try {
      Class.forName(
          "de.myzelyam.api.vanish.VanishAPI", false, SuperVanishSupport.class.getClassLoader());
      return true;
    } catch (ClassNotFoundException | LinkageError e) {
      return false;
    }
  }
}

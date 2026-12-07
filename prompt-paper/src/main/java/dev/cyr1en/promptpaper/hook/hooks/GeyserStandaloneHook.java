package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.hook.capability.AnvilPresentationProvider;
import java.util.Optional;

/**
 * Exposes {@link dev.cyr1en.promptpaper.hook.geyser.GeyserStandaloneSupport} through the unified
 * {@link AnvilPresentationProvider} capability so screens resolve standalone proxy announcements
 * and local Geyser patches through one call.
 */
public final class GeyserStandaloneHook {

  public static final String ID = "geyser-standalone";

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.standalone(ID)
          .when(plugin -> plugin != null && plugin.getGeyserStandaloneSupport() != null)
          .activate(ctx -> activate(ctx))
          .build();

  private GeyserStandaloneHook() {}

  private static boolean activate(HookContext ctx) {
    var support = ctx.plugin().getGeyserStandaloneSupport();
    if (support == null) return false;
    ctx.provide(
        AnvilPresentationProvider.class,
        player ->
            player == null ? Optional.empty() : support.itemPresentation(player.getUniqueId()));
    return true;
  }
}

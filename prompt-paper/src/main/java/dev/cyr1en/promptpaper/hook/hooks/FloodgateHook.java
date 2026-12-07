package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import java.util.UUID;

/**
 * Provides {@link BedrockFormProvider} backed by the Floodgate API whenever Floodgate is enabled
 * and Cumulus forms are loadable. Like {@link GeyserHook}, activation is independent of {@code
 * Geyser-Anvil-Forms} so the config flag can be toggled live on reload.
 */
public final class FloodgateHook {

  public static final String ID = "floodgate";

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.builder(ID, "floodgate").activate(FloodgateHook::activate).build();

  private FloodgateHook() {}

  private static boolean activate(HookContext ctx) {
    try {
      var floodgateApi = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
      // Cumulus must be checked through the API class's own classloader: Floodgate bundles its
      // own org.geysermc.cumulus.* copy, which can differ from the copy CommandPrompter's loader
      // resolves when Geyser is also installed.
      CumulusForms.verifyAvailable(floodgateApi, UUID.class);
    } catch (ClassNotFoundException | LinkageError e) {
      var logger = ctx.logger();
      if (logger != null) {
        logger.debug("Floodgate form provider unavailable: " + e.getClass().getSimpleName());
      }
      return false;
    }
    ctx.provide(BedrockFormProvider.class, new FloodgateFormProvider());
    return true;
  }
}

package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;

/**
 * Provides {@link BedrockFormProvider} backed by the Geyser-Spigot API whenever Geyser is enabled
 * and Cumulus forms are loadable. Deliberately NOT gated on {@code Geyser-Anvil-Forms}: hooks
 * activate once at {@code onEnable()}, while the config flag is consulted live at prompt-open time
 * so {@code /commandprompter reload} applies changes without a restart.
 */
public final class GeyserHook {

  public static final String ID = "geyser";

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.builder(ID, "Geyser-Spigot").activate(GeyserHook::activate).build();

  private GeyserHook() {}

  private static boolean activate(HookContext ctx) {
    try {
      var geyserApi = Class.forName("org.geysermc.geyser.api.GeyserApi");
      // Cumulus must be checked through the API class's own classloader: Geyser-Spigot bundles its
      // own org.geysermc.cumulus.* copy, which can differ from the copy CommandPrompter's loader
      // resolves when Floodgate is also installed.
      var connection =
          Class.forName(
              "org.geysermc.geyser.api.connection.GeyserConnection",
              false,
              geyserApi.getClassLoader());
      CumulusForms.verifyAvailable(connection);
    } catch (ClassNotFoundException | LinkageError e) {
      var logger = ctx.logger();
      if (logger != null) {
        logger.debug("Geyser form provider unavailable: " + e.getClass().getSimpleName());
      }
      return false;
    }
    ctx.provide(BedrockFormProvider.class, new GeyserFormProvider());
    return true;
  }
}

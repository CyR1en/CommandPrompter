package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.hook.capability.AnvilPresentationProvider;
import dev.cyr1en.promptpaper.hook.geyser.BedrockAnvilItems;
import dev.cyr1en.promptpaper.hook.geyser.GeyserAnvilPatch;
import dev.cyr1en.promptui.AnvilItemPresentation;
import dev.cyr1en.promptui.util.BedrockUtil;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;

/**
 * Opt-in runtime anvil-patch integration for local Geyser-Spigot installations.
 *
 * <p>Only activates when {@code Geyser-Anvil-Patch} is enabled in config, exposes an atomic {@link
 * AnvilPresentationProvider} (avoiding split check-then-use races on Folia), closes its Geyser
 * event-bus subscriptions immediately if {@link ServerLoadEvent} fails, and isolates translator
 * restore errors from {@link BedrockAnvilItems#close()} via {@link HookContext#onClose}.
 */
public final class GeyserHook {

  public static final String ID = "geyser";

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.builder(ID, "Geyser-Spigot")
          .when(
              plugin ->
                  plugin != null
                      && plugin.getConfigLoader() != null
                      && plugin.getConfigLoader().getConfig() != null
                      && plugin.getConfigLoader().getConfig().geyserAnvilPatch())
          .activate(ctx -> activate(ctx))
          .build();

  private GeyserHook() {}

  private static boolean activate(HookContext ctx) {
    final BedrockAnvilItems items;
    try {
      // Subscribe before Geyser's NORMAL ServerLoad listener initializes custom definitions.
      items = BedrockAnvilItems.subscribe(ctx.plugin());
    } catch (Exception | LinkageError e) {
      logWarning(
          ctx, "Geyser-Anvil-Patch could not prepare custom items; using the Bedrock fallback", e);
      return false;
    }

    // Registered first so LIFO teardown runs restore.run() before closing items — and ResourceScope
    // isolates each cleanup so a failing restore never skips items.close().
    ctx.onClose(items::close);

    var activePresentation = new AtomicReference<AnvilItemPresentation>();
    ctx.onClose(() -> activePresentation.set(null));

    ctx.registerListener(
        new Listener() {
          private final AtomicBoolean handled = new AtomicBoolean();

          @EventHandler(priority = EventPriority.MONITOR)
          public void onServerLoaded(ServerLoadEvent event) {
            // Geyser initializes its registries in a NORMAL-priority ServerLoadEvent listener.
            if (!handled.compareAndSet(false, true)) return;
            try {
              items.completeRegistration();
              if (!items.isReady()) {
                throw new IllegalStateException(
                    "Geyser custom anvil items were not registered. Enable Geyser"
                        + " gameplay.enable-custom-content and fully restart the server.");
              }
              var restore = GeyserAnvilPatch.install();
              if (!ctx.onClose(restore::run)) {
                // Scope already closed concurrently; restore was invoked immediately by onClose.
                return;
              }
              activePresentation.set(items);
              var logger = ctx.logger();
              if (logger != null) {
                logger.info("Geyser-Anvil-Patch enabled with custom prompt items (runtime only).");
              }
            } catch (Exception | LinkageError e) {
              logWarning(
                  ctx, "Geyser-Anvil-Patch could not be applied; using the Bedrock fallback", e);
              ctx.deactivateSelf();
            }
          }
        });

    ctx.provide(
        AnvilPresentationProvider.class,
        player -> {
          if (player == null || !BedrockUtil.isBedrockPlayer(player)) return Optional.empty();
          return Optional.ofNullable(activePresentation.get());
        });
    return true;
  }

  private static void logWarning(HookContext ctx, String message, Throwable failure) {
    if (ctx.plugin() != null && ctx.plugin().getLogger() != null) {
      ctx.plugin().getLogger().log(Level.WARNING, message, failure);
    }
  }
}

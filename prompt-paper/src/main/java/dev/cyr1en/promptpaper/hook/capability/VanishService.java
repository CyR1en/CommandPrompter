package dev.cyr1en.promptpaper.hook.capability;

import dev.cyr1en.promptpaper.util.PluginLogger;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/**
 * Composes all active {@link VanishProvider} implementations so a player hidden by any active
 * vanish plugin is treated as vanished, with per-provider fault isolation.
 */
public final class VanishService {

  private final Supplier<List<VanishProvider>> providersSupplier;
  private final Supplier<PluginLogger> loggerSupplier;

  public VanishService(
      Supplier<List<VanishProvider>> providersSupplier, Supplier<PluginLogger> loggerSupplier) {
    this.providersSupplier = providersSupplier;
    this.loggerSupplier = loggerSupplier;
  }

  /** Returns {@code true} if any active vanish provider reports {@code player} as vanished. */
  public boolean isVanished(Player player) {
    if (player == null) return false;
    for (var provider : providersSupplier.get()) {
      try {
        if (provider.isVanished(player)) return true;
      } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
        var logger = loggerSupplier.get();
        if (logger != null) {
          logger.debug(
              "Vanish provider failed for "
                  + player.getName()
                  + ": "
                  + e.getClass().getSimpleName());
        }
      }
    }
    return false;
  }
}

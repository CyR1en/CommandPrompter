package dev.cyr1en.promptpaper.hook.capability;

import dev.cyr1en.promptpaper.util.PluginLogger;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.entity.Player;
import org.bukkit.metadata.MetadataValue;

/**
 * Composes all active {@link VanishProvider} implementations so a player hidden by any active
 * vanish plugin is treated as vanished. Fails closed ({@code true}) when an active vanish provider
 * throws so a broken vanish check never exposes a hidden player.
 */
public final class VanishService {

  /** By convention, a vanish plugin marks whoever it hides like this. EssentialsX does so too. */
  private static final VanishProvider MARK =
      player -> player.getMetadata("vanished").stream().anyMatch(MetadataValue::asBoolean);

  private final Supplier<List<VanishProvider>> providersSupplier;
  private final Supplier<PluginLogger> loggerSupplier;

  /**
   * The providers the console has a warning about. The link asks about every player each second.
   */
  private final Set<VanishProvider> failed = ConcurrentHashMap.newKeySet();

  public VanishService(
      Supplier<List<VanishProvider>> providersSupplier, Supplier<PluginLogger> loggerSupplier) {
    this.providersSupplier = providersSupplier;
    this.loggerSupplier = loggerSupplier;
  }

  /**
   * Returns {@code true} if {@code player} carries the mark of a vanish plugin, if any active
   * vanish provider reports them as vanished, or if a check throws (fail-closed).
   */
  public boolean isVanished(Player player) {
    if (player == null) return false;
    return hides(MARK, player)
        || providersSupplier.get().stream().anyMatch(provider -> hides(provider, player));
  }

  private boolean hides(VanishProvider provider, Player player) {
    try {
      return provider.isVanished(player);
    } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
      var logger = loggerSupplier.get();
      if (logger != null && failed.add(provider)) {
        logger.warn(
            "Vanish provider failed for player %s (%s); treating player as vanished, like everyone"
                + " it fails for from now on. Update your vanish plugin or remove it.",
            player.getName(), e.getClass().getSimpleName());
      }
      return true;
    }
  }
}

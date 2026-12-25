package dev.cyr1en.promptpaper.hook.capability;

import dev.cyr1en.promptpaper.util.PluginLogger;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.entity.Player;

/**
 * Unified, fault-isolated facade for placeholder expansion across display text, localized messages,
 * post-command conditions, and JS validators.
 */
public final class PlaceholderService {

  public static final int MAX_DISPLAY_LENGTH = 1024;

  private final Supplier<Optional<PlaceholderProvider>> providerSupplier;
  private final Supplier<PluginLogger> pluginLoggerSupplier;
  private final Supplier<Logger> fallbackLoggerSupplier;

  public PlaceholderService(
      Supplier<Optional<PlaceholderProvider>> providerSupplier,
      Supplier<PluginLogger> pluginLoggerSupplier,
      Supplier<Logger> fallbackLoggerSupplier) {
    this.providerSupplier = providerSupplier;
    this.pluginLoggerSupplier = pluginLoggerSupplier;
    this.fallbackLoggerSupplier = fallbackLoggerSupplier;
  }

  /** Returns {@code true} if an active placeholder provider is registered. */
  public boolean isAvailable() {
    return providerSupplier.get().isPresent();
  }

  /**
   * Returns the raw active provider for callers (such as {@code JSExprValidator}) that must fail
   * closed when a third-party expansion throws.
   */
  public Optional<PlaceholderProvider> provider() {
    return providerSupplier.get();
  }

  /**
   * Expands trusted display text for {@code player}, capping output at {@value #MAX_DISPLAY_LENGTH}
   * characters and falling back to {@code text} when no provider is active or expansion fails.
   */
  public String expandDisplay(Player player, String text) {
    if (text == null || text.isEmpty() || player == null) return text;
    var provider = providerSupplier.get();
    if (provider.isEmpty()) return text;

    String expanded;
    try {
      expanded = provider.get().expand(player, text);
    } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
      warn(
          "PlaceholderAPI display expansion failed for player %s (%s)",
          player.getName(), e.getClass().getSimpleName());
      return text;
    }

    if (expanded == null) return text;
    if (expanded.length() <= MAX_DISPLAY_LENGTH) return expanded;
    warn(
        "Expanded prompt display string truncated for player %s (length: %d, max: %d)",
        player.getName(), expanded.length(), MAX_DISPLAY_LENGTH);
    return expanded.substring(0, MAX_DISPLAY_LENGTH);
  }

  /**
   * Expands placeholders in localized message strings without display truncation, falling back to
   * {@code text} when unavailable or failing.
   */
  public String expandLocale(Player player, String text) {
    if (text == null || text.isEmpty() || player == null) return text;
    var provider = providerSupplier.get();
    if (provider.isEmpty()) return text;

    try {
      var expanded = provider.get().expand(player, text);
      return expanded != null ? expanded : text;
    } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
      warn(
          "PlaceholderAPI locale expansion failed for player %s (%s)",
          player.getName(), e.getClass().getSimpleName());
      return text;
    }
  }

  /**
   * Resolves a bare placeholder token (without surrounding {@code %}) for {@code player}. Returns
   * empty if unavailable, unchanged, null, or failing.
   */
  public Optional<String> resolveToken(Player player, String rawToken) {
    if (player == null || rawToken == null || rawToken.isBlank()) return Optional.empty();
    var provider = providerSupplier.get();
    if (provider.isEmpty()) return Optional.empty();

    try {
      String query = "%" + rawToken + "%";
      String expanded = provider.get().expand(player, query);
      if (expanded == null || expanded.equals(query)) return Optional.empty();
      return Optional.of(expanded);
    } catch (Throwable t) {
      return Optional.empty();
    }
  }

  private void warn(String format, Object... args) {
    var pluginLogger = pluginLoggerSupplier.get();
    if (pluginLogger != null) {
      pluginLogger.warn(format, args);
      return;
    }
    var jul = fallbackLoggerSupplier.get();
    if (jul != null) {
      jul.warning(String.format(format, args));
    }
  }
}

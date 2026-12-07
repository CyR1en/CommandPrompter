package dev.cyr1en.promptpaper.hook.capability;

import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptui.AnvilItemPresentation;
import java.util.List;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/**
 * Atomic, fault-isolated lookup for Bedrock anvil item presentation across standalone proxy
 * announcements and local Geyser patches.
 */
public final class BedrockAnvilService {

  private final Supplier<List<AnvilPresentationProvider>> providersSupplier;
  private final Supplier<PluginLogger> loggerSupplier;

  public BedrockAnvilService(
      Supplier<List<AnvilPresentationProvider>> providersSupplier,
      Supplier<PluginLogger> loggerSupplier) {
    this.providersSupplier = providersSupplier;
    this.loggerSupplier = loggerSupplier;
  }

  /**
   * Returns the highest-priority active {@link AnvilItemPresentation} for {@code player}, or empty
   * when no patched Bedrock anvil applies to that player.
   */
  public Optional<AnvilItemPresentation> presentationFor(Player player) {
    if (player == null) return Optional.empty();
    for (var provider : providersSupplier.get()) {
      try {
        var presentation = provider.presentationFor(player);
        if (presentation != null && presentation.isPresent()) return presentation;
      } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
        var logger = loggerSupplier.get();
        if (logger != null) {
          logger.debug(
              "Bedrock anvil presentation provider failed for "
                  + player.getName()
                  + ": "
                  + e.getClass().getSimpleName());
        }
      }
    }
    return Optional.empty();
  }

  /** Returns {@code true} if a patched Bedrock anvil presentation is active for {@code player}. */
  public boolean isPatchedFor(Player player) {
    return presentationFor(player).isPresent();
  }
}

package dev.cyr1en.promptpaper.hook.capability;

import dev.cyr1en.promptpaper.util.PluginLogger;
import java.util.List;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/**
 * Composes all active {@link BedrockFormProvider} implementations in priority order. Fault
 * isolation mirrors {@link VanishService}: a provider that throws a {@link RuntimeException},
 * {@link LinkageError}, or {@link ServiceConfigurationError} is logged at debug level and skipped
 * so a broken optional integration never blocks the prompt fallback chain.
 */
public final class BedrockFormService {

  private final Supplier<List<BedrockFormProvider>> providersSupplier;
  private final Supplier<PluginLogger> loggerSupplier;

  public BedrockFormService(
      Supplier<List<BedrockFormProvider>> providersSupplier,
      Supplier<PluginLogger> loggerSupplier) {
    this.providersSupplier = providersSupplier;
    this.loggerSupplier = loggerSupplier;
  }

  /** Returns {@code true} when any active provider reports it can serve forms to {@code player}. */
  public boolean hasSession(Player player) {
    if (player == null) return false;
    for (var provider : providersSupplier.get()) {
      try {
        if (provider.supports(player)) return true;
      } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
        debug("supports()", provider, player, e);
      }
    }
    return false;
  }

  /**
   * Sends {@code form} through the first provider that supports {@code player} and accepts the
   * send. The returned {@link Runnable} closes the form through the exact provider that sent it.
   */
  public Optional<Runnable> sendTextInputForm(
      Player player,
      BedrockFormProvider.TextInputForm form,
      Consumer<String> onSubmit,
      Runnable onClose) {
    if (player == null || form == null || onSubmit == null || onClose == null) {
      return Optional.empty();
    }
    for (var provider : providersSupplier.get()) {
      try {
        if (!provider.supports(player)) continue;
        if (provider.sendTextInputForm(player, form, onSubmit, onClose)) {
          return Optional.of(() -> safeClose(provider, player));
        }
      } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
        debug("sendTextInputForm()", provider, player, e);
      }
    }
    return Optional.empty();
  }

  /** Closes {@code player}'s form through {@code provider}, swallowing every failure. */
  private void safeClose(BedrockFormProvider provider, Player player) {
    try {
      provider.closeForm(player);
    } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
      debug("closeForm()", provider, player, e);
    }
  }

  private void debug(String op, BedrockFormProvider provider, Player player, Throwable failure) {
    var logger = loggerSupplier.get();
    if (logger != null) {
      logger.debug(
          "Bedrock form provider "
              + provider.getClass().getName()
              + " failed "
              + op
              + " for "
              + player.getName()
              + ": "
              + failure.getClass().getSimpleName());
    }
  }
}

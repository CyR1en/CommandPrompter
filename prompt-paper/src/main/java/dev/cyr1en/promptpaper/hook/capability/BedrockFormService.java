package dev.cyr1en.promptpaper.hook.capability;

import dev.cyr1en.promptpaper.util.PluginLogger;
import java.util.List;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/**
 * Composes all active {@link BedrockFormProvider} implementations in priority order. Fault
 * isolation mirrors {@link VanishService}: a provider that throws a {@link RuntimeException},
 * {@link LinkageError}, or {@link ServiceConfigurationError} is logged at debug level and skipped
 * so a broken optional integration never blocks the prompt fallback chain.
 *
 * <p>Every accepted send registers an ownership token in {@link #activeForms}; the returned close
 * handle only closes the form while that token is still the player's latest, so a stale handle can
 * never dismiss a newer form.
 */
public final class BedrockFormService {

  private final Supplier<List<BedrockFormProvider>> providersSupplier;
  private final Supplier<PluginLogger> loggerSupplier;
  private final ConcurrentHashMap<UUID, Object> activeForms = new ConcurrentHashMap<>();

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
   * send. The returned {@link Runnable} closes the form through the exact provider that sent it —
   * and only while that form is still the player's latest CommandPrompter-owned form.
   */
  public Optional<Runnable> sendTextInputForm(
      Player player,
      BedrockFormProvider.TextInputForm form,
      Consumer<String> onSubmit,
      Runnable onClose) {
    if (player == null || form == null || onSubmit == null || onClose == null) {
      return Optional.empty();
    }
    var uuid = player.getUniqueId();
    if (uuid == null) return Optional.empty();
    for (var provider : providersSupplier.get()) {
      var token = new Object();
      Consumer<String> trackedSubmit =
          value -> {
            activeForms.remove(uuid, token);
            onSubmit.accept(value);
          };
      Runnable trackedClose =
          () -> {
            activeForms.remove(uuid, token);
            onClose.run();
          };
      try {
        if (!provider.supports(player)) continue;
        activeForms.put(uuid, token);
        boolean accepted = false;
        try {
          accepted = provider.sendTextInputForm(player, form, trackedSubmit, trackedClose);
        } finally {
          // A fatal Error bypasses the catch below; never leave a dangling ownership token.
          if (!accepted) activeForms.remove(uuid, token);
        }
        if (accepted) {
          return Optional.of(() -> closeIfOwned(uuid, token, provider, player));
        }
      } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
        debug("sendTextInputForm()", provider, player, e);
      }
    }
    return Optional.empty();
  }

  /**
   * Closes the form only when {@code token} is still the player's registered form; a completed,
   * superseded, or already-closed form makes the handle a no-op.
   */
  private void closeIfOwned(UUID uuid, Object token, BedrockFormProvider provider, Player player) {
    if (activeForms.remove(uuid, token)) {
      safeClose(provider, player);
    }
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

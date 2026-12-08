package dev.cyr1en.promptpaper.hook.capability;

import dev.cyr1en.promptpaper.util.PluginLogger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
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
 * never dismiss a newer form. Sends and ownership updates are serialized per player through a
 * ref-counted {@link ReentrantLock} map so wire order and ownership order always agree; the lock is
 * reentrant, so synchronous submit/close callbacks may safely send follow-up forms or run close
 * handles on the same thread. Callbacks fired synchronously on the sending thread while {@code
 * provider.sendTextInputForm} runs are deferred until after the per-player lock is released, so a
 * follow-up send targeting a different player can never deadlock across two player locks.
 */
public final class BedrockFormService {

  private final Supplier<List<BedrockFormProvider>> providersSupplier;
  private final Supplier<PluginLogger> loggerSupplier;
  private final ConcurrentHashMap<UUID, Object> activeForms = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<UUID, PlayerLock> playerLocks = new ConcurrentHashMap<>();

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
    var sendingThread = Thread.currentThread();
    List<Runnable> deferredCallbacks = null;
    BedrockFormProvider acceptedProvider = null;
    Optional<Runnable> result = Optional.empty();
    var playerLock = acquirePlayerLock(uuid);
    try {
      for (var provider : providersSupplier.get()) {
        try {
          if (!provider.supports(player)) continue;
          var completed = new AtomicBoolean();
          var token = new Object();
          var deferring = new boolean[] {true};
          var attemptCallbacks = new ArrayList<Runnable>(1);
          Consumer<String> trackedSubmit =
              value -> {
                completed.set(true);
                activeForms.remove(uuid, token);
                if (Thread.currentThread() == sendingThread && deferring[0]) {
                  attemptCallbacks.add(() -> onSubmit.accept(value));
                } else {
                  onSubmit.accept(value);
                }
              };
          Runnable trackedClose =
              () -> {
                completed.set(true);
                activeForms.remove(uuid, token);
                if (Thread.currentThread() == sendingThread && deferring[0]) {
                  attemptCallbacks.add(onClose);
                } else {
                  onClose.run();
                }
              };
          // The previous owner's token stays registered until a replacement is actually
          // accepted: a rejected or throwing send must never strand the still-open form.
          var previousOwner = activeForms.get(uuid);
          boolean accepted;
          try {
            accepted = provider.sendTextInputForm(player, form, trackedSubmit, trackedClose);
          } finally {
            deferring[0] = false;
          }
          if (accepted) {
            activeForms.compute(
                uuid,
                (key, owner) -> {
                  if (!completed.get()) return token;
                  // Synchronous callback already completed this form (and may have sent a
                  // follow-up); only clear the previous owner when nothing superseded it.
                  return owner == previousOwner ? null : owner;
                });
            // A callback racing after compute read completed == false may have installed its
            // own token; make sure ours never survives a completed form.
            if (completed.get()) {
              activeForms.remove(uuid, token);
            }
            if (!attemptCallbacks.isEmpty()) {
              deferredCallbacks = attemptCallbacks;
              acceptedProvider = provider;
            }
            result = Optional.of(() -> closeIfOwned(uuid, token, provider, player));
            break;
          }
        } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
          debug("sendTextInputForm()", provider, player, e);
        }
      }
    } finally {
      releasePlayerLock(uuid, playerLock);
    }
    if (deferredCallbacks != null) {
      for (var callback : deferredCallbacks) {
        try {
          callback.run();
        } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
          debug("deferred callback", acceptedProvider, player, e);
        }
      }
    }
    return result;
  }

  /**
   * Closes the form only when {@code token} is still the player's registered form; a completed,
   * superseded, or already-closed form makes the handle a no-op. Serialized with in-flight sends so
   * a stale handle can never dismiss a replacement form mid-send.
   */
  private void closeIfOwned(UUID uuid, Object token, BedrockFormProvider provider, Player player) {
    var playerLock = acquirePlayerLock(uuid);
    try {
      if (activeForms.remove(uuid, token)) {
        safeClose(provider, player);
      }
    } finally {
      releasePlayerLock(uuid, playerLock);
    }
  }

  private static final class PlayerLock {
    final ReentrantLock lock = new ReentrantLock();
    int refs;
  }

  private PlayerLock acquirePlayerLock(UUID uuid) {
    var entry =
        playerLocks.compute(
            uuid,
            (key, existing) -> {
              var lock = existing != null ? existing : new PlayerLock();
              lock.refs++;
              return lock;
            });
    try {
      entry.lock.lock();
    } catch (Throwable failure) {
      decrementPlayerLockRef(uuid, entry);
      throw failure;
    }
    return entry;
  }

  private void releasePlayerLock(UUID uuid, PlayerLock entry) {
    try {
      entry.lock.unlock();
    } finally {
      decrementPlayerLockRef(uuid, entry);
    }
  }

  private void decrementPlayerLockRef(UUID uuid, PlayerLock entry) {
    playerLocks.computeIfPresent(
        uuid,
        (key, existing) -> {
          if (existing != entry) return existing;
          existing.refs--;
          return existing.refs == 0 ? null : existing;
        });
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

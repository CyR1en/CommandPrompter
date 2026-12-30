package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptcore.session.PromptSession;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.ActiveScreenHandle;
import dev.cyr1en.promptpaper.custom.CustomScreenAdapter;
import dev.cyr1en.promptpaper.custom.CustomScreenHandle;
import dev.cyr1en.promptpaper.custom.SessionVerificationSnapshot;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.screen.playerui.PlayerUIScreen;
import dev.cyr1en.promptui.InputScreen;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongPredicate;
import java.util.stream.Collectors;
import org.bukkit.entity.Player;

/**
 * Owns the live screen attempt and retries for each player. A rejected answer replaces the screen
 * without advancing the immutable session, so the attempt token must change even on a retry.
 */
final class ScreenLifecycle {
  private final CommandPrompter plugin;
  private final PromptEngine engine;
  private final AtomicLong sequence = new AtomicLong();
  private final Map<UUID, ActiveScreenHandle> active = new ConcurrentHashMap<>();
  private final Map<UUID, Rejection> rejections = new ConcurrentHashMap<>();

  private record Rejection(PromptSession session, int count) {}

  ScreenLifecycle(CommandPrompter plugin, PromptEngine engine) {
    this.plugin = plugin;
    this.engine = engine;
  }

  SessionVerificationSnapshot nextAttempt(UUID uuid, PromptSession session) {
    return new SessionVerificationSnapshot(
        uuid,
        session.incarnation(),
        session.generation(),
        session.currentIndex(),
        sequence.incrementAndGet());
  }

  boolean link(
      SessionVerificationSnapshot snapshot, InputScreen screen, CustomScreenHandle custom) {
    if (custom != null && !custom.isActive()) return false;
    var handle =
        new ActiveScreenHandle(
            snapshot.playerUuid(),
            screen,
            snapshot.attemptToken(),
            snapshot.expectedIncarnation(),
            snapshot.expectedGeneration(),
            snapshot.promptIndex(),
            custom);
    active.put(snapshot.playerUuid(), handle);
    // An unregister racing publication either sees this handle or is observed here.
    if (custom != null && !custom.isActive()) {
      active.remove(snapshot.playerUuid(), handle);
      return false;
    }
    return true;
  }

  ActiveScreenHandle active(UUID uuid) {
    return uuid == null ? null : active.get(uuid);
  }

  // Provider shutdown is rare. Derive its snapshot from the same records that own callbacks.
  Set<UUID> playersForProvider(long providerId) {
    return active.values().stream()
        .filter(handle -> handle.isCustom() && handle.providerId() == providerId)
        .map(ActiveScreenHandle::playerUuid)
        .collect(Collectors.toUnmodifiableSet());
  }

  List<ActiveScreenHandle> customScreens(LongPredicate providers) {
    return active.values().stream()
        .filter(handle -> handle.isCustom() && providers.test(handle.providerId()))
        .toList();
  }

  /** Only called on the player's scheduler, after any hop from a screen callback. */
  PromptSession currentSession(Player player, SessionVerificationSnapshot snapshot) {
    if (!player.getUniqueId().equals(snapshot.playerUuid()) || matching(snapshot) == null) {
      return null;
    }
    var session = engine.getSession(player).orElse(null);
    if (session == null
        || !session.isActive()
        || session.incarnation() != snapshot.expectedIncarnation()
        || session.generation() != snapshot.expectedGeneration()
        || (snapshot.promptIndex() >= 0 && session.currentIndex() != snapshot.promptIndex()))
      return null;
    return session;
  }

  /**
   * Atomically consume this attempt. Also safe from a retirement callback without a live player.
   */
  InputScreen take(SessionVerificationSnapshot snapshot) {
    var handle = matching(snapshot);
    return handle != null ? take(handle) : null;
  }

  private ActiveScreenHandle matching(SessionVerificationSnapshot snapshot) {
    var handle = active.get(snapshot.playerUuid());
    if (handle == null
        || handle.attemptToken() != snapshot.attemptToken()
        || handle.incarnation() != snapshot.expectedIncarnation()
        || handle.generation() != snapshot.expectedGeneration()
        || (snapshot.promptIndex() >= 0 && handle.promptIndex() != snapshot.promptIndex())) {
      return null;
    }
    return handle;
  }

  InputScreen take(ActiveScreenHandle handle) {
    return active.remove(handle.playerUuid(), handle) ? handle.screen() : null;
  }

  InputScreen unlink(UUID uuid) {
    var handle = active.remove(uuid);
    return handle == null ? null : handle.screen();
  }

  static void invalidate(InputScreen screen, boolean detachCustomProvider) {
    if (screen instanceof TitleWrapperScreen wrapper) {
      wrapper.invalidateCallbacks();
      if (detachCustomProvider && wrapper.delegate() instanceof CustomScreenAdapter adapter) {
        adapter.teardownDetach();
      }
    } else if (detachCustomProvider && screen instanceof CustomScreenAdapter adapter) {
      adapter.teardownDetach();
    } else if (screen instanceof PlayerUIScreen playerUIScreen) {
      playerUIScreen.invalidateCallbacks();
    } else if (screen instanceof DialogPromptScreen dialogPromptScreen) {
      dialogPromptScreen.invalidateCallbacks();
    } else if (screen
        instanceof
        dev.cyr1en.promptpaper.screen.confirmation.ConfirmationPromptScreen confirmation) {
      confirmation.invalidateCallbacks();
    }
  }

  void clearRetries(UUID uuid) {
    rejections.remove(uuid);
  }

  /**
   * Always hop to the entity scheduler so a screen that answers inside open() cannot recurse. Only
   * the rejected prompt may be reopened or discarded if the scheduler retires.
   *
   * @return false when this prompt has used up all its retries
   */
  boolean retry(Player player, Runnable reopen, Runnable retired) {
    var uuid = player.getUniqueId();
    var session = engine.getSession(player).orElse(null);
    if (session == null || !session.isActive()) return true;
    var rejection =
        rejections.compute(
            uuid,
            (id, last) ->
                new Rejection(
                    session, last != null && last.session() == session ? last.count() + 1 : 1));
    if (rejection.count() > ScreenManager.MAX_CONSECUTIVE_REJECTED_ANSWERS) return false;

    Runnable discard =
        () -> {
          if (!active.containsKey(uuid) && rejections.remove(uuid, rejection)) retired.run();
        };
    try {
      var task =
          player
              .getScheduler()
              .run(
                  plugin,
                  ignored -> {
                    if (rejections.get(uuid) == rejection
                        && !active.containsKey(uuid)
                        && engine.getSession(player).orElse(null) == session) {
                      reopen.run();
                    }
                  },
                  discard);
      if (task == null) discard.run();
    } catch (Throwable t) {
      plugin
          .getPluginLogger()
          .debug("Unable to schedule the prompt again for " + uuid + ": " + t.getMessage());
      discard.run();
    }
    return true;
  }
}

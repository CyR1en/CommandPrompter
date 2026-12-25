package dev.cyr1en.promptpaper.screen;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** One entity-scheduled timeout per player. Only the current registration can fire or retire. */
final class ScreenTimeouts {
  private final Plugin plugin;
  private final Map<UUID, Timeout> pending = new ConcurrentHashMap<>();

  private static final class Timeout {
    private final AtomicReference<ScheduledTask> task = new AtomicReference<>();

    void cancel() {
      var scheduled = task.getAndSet(null);
      if (scheduled != null) scheduled.cancel();
    }
  }

  ScreenTimeouts(Plugin plugin) {
    this.plugin = plugin;
  }

  void schedule(Player player, int seconds, Runnable expired, Runnable retired) {
    var uuid = player.getUniqueId();
    var timeout = new Timeout();
    var previous = pending.put(uuid, timeout);
    if (previous != null) previous.cancel();

    Runnable discard =
        () -> {
          if (pending.remove(uuid, timeout)) retired.run();
        };
    try {
      var task =
          player
              .getScheduler()
              .runDelayed(
                  plugin,
                  ignored -> {
                    if (pending.remove(uuid, timeout)) expired.run();
                  },
                  discard,
                  seconds * 20L);
      if (task == null) {
        discard.run();
        return;
      }
      // A cancellation or retirement can happen before runDelayed returns its handle.
      timeout.task.set(task);
      if (pending.get(uuid) != timeout) timeout.cancel();
    } catch (RuntimeException failure) {
      discard.run();
    }
  }

  void cancel(UUID uuid) {
    var timeout = pending.remove(uuid);
    if (timeout != null) timeout.cancel();
  }
}

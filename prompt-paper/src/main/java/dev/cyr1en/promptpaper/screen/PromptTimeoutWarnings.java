package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.CommandPrompter;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.bukkit.entity.Player;

/** Player-scheduled reminders. Each active prompt has at most one pending reminder. */
final class PromptTimeoutWarnings {
  private final Map<UUID, Countdown> active = new ConcurrentHashMap<>();

  void start(
      CommandPrompter plugin,
      Player player,
      int timeout,
      BooleanSupplier current,
      BooleanSupplier reloading) {
    if (timeout <= 0) return;
    var seconds = plugin.getConfigLoader().getConfig().promptTimeoutWarnings();
    if (seconds.isEmpty()) return;
    var warnings = seconds.stream().filter(value -> value < timeout).iterator();
    if (!warnings.hasNext() || !current.getAsBoolean()) return;

    var countdown = new Countdown(plugin, player, current, reloading, warnings);
    var previous = active.put(player.getUniqueId(), countdown);
    if (previous != null) previous.cancel();
    countdown.schedule(timeout);
  }

  void cancel(UUID uuid) {
    var countdown = active.remove(uuid);
    if (countdown != null) countdown.cancel();
  }

  private final class Countdown {
    private final CommandPrompter plugin;
    private final Player player;
    private final UUID uuid;
    private final BooleanSupplier current;
    private final BooleanSupplier reloading;
    private final Iterator<Integer> warnings;
    private volatile ScheduledTask task;

    Countdown(
        CommandPrompter plugin,
        Player player,
        BooleanSupplier current,
        BooleanSupplier reloading,
        Iterator<Integer> warnings) {
      this.plugin = plugin;
      this.player = player;
      this.uuid = player.getUniqueId();
      this.current = current;
      this.reloading = reloading;
      this.warnings = warnings;
    }

    void schedule(int remaining) {
      if (active.get(uuid) != this) return;
      if (!warnings.hasNext()) {
        active.remove(uuid, this);
        return;
      }
      int seconds = warnings.next();
      try {
        task =
            player
                .getScheduler()
                .runDelayed(
                    plugin,
                    scheduled -> warn(scheduled, seconds),
                    () -> active.remove(uuid, this),
                    (remaining - seconds) * 20L);
        if (task == null) active.remove(uuid, this);
        else if (active.get(uuid) != this) cancel();
      } catch (RuntimeException failure) {
        // A reminder failure must never disable the actual prompt deadline.
        active.remove(uuid, this);
        plugin.getPluginLogger().debug("Unable to schedule a timeout warning for " + uuid);
      }
    }

    private void warn(ScheduledTask scheduled, int seconds) {
      if (active.get(uuid) != this || task != scheduled) return;
      if (!current.getAsBoolean() || !player.isOnline() || !plugin.isPluginActive()) {
        active.remove(uuid, this);
        return;
      }
      try {
        // Reload preparation can fail and leave this session intact. Skip this warning only.
        if (reloading.getAsBoolean()) return;
        player.sendMessage(
            plugin
                .getConfigLoader()
                .getI18n()
                .get(
                    "prompt.timeout_warning",
                    player,
                    Placeholder.of("seconds", Integer.toString(seconds))));
      } finally {
        schedule(seconds);
      }
    }

    void cancel() {
      var scheduled = task;
      if (scheduled != null) scheduled.cancel();
    }
  }
}

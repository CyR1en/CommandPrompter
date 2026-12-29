package dev.cyr1en.promptpaper.testutil;

import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/** A global scheduler whose tasks can be cancelled. */
public final class QueuedGlobalScheduler implements GlobalRegionScheduler {

  @Override
  public void execute(Plugin plugin, Runnable run) {
    run(plugin, task -> run.run());
  }

  @Override
  public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task) {
    return new QueuedTask(QueuedServerMock.GLOBAL, plugin, task, 1, 0);
  }

  @Override
  public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, long delay) {
    return new QueuedTask(QueuedServerMock.GLOBAL, plugin, task, delay, 0);
  }

  @Override
  public ScheduledTask runAtFixedRate(
      Plugin plugin, Consumer<ScheduledTask> task, long delay, long period) {
    return new QueuedTask(QueuedServerMock.GLOBAL, plugin, task, delay, period);
  }

  @Override
  public void cancelTasks(Plugin plugin) {
    Bukkit.getScheduler().cancelTasks(plugin);
  }
}

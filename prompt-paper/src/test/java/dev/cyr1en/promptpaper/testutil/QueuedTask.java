package dev.cyr1en.promptpaper.testutil;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/** A task for a later tick that can be cancelled, which those of MockBukkit cannot. */
final class QueuedTask implements ScheduledTask {
  private final Plugin plugin;
  private final boolean repeats;
  private final BukkitTask task;

  /**
   * @param thread whose thread does it: a player, or {@link QueuedServerMock#GLOBAL}
   * @param period in ticks, or 0 for a task that runs once
   */
  QueuedTask(
      Object thread, Plugin plugin, Consumer<ScheduledTask> action, long delay, long period) {
    this.plugin = plugin;
    repeats = period > 0;
    Runnable run = () -> QueuedServerMock.run(thread, () -> action.accept(this));
    task =
        repeats
            ? Bukkit.getScheduler().runTaskTimer(plugin, run, delay, period)
            : Bukkit.getScheduler().runTaskLater(plugin, run, delay);
  }

  @Override
  public Plugin getOwningPlugin() {
    return plugin;
  }

  @Override
  public boolean isRepeatingTask() {
    return repeats;
  }

  @Override
  public CancelledState cancel() {
    if (task.isCancelled()) return CancelledState.CANCELLED_ALREADY;
    task.cancel();
    return CancelledState.CANCELLED_BY_CALLER;
  }

  @Override
  public ExecutionState getExecutionState() {
    return task.isCancelled() ? ExecutionState.CANCELLED : ExecutionState.IDLE;
  }
}

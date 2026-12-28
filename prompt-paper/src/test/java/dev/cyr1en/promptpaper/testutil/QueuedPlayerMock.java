package dev.cyr1en.promptpaper.testutil;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.plugin.Plugin;
import org.mockbukkit.mockbukkit.ServerMock;

/**
 * A player whose tasks wait for the next tick, as on Paper, and are retired when they leave. Those
 * of {@link TestPlayerMock} run at once, on any thread.
 */
public final class QueuedPlayerMock extends TestPlayerMock {

  private final Tasks scheduler = new Tasks();

  public QueuedPlayerMock(ServerMock server, String name) {
    this(server, name, UUID.randomUUID());
  }

  public QueuedPlayerMock(ServerMock server, String name, UUID uuid) {
    super(server, name, uuid);
  }

  @Override
  public EntityScheduler getScheduler() {
    return scheduler;
  }

  /** The quit event comes first, as on Paper. */
  @Override
  public boolean disconnect() {
    boolean left = super.disconnect();
    scheduler.retire();
    return left;
  }

  private static final class Tasks implements EntityScheduler {
    /** What waits, and what to do instead if the player leaves first. */
    private final Map<ScheduledTask, Runnable> waiting = new LinkedHashMap<>();

    private boolean retired;

    void retire() {
      retired = true;
      var left = List.copyOf(waiting.entrySet());
      waiting.clear();
      left.forEach(
          entry -> {
            if (entry.getKey().isCancelled()) return;
            entry.getKey().cancel();
            if (entry.getValue() != null) entry.getValue().run();
          });
    }

    private synchronized ScheduledTask add(
        Plugin plugin, Consumer<ScheduledTask> task, Runnable retired, long delay, long period) {
      if (this.retired) return null;
      waiting.keySet().removeIf(ScheduledTask::isCancelled);
      Consumer<ScheduledTask> once =
          self -> {
            if (period == 0) waiting.remove(self);
            task.accept(self);
          };
      var added = new QueuedTask(plugin, once, delay, period);
      waiting.put(added, retired == null ? () -> {} : retired);
      return added;
    }

    @Override
    public boolean execute(Plugin plugin, Runnable run, Runnable retired, long delay) {
      return add(plugin, task -> run.run(), retired, Math.max(1, delay), 0) != null;
    }

    @Override
    public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task, Runnable retired) {
      return add(plugin, task, retired, 1, 0);
    }

    @Override
    public ScheduledTask runDelayed(
        Plugin plugin, Consumer<ScheduledTask> task, Runnable retired, long delay) {
      return add(plugin, task, retired, delay, 0);
    }

    @Override
    public ScheduledTask runAtFixedRate(
        Plugin plugin, Consumer<ScheduledTask> task, Runnable retired, long delay, long period) {
      return add(plugin, task, retired, delay, period);
    }
  }
}

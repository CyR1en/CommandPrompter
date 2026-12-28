package dev.cyr1en.promptpaper.testutil;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.function.Consumer;
import org.bukkit.plugin.Plugin;

/**
 * A server that does the work for its other threads in the next tick, in the order it was given.
 * With {@link QueuedPlayerMock} for the players it takes its time as Folia does, and the same steps
 * always lead to the same end.
 */
public final class QueuedServerMock extends TestServerMock {
  private final GlobalRegionScheduler global = new QueuedGlobalScheduler();

  @Override
  public GlobalRegionScheduler getGlobalRegionScheduler() {
    return global;
  }

  @Override
  public AsyncScheduler getAsyncScheduler() {
    var scheduler = mock(AsyncScheduler.class);
    when(scheduler.runNow(any(), any()))
        .thenAnswer(
            call -> {
              Consumer<ScheduledTask> task = call.getArgument(1);
              getScheduler().runTask(call.<Plugin>getArgument(0), () -> task.accept(null));
              return null;
            });
    return scheduler;
  }
}

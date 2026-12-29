package dev.cyr1en.promptpaper.testutil;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * A server that does the work for its other threads in the next tick, in the order it was given.
 * With {@link QueuedPlayerMock} for the players it takes its time as Folia does, and the same steps
 * always lead to the same end.
 */
public final class QueuedServerMock extends TestServerMock {
  static final String GLOBAL = "the global region";
  private static final String ASYNC = "an async thread";

  /**
   * What a thread did although it belongs to another one, with {@link #regions}. Folia only throws
   * for some of it, and the plugin catches that, so a test has to look here.
   */
  public final List<AssertionError> strays = new ArrayList<>();

  private final GlobalRegionScheduler global = new QueuedGlobalScheduler();
  private final boolean regions;

  /** Whose thread this is, or null for the test itself, which may do anything. */
  private Object thread;

  /** A server like Paper, where one thread owns everything. */
  public QueuedServerMock() {
    this(false);
  }

  /**
   * @param regions whether every player is in a region of their own, as can happen on Folia. What a
   *     player does has to be wrapped in {@link #as} then.
   */
  public QueuedServerMock(boolean regions) {
    this.regions = regions;
  }

  /** Does something on the thread that owns this player. */
  public void as(Player player, Runnable task) {
    on(player, task);
  }

  /** The same for the thread of the console, which owns no player. */
  public void asConsole(Runnable task) {
    on(GLOBAL, task);
  }

  static void run(Object thread, Runnable task) {
    if (Bukkit.getServer() instanceof QueuedServerMock server) server.on(thread, task);
    else task.run();
  }

  private void on(Object thread, Runnable task) {
    var before = this.thread;
    this.thread = thread;
    try {
      task.run();
    } finally {
      this.thread = before;
    }
  }

  /** Notes it if this is a thread, but not the one that owns {@code what}. */
  void needs(Object owner, String what) {
    if (!regions || thread == null || thread.equals(owner)) return;
    strays.add(new AssertionError(what + " belongs to " + owner + ", not to " + thread));
  }

  @Override
  public boolean isOwnedByCurrentRegion(Entity entity) {
    return regions ? entity.equals(thread) : super.isOwnedByCurrentRegion(entity);
  }

  @Override
  public void addPlayer(PlayerMock player) {
    on(player, () -> super.addPlayer(player));
  }

  @Override
  public boolean dispatchCommand(CommandSender sender, String commandLine) {
    needs(sender instanceof Player ? sender : GLOBAL, "/" + commandLine);
    return super.dispatchCommand(sender, commandLine);
  }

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
              getScheduler()
                  .runTask(call.<Plugin>getArgument(0), () -> on(ASYNC, () -> task.accept(null)));
              return null;
            });
    return scheduler;
  }
}

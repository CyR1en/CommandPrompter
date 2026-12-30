package dev.cyr1en.promptpaper.testutil;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

/**
 * A player whose tasks wait for the next tick, as on Paper, and are retired when they leave. Those
 * of {@link TestPlayerMock} run at once, on any thread. A {@link QueuedServerMock} with regions
 * hears of everything that other threads do with this player.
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
    var left = new AtomicBoolean();
    QueuedServerMock.run(
        this,
        () -> {
          left.set(super.disconnect());
          scheduler.retire();
        });
    return left.get();
  }

  private void needsOwner(String what) {
    if (server instanceof QueuedServerMock queued) queued.needs(this, what);
  }

  @Override
  public boolean hasPermission(String name) {
    needsOwner("the permission " + name);
    return super.hasPermission(name);
  }

  @Override
  public boolean hasPermission(Permission permission) {
    needsOwner("the permission " + permission.getName());
    return super.hasPermission(permission);
  }

  @Override
  public Location getLocation() {
    needsOwner("the location");
    return super.getLocation();
  }

  @Override
  public WorldMock getWorld() {
    needsOwner("the world");
    return super.getWorld();
  }

  /** Paper looks up whether the client listens to the channel, in a set of the player's thread. */
  @Override
  public void sendPluginMessage(Plugin source, String channel, byte[] message) {
    needsOwner("a plugin message");
    super.sendPluginMessage(source, channel, message);
  }

  @Override
  public InventoryView getOpenInventory() {
    needsOwner("the open inventory");
    return super.getOpenInventory();
  }

  @Override
  public InventoryView openInventory(Inventory inventory) {
    needsOwner("opening an inventory");
    return super.openInventory(inventory);
  }

  @Override
  public void closeInventory() {
    needsOwner("closing the inventory");
    super.closeInventory();
  }

  private final class Tasks implements EntityScheduler {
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
      var added = new QueuedTask(QueuedPlayerMock.this, plugin, once, delay, period);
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

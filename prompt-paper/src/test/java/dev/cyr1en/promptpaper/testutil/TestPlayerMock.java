package dev.cyr1en.promptpaper.testutil;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.plugin.Plugin;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** PlayerMock with the Paper entity scheduler methods implemented. */
public class TestPlayerMock extends PlayerMock {

  private final EntityScheduler scheduler = new MockEntityScheduler();
  private Consumer<byte[]> connection = message -> {};

  public TestPlayerMock(ServerMock server, String name) {
    super(server, name);
  }

  public TestPlayerMock(ServerMock server, String name, UUID uuid) {
    super(server, name, uuid);
  }

  @Override
  public EntityScheduler getScheduler() {
    return scheduler;
  }

  /** Says who gets the plugin messages that are sent over this player's connection. */
  public void onPluginMessage(Consumer<byte[]> connection) {
    this.connection = connection;
  }

  @Override
  public void sendPluginMessage(Plugin source, String channel, byte[] message) {
    super.sendPluginMessage(source, channel, message);
    connection.accept(message);
  }
}

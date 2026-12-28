package dev.cyr1en.promptpaper.testutil;

import dev.cyr1en.promptnetwork.Link;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.event.player.PlayerUnregisterChannelEvent;
import org.bukkit.plugin.Plugin;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** PlayerMock with the Paper entity scheduler methods implemented. */
public class TestPlayerMock extends PlayerMock {

  private final EntityScheduler scheduler = new MockEntityScheduler();
  private Consumer<byte[]> connection = message -> {};

  /** A proxy with the proxy part tells the server that its players listen to this one. */
  private final Set<String> channels = new HashSet<>(Set.of(Link.CHANNEL));

  private boolean channelsLocked;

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

  /** As Paper does, drops what is sent on a channel that the client does not listen to. */
  @Override
  public void sendPluginMessage(Plugin source, String channel, byte[] message) {
    super.sendPluginMessage(source, channel, message);
    if (channels.contains(channel)) connection.accept(message);
  }

  /** Paper's player has this method too, although the API does not. */
  public Set<String> channels() {
    if (channelsLocked) throw new UnsupportedOperationException();
    return channels;
  }

  /** From now on this is a Paper where a plugin cannot get at them. */
  public void lockChannels() {
    channelsLocked = true;
  }

  @Override
  public Set<String> getListeningPluginChannels() {
    return Set.copyOf(channels);
  }

  /** The client says that it does not listen to this channel any more. */
  public void stopListening(String channel) {
    if (channels.remove(channel)) new PlayerUnregisterChannelEvent(this, channel).callEvent();
  }
}

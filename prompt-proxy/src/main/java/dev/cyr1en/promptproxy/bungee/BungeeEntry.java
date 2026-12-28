package dev.cyr1en.promptproxy.bungee;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptproxy.NetworkCore;
import dev.cyr1en.promptproxy.ProxyPlatform;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.ChatEvent;
import net.md_5.bungee.api.event.PlayerDisconnectEvent;
import net.md_5.bungee.api.event.PluginMessageEvent;
import net.md_5.bungee.api.event.ServerConnectedEvent;
import net.md_5.bungee.api.plugin.Command;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.event.EventHandler;

public final class BungeeEntry extends Plugin implements Listener, ProxyPlatform<ProxiedPlayer> {
  private NetworkCore<ProxiedPlayer> core;

  @Override
  public void onEnable() {
    try {
      core = new NetworkCore<>(this, getDataFolder().toPath(), null);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    getProxy().registerChannel(Link.CHANNEL);
    getProxy().getPluginManager().registerListener(this, this);
    getProxy()
        .getPluginManager()
        .registerCommand(
            this,
            new Command("cmdpproxy", NetworkCore.ADMIN) {
              @Override
              public void execute(CommandSender sender, String[] args) {
                core.admin(args).forEach(line -> sender.sendMessage(new TextComponent(line)));
              }
            });
    getLogger().info("CommandPrompter network prototype enabled on BungeeCord");
  }

  @EventHandler
  public void onServer(ServerConnectedEvent event) {
    // ServerSwitchEvent is too early: the connection is still in its configuration phase then.
    var server = event.getServer();
    core.joined(
        event.getPlayer(), server.getInfo().getName(), f -> server.sendData(Link.CHANNEL, f));
  }

  @EventHandler
  public void onQuit(PlayerDisconnectEvent event) {
    core.quit(event.getPlayer());
  }

  @EventHandler
  public void onCommand(ChatEvent event) {
    if (!event.isCommand() || !(event.getSender() instanceof ProxiedPlayer player)) return;
    var line = event.getMessage().substring(1);
    if (!core.wantsPrompt(player, line)) return;
    event.setCancelled(true);
    core.prompt(player, line);
  }

  @EventHandler
  public void onMessage(PluginMessageEvent event) {
    if (!event.getTag().equals(Link.CHANNEL)) return;
    event.setCancelled(true);
    if (event.getSender() instanceof Server
        && event.getReceiver() instanceof ProxiedPlayer player) {
      core.received(player, event.getData());
    } else {
      getLogger().warning("Dropped a network message sent by a client");
    }
  }

  @Override
  public UUID id(ProxiedPlayer player) {
    return player.getUniqueId();
  }

  @Override
  public String name(ProxiedPlayer player) {
    return player.getName();
  }

  @Override
  public ProxiedPlayer byId(UUID id) {
    return getProxy().getPlayer(id);
  }

  @Override
  public boolean allowed(ProxiedPlayer player, String permission) {
    return player.hasPermission(permission);
  }

  @Override
  public Collection<String> servers() {
    return List.copyOf(getProxy().getServers().keySet());
  }

  @Override
  public CompletionStage<Boolean> ping(String name) {
    var info = getProxy().getServerInfo(name);
    if (info == null) return CompletableFuture.completedFuture(false);
    var result = new CompletableFuture<Boolean>();
    info.ping((ping, error) -> result.complete(error == null));
    return result;
  }

  @Override
  public Collection<String> servers(ProxiedPlayer player) {
    return List.copyOf(getProxy().getServers().values()).stream()
        .filter(s -> s.canAccess(player))
        .map(s -> s.getName())
        .toList();
  }

  @Override
  public CompletionStage<List<String>> complete(ProxiedPlayer player, String line) {
    var found = new ArrayList<String>();
    getProxy().getPluginManager().dispatchCommand(player, line, found);
    return CompletableFuture.completedFuture(found);
  }

  @Override
  public boolean owns(ProxiedPlayer player, String label) {
    return getProxy().getPluginManager().isExecutableCommand(label, player);
  }

  @Override
  public CompletionStage<Boolean> run(ProxiedPlayer player, String line) {
    return CompletableFuture.completedFuture(
        getProxy().getPluginManager().dispatchCommand(player, line));
  }

  @Override
  public void runAsConsole(String line) {
    getProxy().getPluginManager().dispatchCommand(getProxy().getConsole(), line);
  }

  @Override
  public CompletionStage<Boolean> connect(ProxiedPlayer player, String name) {
    var info = getProxy().getServerInfo(name);
    if (info == null) return CompletableFuture.completedFuture(false);
    var result = new CompletableFuture<Boolean>();
    player.connect(info, (ok, error) -> result.complete(ok));
    return result;
  }

  @Override
  public void later(Runnable task, long millis) {
    getProxy().getScheduler().schedule(this, task, millis, TimeUnit.MILLISECONDS);
  }

  @Override
  public void log(String message) {
    getLogger().info(message);
  }
}

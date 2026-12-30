package dev.cyr1en.promptproxy.bungee;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptproxy.NetworkCore;
import dev.cyr1en.promptproxy.ProxyPlatform;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.ServerConnectRequest;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.ChatEvent;
import net.md_5.bungee.api.event.PlayerDisconnectEvent;
import net.md_5.bungee.api.event.PluginMessageEvent;
import net.md_5.bungee.api.event.ProxyReloadEvent;
import net.md_5.bungee.api.event.ServerConnectEvent;
import net.md_5.bungee.api.event.ServerConnectEvent.Reason;
import net.md_5.bungee.api.event.ServerConnectedEvent;
import net.md_5.bungee.api.event.ServerKickEvent;
import net.md_5.bungee.api.plugin.Command;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.api.plugin.TabExecutor;
import net.md_5.bungee.event.EventHandler;
import net.md_5.bungee.event.EventPriority;

/** The plugin on BungeeCord. */
public final class BungeeEntry extends Plugin implements Listener, ProxyPlatform<ProxiedPlayer> {
  /** Moves away from a server that kicked the player or is down. */
  private static final Set<Reason> SERVER_IS_GONE =
      Set.of(Reason.KICK_REDIRECT, Reason.SERVER_DOWN_REDIRECT);

  /** Moves that start again after they have waited. None of them waits twice. */
  private final Set<ServerConnectRequest> waited = ConcurrentHashMap.newKeySet();

  /** The finished command that this thread asks the other plugins about. Nobody typed it. */
  private final ThreadLocal<ChatEvent> finished = new ThreadLocal<>();

  /** BungeeCord's own scheduler puts a thread to sleep for every task that waits. */
  private final ScheduledExecutorService timer =
      Executors.newSingleThreadScheduledExecutor(
          task -> {
            var thread = new Thread(task, "CommandPrompter timer");
            thread.setDaemon(true);
            return thread;
          });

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
    getProxy().getPluginManager().registerCommand(this, new AdminCommand());
    core.checkFiles();
    getLogger().info("CommandPrompter network enabled on BungeeCord");
  }

  @Override
  public void onDisable() {
    timer.shutdownNow();
  }

  /**
   * BungeeCord cannot wait here, so the move starts again when it may. Whoever asked how it went
   * would hear that it was cancelled, so theirs is not held back. {@code /server} does not ask.
   */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onLeaving(ServerConnectEvent event) {
    var player = event.getPlayer();
    var request = event.getRequest();
    boolean again = request != null && waited.remove(request);
    if (again || event.isCancelled()) return;
    if (request == null
        || request.getCallback() != null
        || SERVER_IS_GONE.contains(event.getReason())) {
      core.leaves(player);
      return;
    }
    var mayLeave = core.mayLeave(player);
    if (mayLeave.getNow(false)) return;
    event.setCancelled(true);
    mayLeave.thenAccept(
        goes -> {
          if (!goes || !player.isConnected()) return;
          waited.add(request);
          player.connect(request);
        });
  }

  @EventHandler
  public void onServer(ServerConnectedEvent event) {
    // ServerSwitchEvent is too early: the connection is still in its configuration phase then.
    var server = event.getServer();
    core.joined(
        event.getPlayer(), server.getInfo().getName(), f -> server.sendData(Link.CHANNEL, f));
  }

  @EventHandler
  public void onProxyReload(ProxyReloadEvent event) {
    core.checkFiles();
  }

  @EventHandler
  public void onQuit(PlayerDisconnectEvent event) {
    core.quit(event.getPlayer());
  }

  /** connect() below reports success before the login, where a whitelist or a ban comes in. */
  @EventHandler
  public void onRefused(ServerKickEvent event) {
    if (event.getState() == ServerKickEvent.State.CONNECTING) {
      core.refused(event.getPlayer(), event.getKickedFrom().getName());
    }
  }

  /** Runs last, so a plugin that denies commands, such as one for logins, has its say first. */
  @EventHandler(priority = EventPriority.HIGHEST)
  public void onCommand(ChatEvent event) {
    if (event == finished.get()
        || event.isCancelled()
        || !event.isCommand()
        || !(event.getSender() instanceof ProxiedPlayer player)) return;
    var line = event.getMessage().substring(1);
    // BungeeCord tells them so itself. They should not have to answer anything before that.
    if (!forbidden(player, line) && core.prompt(player, line)) event.setCancelled(true);
  }

  @EventHandler
  public void onMessage(PluginMessageEvent event) {
    if (!event.getTag().equals(Link.CHANNEL)) return;
    event.setCancelled(true);
    if (event.getSender() instanceof Server
        && event.getReceiver() instanceof ProxiedPlayer player) {
      core.received(player, event.getData());
    } else if (event.getSender() instanceof ProxiedPlayer player) {
      core.clientSpoke(player);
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
  public Collection<String> players() {
    return getProxy().getPlayers().stream().map(ProxiedPlayer::getName).toList();
  }

  @Override
  public boolean online(ProxiedPlayer player) {
    return player.isConnected();
  }

  @Override
  public boolean allowed(ProxiedPlayer player, String permission) {
    return player.hasPermission(permission);
  }

  /** {@link #owns} knows whether the owner took the command away, but nothing of permissions. */
  @Override
  public boolean mayUseServerCommand(ProxiedPlayer player) {
    return owns(player, "server") && !forbidden(player, "server");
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

  /** What the owner disabled is only disabled for players. */
  @Override
  public boolean has(String label) {
    return getProxy().getPluginManager().isExecutableCommand(label, getProxy().getConsole());
  }

  /** Fires the event that BungeeCord itself only fires for what a player types. */
  @Override
  public CompletionStage<String> vet(ProxiedPlayer player, String line) {
    var event = new ChatEvent(player, player.getServer(), "/" + line);
    finished.set(event);
    getProxy().getPluginManager().callEvent(event);
    finished.remove();
    if (event.isCancelled()) return CompletableFuture.completedFuture(null);
    // Without the slash, it is something that the player says on their server.
    if (!event.isCommand()) return CompletableFuture.completedFuture("");
    var allowed = event.getMessage().substring(1);
    if (!forbidden(player, allowed)) return CompletableFuture.completedFuture(allowed);
    run(player, allowed); // which only tells them
    return CompletableFuture.completedFuture(null);
  }

  /**
   * Whether the player may not use this command of the proxy. BungeeCord then only tells them so,
   * but says that it has run the command.
   */
  private boolean forbidden(ProxiedPlayer player, String line) {
    var label = line.split(" ", 2)[0].toLowerCase(Locale.ROOT);
    return owns(player, label)
        && getProxy().getPluginManager().getCommands().stream()
            .anyMatch(c -> c.getKey().equals(label) && !c.getValue().hasPermission(player));
  }

  @Override
  public CompletionStage<Boolean> run(ProxiedPlayer player, String line) {
    return CompletableFuture.completedFuture(
        getProxy().getPluginManager().dispatchCommand(player, line));
  }

  @Override
  public CompletionStage<Boolean> runAsConsole(String line) {
    return CompletableFuture.completedFuture(
        getProxy().getPluginManager().dispatchCommand(getProxy().getConsole(), line));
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
    // Away from the timer's only thread, because a task may run a command.
    timer.schedule(
        () -> getProxy().getScheduler().runAsync(this, task), millis, TimeUnit.MILLISECONDS);
  }

  @Override
  public void warn(String message) {
    getLogger().warning(message);
  }

  private final class AdminCommand extends Command implements TabExecutor {
    AdminCommand() {
      super("cmdpproxy", NetworkCore.ADMIN);
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
      core.admin(args).forEach(line -> sender.sendMessage(new TextComponent(line)));
    }

    @Override
    public Iterable<String> onTabComplete(CommandSender sender, String[] args) {
      return NetworkCore.suggest(args);
    }
  }
}

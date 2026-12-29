package dev.cyr1en.promptproxy.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandResult;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.command.CommandExecuteEvent.InvocationInfo;
import com.velocitypowered.api.event.command.CommandExecuteEvent.SignedState;
import com.velocitypowered.api.event.command.CommandExecuteEvent.Source;
import com.velocitypowered.api.event.command.PostCommandInvocationEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent.RedirectPlayer;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent.ServerResult;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyReloadEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptproxy.NetworkCore;
import dev.cyr1en.promptproxy.ProxyPlatform;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.slf4j.Logger;

/**
 * The plugin on Velocity.
 *
 * <p>Velocity runs event handlers on a thread pool unless they say otherwise, and then two messages
 * of one connection can overtake each other. After one such handler the rest of the event stays on
 * the pool, whatever they say. So handlers that need the order also run first, which keeps them on
 * the thread of the player's connection.
 */
public final class VelocityEntry implements ProxyPlatform<Player> {
  private static final MinecraftChannelIdentifier CHANNEL =
      MinecraftChannelIdentifier.from(Link.CHANNEL);

  /** The most that Velocity passes on as if a player had typed it, with the slash. */
  private static final int LONGEST_INPUT = 256;

  private final ProxyServer server;
  private final Logger logger;
  private final NetworkCore<Player> core;

  /**
   * A finished command that runs now. A player can have several, even with the same line, because a
   * delayed command of an earlier prompt may run as well.
   */
  private static final class Running {
    final Player player;
    final String line;

    /** Whether Velocity could not make sense of this line, by the thread that last ran it. */
    final Map<Thread, Boolean> misread = new ConcurrentHashMap<>();

    Running(Player player, String line) {
      this.player = player;
      this.line = line;
    }

    /**
     * Call this as soon as the command is over. The thread that ran it notices that first, unless
     * the command was too quick, and so knows it from another one with the same line.
     */
    boolean wasMisread() {
      var here = misread.get(Thread.currentThread());
      return here != null ? here : misread.containsValue(true);
    }
  }

  private final Set<Running> running = ConcurrentHashMap.newKeySet();

  /** Where players go now because another server has turned them away. */
  private final Map<Player, RegisteredServer> redirected =
      Collections.synchronizedMap(new WeakHashMap<>());

  @Inject
  public VelocityEntry(ProxyServer server, Logger logger, @DataDirectory Path data)
      throws IOException {
    this.server = server;
    this.logger = logger;
    this.core = new NetworkCore<>(this, data, forwardingSecret());
  }

  @Subscribe
  public void onStart(ProxyInitializeEvent event) {
    server.getChannelRegistrar().register(CHANNEL);
    var commands = server.getCommandManager();
    commands.register(commands.metaBuilder("cmdpproxy").plugin(this).build(), new AdminCommand());
    core.checkFiles();
    logger.info("CommandPrompter network enabled on Velocity");
  }

  @Subscribe
  public void onProxyReload(ProxyReloadEvent event) {
    core.checkFiles();
  }

  /** Runs last, so a move that another plugin cancels does not take the place of one that waits. */
  @Subscribe(order = PostOrder.CUSTOM, priority = Short.MIN_VALUE, async = false)
  public EventTask onLeaving(ServerPreConnectEvent event) {
    if (!event.getResult().isAllowed()) return null;
    var player = event.getPlayer();
    boolean redirect = redirected.remove(player, event.getOriginalServer());
    // Velocity has already forgotten a server that kicked them or is down.
    if (redirect || player.getCurrentServer().isEmpty()) {
      core.leaves(player);
      return null;
    }
    var mayLeave = core.mayLeave(player);
    if (mayLeave.getNow(false)) return null;
    return EventTask.resumeWhenComplete(
        mayLeave.thenAccept(
            goes -> {
              // Velocity does not ask this again, and would connect someone who has quit.
              if (!goes || !player.isActive()) event.setResult(ServerResult.denied());
            }));
  }

  /**
   * Velocity disconnects a player whose redirect is denied, so it must neither wait nor make way.
   * Runs last, to see what the other plugins decided.
   */
  @Subscribe(order = PostOrder.CUSTOM, priority = Short.MIN_VALUE, async = false)
  public void onRefused(KickedFromServerEvent event) {
    if (event.getResult() instanceof RedirectPlayer redirect) {
      redirected.put(event.getPlayer(), redirect.getServer());
    }
  }

  @Subscribe(order = PostOrder.CUSTOM, priority = Short.MAX_VALUE, async = false)
  public void onServer(ServerPostConnectEvent event) {
    // Velocity asks nobody about a redirect to where they already are, so that one is still there.
    redirected.remove(event.getPlayer());
    event
        .getPlayer()
        .getCurrentServer()
        .ifPresent(
            s ->
                core.joined(
                    event.getPlayer(),
                    s.getServerInfo().getName(),
                    frame -> s.sendPluginMessage(CHANNEL, frame)));
  }

  @Subscribe(order = PostOrder.CUSTOM, priority = Short.MAX_VALUE, async = false)
  public void onQuit(DisconnectEvent event) {
    core.quit(event.getPlayer());
  }

  /** Runs last, so a plugin that denies commands, such as one for logins, has its say first. */
  @Subscribe(order = PostOrder.CUSTOM, priority = Short.MIN_VALUE, async = false)
  public void onCommand(CommandExecuteEvent event) {
    var result = event.getResult();
    if (event.getInvocationInfo().source() != Source.PLAYER) return;
    if (!result.isAllowed() && !result.isForwardToServer()) return;
    if (!(event.getCommandSource() instanceof Player player)) return;
    var line = result.getCommand().orElse(event.getCommand());
    if (result.isForwardToServer()) {
      core.typed(player, line);
      return;
    }
    // Velocity disconnects a player whose signed command is denied, so pass that one on as is.
    if (event.getInvocationInfo().signedState() == SignedState.SIGNED_WITH_ARGS) {
      if (core.typed(player, line)) {
        event.setResult(CommandExecuteEvent.CommandResult.forwardToServer());
      }
      return;
    }
    if (core.prompt(player, line)) {
      event.setResult(CommandExecuteEvent.CommandResult.denied());
    }
  }

  @Subscribe(order = PostOrder.CUSTOM, priority = Short.MAX_VALUE, async = false)
  public void onMessage(PluginMessageEvent event) {
    if (!event.getIdentifier().equals(CHANNEL)) return;
    // Never pass this channel through, in either direction.
    event.setResult(PluginMessageEvent.ForwardResult.handled());
    if (event.getSource() instanceof ServerConnection connection) {
      core.received(connection.getPlayer(), event.getData());
    } else if (event.getSource() instanceof Player player) {
      core.clientSpoke(player);
    }
  }

  @Override
  public UUID id(Player player) {
    return player.getUniqueId();
  }

  @Override
  public String name(Player player) {
    return player.getUsername();
  }

  @Override
  public Player byId(UUID id) {
    return server.getPlayer(id).orElse(null);
  }

  @Override
  public Collection<String> players() {
    return server.getAllPlayers().stream().map(Player::getUsername).toList();
  }

  @Override
  public boolean online(Player player) {
    return player.isActive();
  }

  @Override
  public boolean allowed(Player player, String permission) {
    return player.hasPermission(permission);
  }

  /**
   * The command itself asks for its permission, which counts as granted until someone denies it.
   * {@link #allowed} would say no to that.
   */
  @Override
  public boolean mayUseServerCommand(Player player) {
    return owns(player, "server");
  }

  @Override
  public Collection<String> servers() {
    return server.getAllServers().stream().map(s -> s.getServerInfo().getName()).toList();
  }

  @Override
  public Collection<String> servers(Player player) {
    return servers();
  }

  @Override
  public CompletionStage<Boolean> ping(String name) {
    return server
        .getServer(name)
        .map(s -> s.ping().thenApply(p -> true))
        .orElseGet(() -> CompletableFuture.completedFuture(false));
  }

  @Override
  public CompletionStage<List<String>> complete(Player player, String line) {
    return server.getCommandManager().offerSuggestions(player, line).exceptionally(e -> List.of());
  }

  @Override
  public boolean owns(Player player, String label) {
    return server.getCommandManager().hasCommand(label, player);
  }

  @Override
  public boolean has(String label) {
    return server.getCommandManager().hasCommand(label);
  }

  /** What {@code executeAsync} does before it runs a command, with the same event. */
  @Override
  public CompletionStage<String> vet(Player player, String line) {
    var how = new InvocationInfo(SignedState.UNSUPPORTED, Source.API);
    return server
        .getEventManager()
        .fire(new CommandExecuteEvent(player, line, how))
        .thenApply(
            event -> {
              var result = event.getResult();
              // It counts as not allowed too, but nobody has told the player anything.
              if (result.isForwardToServer()) return "";
              if (!result.isAllowed()) return null;
              return result.getCommand().orElse(line);
            });
  }

  @Override
  public CompletionStage<Boolean> run(Player player, String line) {
    var now = new Running(player, asRun(line));
    running.add(now);
    return server
        .getCommandManager()
        .executeImmediatelyAsync(player, line)
        .thenApply(ran -> !now.wasMisread() && (ran || handOn(player, line)))
        .whenComplete((ran, error) -> running.remove(now))
        .exceptionally(
            error -> {
              tellOfError(player);
              logger.error("A command failed", error);
              return false;
            });
  }

  /**
   * Velocity tells the player that an argument is wrong, but then says that the command has run.
   * Only here it says otherwise, on the thread that runs the command and before that is over.
   */
  @Subscribe(order = PostOrder.CUSTOM, priority = Short.MAX_VALUE, async = false)
  public void onRan(PostCommandInvocationEvent event) {
    boolean misread = event.getResult() == CommandResult.SYNTAX_ERROR;
    for (var now : running) {
      if (now.player == event.getCommandSource() && now.line.equals(asRun(event.getCommand()))) {
        now.misread.put(Thread.currentThread(), misread);
      }
    }
  }

  /**
   * The line as Velocity reads it: case matters in the arguments, but not in the command's name.
   */
  private static String asRun(String line) {
    var parts = line.trim().split(" ", 2);
    parts[0] = parts[0].toLowerCase(Locale.ENGLISH);
    return String.join(" ", parts);
  }

  /**
   * The proxy has the command, but its plugin left this line to the player's server, as with {@link
   * BrigadierCommand#FORWARD}. Velocity passes on only what somebody typed.
   */
  private boolean handOn(Player player, String line) {
    var label = line.split(" ", 2)[0];
    if (!owns(player, label)) return false;
    var typed = "/" + line;
    if (typed.length() > LONGEST_INPUT) {
      tellOfError(player);
      var name = player.getUsername();
      logger.warn("/{} of {} is too long to be passed on to their server", label, name);
      return false;
    }
    player.spoofChatInput(typed);
    return true;
  }

  /** What Velocity says when a command fails, but only to whoever typed it. */
  private static void tellOfError(Player player) {
    var text = "velocity.command.generic-error";
    player.sendMessage(Component.translatable(text, NamedTextColor.RED));
  }

  @Override
  public CompletionStage<Boolean> runAsConsole(String line) {
    return server
        .getCommandManager()
        .executeAsync(server.getConsoleCommandSource(), line)
        .exceptionally(
            error -> {
              // Velocity says so itself only if somebody typed the command.
              logger.error("A command failed", error);
              return true;
            });
  }

  @Override
  public CompletionStage<Boolean> connect(Player player, String name) {
    return server
        .getServer(name)
        // A refused connection arrives as an exception, not as an unsuccessful result.
        .map(
            s ->
                player
                    .createConnectionRequest(s)
                    .connect()
                    .handle((r, error) -> error == null && r.isSuccessful()))
        .orElseGet(() -> CompletableFuture.completedFuture(false));
  }

  @Override
  public void later(Runnable task, long millis) {
    server.getScheduler().buildTask(this, task).delay(millis, TimeUnit.MILLISECONDS).schedule();
  }

  @Override
  public void warn(String message) {
    logger.warn(message);
  }

  /** Modern forwarding already gives every server a secret. Read it where Velocity does. */
  private static String forwardingSecret() throws IOException {
    var toml = Files.readString(Path.of("velocity.toml"));
    if (!setting(toml, "player-info-forwarding-mode", "none").equalsIgnoreCase("modern"))
      return null;
    var fromEnvironment = System.getenv("VELOCITY_FORWARDING_SECRET");
    if (fromEnvironment != null && !fromEnvironment.isBlank()) return fromEnvironment;
    var file = Path.of(setting(toml, "forwarding-secret-file", "forwarding.secret"));
    return Files.exists(file) ? String.join("", Files.readAllLines(file)) : null;
  }

  private static String setting(String toml, String key, String otherwise) {
    var found = Pattern.compile("(?m)^\\s*" + key + "\\s*=\\s*[\"']([^\"']*)").matcher(toml);
    return found.find() ? found.group(1) : otherwise;
  }

  private final class AdminCommand implements SimpleCommand {
    @Override
    public void execute(Invocation invocation) {
      core.admin(invocation.arguments())
          .forEach(line -> invocation.source().sendMessage(Component.text(line)));
    }

    @Override
    public List<String> suggest(Invocation invocation) {
      return NetworkCore.suggest(invocation.arguments());
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
      // A permission plugin may give the console less than everything.
      return invocation.source() instanceof ConsoleCommandSource
          || invocation.source().hasPermission(NetworkCore.ADMIN);
    }
  }
}

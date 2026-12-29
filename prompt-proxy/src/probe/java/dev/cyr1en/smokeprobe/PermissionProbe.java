package dev.cyr1en.smokeprobe;

import com.google.inject.Inject;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.command.PostCommandInvocationEvent;
import com.velocitypowered.api.event.permission.PermissionsSetupEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Stands in for a permission plugin, because Velocity cannot give anyone a permission by itself,
 * and for others that have a say in what players do.
 *
 * <p>{@code permissions.properties} has a line for each player, and one for the {@code console},
 * with what they have. A minus in front of a permission takes it away. These lines are for the
 * other plugins:
 *
 * <ul>
 *   <li>{@code cancels}: a command that nobody may run
 *   <li>{@code passes}: a command that the proxy leaves to the player's server
 *   <li>{@code changes}: commands and what runs instead, as in {@code server a -> server b; c -> d}
 *   <li>{@code denies}: a player, and a server that they may not go to
 *   <li>{@code redirects}: where a player goes when another server turns them away
 * </ul>
 */
public final class PermissionProbe {
  private final Properties rights = new Properties();
  private final ProxyServer proxy;

  /** Both pieces of the puzzle are there, and the wrong one has been refused. */
  private final CountDownLatch met = new CountDownLatch(1), refused = new CountDownLatch(1);

  @Inject
  public PermissionProbe(ProxyServer proxy, @DataDirectory Path data) throws IOException {
    this.proxy = proxy;
    try (var file = Files.newBufferedReader(data.resolve("permissions.properties"))) {
      rights.load(file);
    }
  }

  /**
   * Adds a command that has a bug, one that leaves everything to the player's server, and a puzzle.
   * The piece "IT" fits, but "it" does not, and each of them only ends when it has met the other.
   */
  @Subscribe
  public void onStart(ProxyInitializeEvent event) {
    var commands = proxy.getCommandManager();
    SimpleCommand broken =
        invocation -> {
          throw new IllegalStateException("broken on purpose");
        };
    commands.register(commands.metaBuilder("broken").build(), broken);
    var onward =
        BrigadierCommand.literalArgumentBuilder("onward")
            .then(
                BrigadierCommand.requiredArgumentBuilder("rest", StringArgumentType.greedyString())
                    .executes(context -> BrigadierCommand.FORWARD));
    commands.register(commands.metaBuilder("onward").build(), new BrigadierCommand(onward));
    var puzzle =
        BrigadierCommand.literalArgumentBuilder("puzzle")
            .then(
                BrigadierCommand.requiredArgumentBuilder("piece", StringArgumentType.word())
                    .executes(
                        context -> {
                          if (StringArgumentType.getString(context, "piece").equals("IT")) {
                            met.countDown();
                            await(refused);
                            return Command.SINGLE_SUCCESS;
                          }
                          await(met);
                          throw CommandSyntaxException.BUILT_IN_EXCEPTIONS
                              .dispatcherUnknownArgument()
                              .create();
                        }));
    commands.register(commands.metaBuilder("puzzle").build(), new BrigadierCommand(puzzle));
  }

  private static void await(CountDownLatch other) {
    System.out.println("A piece of the puzzle waits for the other one");
    try {
      if (!other.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("it never came");
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  /** After every other plugin has heard that the piece was wrong. */
  @Subscribe(order = PostOrder.LAST, async = false)
  public void onRan(PostCommandInvocationEvent event) {
    if (event.getCommand().equals("puzzle it")) refused.countDown();
  }

  @Subscribe
  public void onCommand(CommandExecuteEvent event) {
    if (event.getCommand().equals(rights.getProperty("cancels"))) {
      event.setResult(CommandExecuteEvent.CommandResult.denied());
    }
    if (event.getCommand().equals(rights.getProperty("passes"))) {
      event.setResult(CommandExecuteEvent.CommandResult.forwardToServer());
    }
    for (var change : rights.getProperty("changes", "").split("; ")) {
      if (change.startsWith(event.getCommand() + " -> ")) {
        event.setResult(CommandExecuteEvent.CommandResult.command(change.split(" -> ")[1]));
      }
    }
  }

  @Subscribe
  public void onMove(ServerPreConnectEvent event) {
    var server = event.getOriginalServer().getServerInfo().getName();
    if ((event.getPlayer().getUsername() + " " + server).equals(rights.getProperty("denies"))) {
      event.setResult(ServerPreConnectEvent.ServerResult.denied());
    }
  }

  @Subscribe
  public void onTurnedAway(KickedFromServerEvent event) {
    proxy
        .getServer(rights.getProperty("redirects", ""))
        .map(KickedFromServerEvent.RedirectPlayer::create)
        .ifPresent(event::setResult);
  }

  @Subscribe
  public void onSetup(PermissionsSetupEvent event) {
    var name = event.getSubject() instanceof Player player ? player.getUsername() : "console";
    var said = List.of(rights.getProperty(name, "").split(" "));
    var otherwise = event.createFunction(event.getSubject());
    event.setProvider(
        subject ->
            permission -> {
              if (said.contains(permission)) return Tristate.TRUE;
              if (said.contains("-" + permission)) return Tristate.FALSE;
              return otherwise.getPermissionValue(permission);
            });
  }
}

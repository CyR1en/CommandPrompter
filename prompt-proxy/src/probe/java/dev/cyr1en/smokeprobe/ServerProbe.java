package dev.cyr1en.smokeprobe;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.Properties;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.event.ChatEvent;
import net.md_5.bungee.api.plugin.Command;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.api.plugin.TabExecutor;
import net.md_5.bungee.event.EventHandler;

/**
 * Stands in for other plugins on BungeeCord. It has a {@code /server} of its own, which does the
 * same as the one that BungeeCord brings along, but needs the permission {@code probe.server}. It
 * also has a command with a bug.
 *
 * <p>{@code others.properties} says what it does to commands:
 *
 * <ul>
 *   <li>{@code cancels}: a command that nobody may run
 *   <li>{@code passes}: a command that it turns into a chat message for the player's server
 *   <li>{@code changes}: commands and what runs instead, as in {@code server a -> server b; c -> d}
 * </ul>
 */
public final class ServerProbe extends Plugin implements Listener {
  private final Properties others = new Properties();

  @Override
  public void onEnable() {
    try (var file =
        Files.newBufferedReader(getDataFolder().toPath().resolve("others.properties"))) {
      others.load(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    var plugins = getProxy().getPluginManager();
    plugins.registerListener(this, this);
    plugins.registerCommand(this, new Broken());
    for (var command : plugins.getCommands()) {
      if (command.getKey().equals("server")) {
        plugins.registerCommand(this, new OwnServer(command.getValue()));
        return;
      }
    }
    throw new IllegalStateException("BungeeCord has no /server");
  }

  @EventHandler
  public void onCommand(ChatEvent event) {
    var line = event.getMessage().substring(1);
    if (line.equals(others.getProperty("cancels"))) event.setCancelled(true);
    if (line.equals(others.getProperty("passes"))) event.setMessage(line);
    for (var change : others.getProperty("changes", "").split("; ")) {
      if (change.startsWith(line + " -> ")) event.setMessage("/" + change.split(" -> ")[1]);
    }
  }

  private static final class Broken extends Command {
    Broken() {
      super("broken");
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
      throw new IllegalStateException("broken on purpose");
    }
  }

  private static final class OwnServer extends Command implements TabExecutor {
    private final Command original;

    OwnServer(Command original) {
      super("server", "probe.server");
      this.original = original;
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
      original.execute(sender, args);
    }

    @Override
    public Iterable<String> onTabComplete(CommandSender sender, String[] args) {
      return ((TabExecutor) original).onTabComplete(sender, args);
    }
  }
}

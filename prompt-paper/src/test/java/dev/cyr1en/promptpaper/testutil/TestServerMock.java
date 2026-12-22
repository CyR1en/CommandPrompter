package dev.cyr1en.promptpaper.testutil;

import java.util.Arrays;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.mockbukkit.mockbukkit.AsyncCatcher;
import org.mockbukkit.mockbukkit.ServerMock;

/**
 * ServerMock whose {@code dispatchCommand} only runs the command, as Paper's does. MockBukkit's own
 * also fires a PlayerCommandPreprocessEvent, which Paper fires for typed commands alone. A test can
 * also choose the Minecraft version it reports.
 */
public class TestServerMock extends ServerMock {

  private String minecraftVersion;

  /** Makes this server report another Minecraft version. */
  public void setMinecraftVersion(String minecraftVersion) {
    this.minecraftVersion = minecraftVersion;
  }

  @Override
  public String getMinecraftVersion() {
    return minecraftVersion != null ? minecraftVersion : super.getMinecraftVersion();
  }

  @Override
  public boolean dispatchCommand(CommandSender sender, String commandLine) {
    AsyncCatcher.catchOp("command dispatch");
    String[] words = commandLine.split(" ");
    Command command = getCommandMap().getCommand(words[0]);
    return command != null
        && command.execute(sender, words[0], Arrays.copyOfRange(words, 1, words.length));
  }
}

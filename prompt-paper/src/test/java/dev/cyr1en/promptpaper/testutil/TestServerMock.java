package dev.cyr1en.promptpaper.testutil;

import java.util.Arrays;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.InventoryHolder;
import org.mockbukkit.mockbukkit.AsyncCatcher;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.inventory.ChestInventoryMock;
import org.mockbukkit.mockbukkit.inventory.InventoryMock;

/**
 * ServerMock with what MockBukkit does not do as Paper does.
 *
 * <ul>
 *   <li>{@code dispatchCommand} only runs the command. MockBukkit's own also fires a
 *       PlayerCommandPreprocessEvent, which Paper fires for typed commands alone.
 *   <li>A chest inventory answers {@code getHolder(boolean)} and {@code getLocation()}.
 *   <li>A test can choose the Minecraft version it reports.
 * </ul>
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

  @Override
  public InventoryMock createInventory(InventoryHolder owner, int size) {
    return new HeldChestMock(owner, size);
  }

  @Override
  public InventoryMock createInventory(InventoryHolder owner, int size, Component title) {
    return new HeldChestMock(owner, size);
  }

  @Override
  @SuppressWarnings("deprecation")
  public InventoryMock createInventory(InventoryHolder owner, int size, String title) {
    return new HeldChestMock(owner, size);
  }

  private static final class HeldChestMock extends ChestInventoryMock {
    private HeldChestMock(InventoryHolder holder, int size) {
      super(holder, size);
    }

    @Override
    public InventoryHolder getHolder(boolean useSnapshot) {
      return getHolder();
    }

    /** Null, as for every inventory a plugin creates on Paper. */
    @Override
    public Location getLocation() {
      return null;
    }
  }
}

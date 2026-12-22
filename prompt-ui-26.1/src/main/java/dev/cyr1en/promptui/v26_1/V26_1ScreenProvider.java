package dev.cyr1en.promptui.v26_1;

import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenProvider;
import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Screen provider for every Minecraft version from 26.1 whose server internals fit the anvil code
 * in this module ({@link FrameworkAnvilScreen} and {@link AnvilInventoryImpl}).
 *
 * <p>A module is named after the first version its range covers and is built against that version.
 * A later release that leaves the internals alone is added to {@link #getSupportedVersions()}. One
 * that breaks the anvil code gets a module of its own, and the range of this one ends before it.
 */
public class V26_1ScreenProvider implements ScreenProvider {

  @Override
  public InputScreen createAnvil(JavaPlugin plugin, Player player, String text) {
    return new FrameworkAnvilScreen(plugin, player, text);
  }

  @Override
  public String getTargetVersion() {
    return "26.1";
  }

  @Override
  public List<String> getSupportedVersions() {
    return List.of("26.1", "26.2", "26.3", "26.4");
  }
}

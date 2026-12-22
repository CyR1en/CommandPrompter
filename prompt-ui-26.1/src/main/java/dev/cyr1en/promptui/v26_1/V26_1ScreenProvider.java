package dev.cyr1en.promptui.v26_1;

import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenProvider;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** MC 26.1 screen provider using the framework-backed {@link FrameworkAnvilScreen}. */
public class V26_1ScreenProvider implements ScreenProvider {

  @Override
  public InputScreen createAnvil(JavaPlugin plugin, Player player, String text) {
    return new FrameworkAnvilScreen(plugin, player, text);
  }

  @Override
  public String getTargetVersion() {
    return "26.1";
  }
}

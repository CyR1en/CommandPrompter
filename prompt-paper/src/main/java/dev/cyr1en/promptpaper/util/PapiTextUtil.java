package dev.cyr1en.promptpaper.util;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.hook.hooks.PapiHook;
import org.bukkit.entity.Player;

/** Expands trusted display text with a fallback for unavailable or failing PAPI hooks. */
public final class PapiTextUtil {

  public static final int MAX_DISPLAY_LENGTH = 1024;

  private PapiTextUtil() {}

  public static String expandForPlayer(CommandPrompter plugin, Player player, String text) {
    if (text == null || text.isEmpty() || player == null || plugin == null) return text;
    var hooks = plugin.getHookContainer();
    if (hooks == null) return text;
    var hook = hooks.getHook(PapiHook.class);
    if (hook.isEmpty()) return text;

    String expanded;
    try {
      expanded = hook.get().setPlaceholder(player, text);
    } catch (RuntimeException | LinkageError e) {
      var logger = plugin.getPluginLogger();
      if (logger != null) {
        logger.warn(
            "PlaceholderAPI display expansion failed for player %s (%s)",
            player.getName(), e.getClass().getSimpleName());
      }
      return text;
    }

    if (expanded == null) return text;
    if (expanded.length() <= MAX_DISPLAY_LENGTH) return expanded;
    var logger = plugin.getPluginLogger();
    if (logger != null) {
      logger.warn(
          "Expanded prompt display string truncated for player %s (length: %d, max: %d)",
          player.getName(), expanded.length(), MAX_DISPLAY_LENGTH);
    }
    return expanded.substring(0, MAX_DISPLAY_LENGTH);
  }
}

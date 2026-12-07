package dev.cyr1en.promptpaper.util;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.hook.capability.PlaceholderService;
import org.bukkit.entity.Player;

/** Expands trusted display text via {@link PlaceholderService} with safe fallbacks. */
public final class PapiTextUtil {

  public static final int MAX_DISPLAY_LENGTH = PlaceholderService.MAX_DISPLAY_LENGTH;

  private PapiTextUtil() {}

  public static String expandForPlayer(CommandPrompter plugin, Player player, String text) {
    if (text == null || text.isEmpty() || player == null || plugin == null) return text;
    var hooks = plugin.hooks();
    if (hooks == null) return text;
    return hooks.placeholders().expandDisplay(player, text);
  }
}

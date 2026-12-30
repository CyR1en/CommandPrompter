package dev.cyr1en.promptpaper.screen.playerui;

import java.util.UUID;
import org.bukkit.entity.Player;

/** The player a list of players is for. They may be on another server behind the proxy. */
public record Viewer(UUID id, String name) {
  public static Viewer of(Player player) {
    return new Viewer(player.getUniqueId(), player.getName());
  }
}

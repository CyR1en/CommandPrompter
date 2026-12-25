package dev.cyr1en.promptpaper.hook.capability;

import org.bukkit.entity.Player;

/** Capability for resolving external placeholders (e.g. PlaceholderAPI) for a player. */
@FunctionalInterface
public interface PlaceholderProvider {
  /** Expands placeholders in {@code text} for {@code player}, returning the expanded string. */
  String expand(Player player, String text);
}

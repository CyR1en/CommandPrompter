package dev.cyr1en.promptpaper.hook.capability;

import org.bukkit.entity.Player;

/**
 * Capability for checking whether a player is hidden by an external vanish plugin. Any thread may
 * ask, on Folia also one that does not own the player.
 */
@FunctionalInterface
public interface VanishProvider {
  /** Returns {@code true} if {@code player} is currently vanished. */
  boolean isVanished(Player player);
}

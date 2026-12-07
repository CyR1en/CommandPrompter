package dev.cyr1en.promptpaper.hook.capability;

import dev.cyr1en.promptui.AnvilItemPresentation;
import java.util.Optional;
import org.bukkit.entity.Player;

/**
 * Capability for supplying Bedrock anvil item presentation (standalone proxy patch or local Geyser
 * runtime patch) for a specific player.
 */
@FunctionalInterface
public interface AnvilPresentationProvider {
  /** Returns the active Bedrock anvil presentation for {@code player}, or empty if none applies. */
  Optional<AnvilItemPresentation> presentationFor(Player player);
}

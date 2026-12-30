package dev.cyr1en.promptpaper.screen.dialog;

import dev.cyr1en.promptpaper.engine.CommandOrigin;
import org.bukkit.entity.Player;

/**
 * Snapshot of the player and partial-command needed by the {@code d:tab} dialog to look up
 * completions at build time. Null for non-TAB dialogs.
 *
 * @param origin who wrote the command line, which decides who knows how it goes on
 */
public record DialogCompletionContext(Player player, String partialCommand, CommandOrigin origin) {
  public DialogCompletionContext(Player player, String partialCommand) {
    this(player, partialCommand, CommandOrigin.SERVER);
  }

  /** True if the context carries everything the TAB branch needs. */
  public boolean hasCompletions() {
    return player != null && partialCommand != null && !partialCommand.isEmpty();
  }
}

package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.validation.InputValidator;
import dev.cyr1en.promptpaper.validation.ValidatorSet;
import java.util.Set;
import org.bukkit.entity.Player;

/**
 * What the proxy said about the names in the answers of one prompt. Only a validator that counts
 * the whole network gets to know it.
 *
 * @param origin who wrote the command line
 * @param elsewhere the answers that are names of players on other servers
 */
record NetworkNames(CommandOrigin origin, Set<String> elsewhere) {
  InputValidator bind(
      ValidatorSet validators, String alias, Player player, CommandPrompter plugin) {
    return validators.checksNetwork(alias, origin)
        ? validators.bind(alias, player, plugin, elsewhere)
        : validators.bind(alias, player, plugin);
  }
}

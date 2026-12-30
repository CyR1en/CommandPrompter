package dev.cyr1en.promptpaper.validation;

import dev.cyr1en.promptpaper.CommandPrompter;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Validates that the input matches the name of a currently online player. Implements {@link
 * CompoundableValidator} with a configurable AND/OR type.
 *
 * <p>A vanished player counts as not online, exactly as the player picker hides them, so a typed
 * name can neither reveal nor target a vanished player.
 */
public class OnlinePlayerValidator implements InputValidator, CompoundableValidator {

  public static final Type DEFAULT_TYPE = Type.AND;
  private Type type = DEFAULT_TYPE;

  private final String alias;
  private final String messageOnFail;
  private final Player inputPlayer;
  private final CommandPrompter plugin;
  private final Set<String> elsewhere;

  public OnlinePlayerValidator(
      String alias, String messageOnFail, Player inputPlayer, CommandPrompter plugin) {
    this(alias, messageOnFail, inputPlayer, plugin, Set.of());
  }

  /**
   * @param elsewhere the inputs that are names of players on other servers, as the proxy said
   */
  public OnlinePlayerValidator(
      String alias,
      String messageOnFail,
      Player inputPlayer,
      CommandPrompter plugin,
      Set<String> elsewhere) {
    this.alias = alias;
    this.messageOnFail = messageOnFail;
    this.inputPlayer = inputPlayer;
    this.plugin = plugin;
    this.elsewhere = Set.copyOf(elsewhere);
  }

  /** Returns {@code true} if the input matches the name of an online, non-vanished player. */
  @Override
  public boolean validate(String input) {
    if (input == null || input.isBlank()) return false;
    var player = Bukkit.getPlayerExact(input);
    if (player == null) return elsewhere.contains(input);
    return player.isOnline() && !plugin.getHeadCache().isVanished(player);
  }

  @Override
  public String alias() {
    return alias;
  }

  @Override
  public String messageOnFail() {
    return messageOnFail;
  }

  @Override
  public Player inputPlayer() {
    return inputPlayer;
  }

  @Override
  public Type getType() {
    return type;
  }

  @Override
  public void setType(Type type) {
    this.type = type;
  }
}

package dev.cyr1en.promptpaper.listener;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.engine.InterceptResult;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.dispatch.CommandEventBridge;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchMode;
import dev.cyr1en.promptpaper.execution.dispatch.PrimaryDispatchRequest;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.bukkit.command.Command;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;

/**
 * Intercepts player commands at {@link EventPriority#LOWEST} to detect prompt tags in the command
 * line. If the command contains prompts, it starts a session via {@link ScreenManager} and cancels
 * the original command event so the raw command is not dispatched until all prompts are answered.
 * Commands in the {@code ignored-commands} config list and the plugin's own commands are excluded
 * from interception.
 *
 * <h2>Fail-fast cancel</h2>
 *
 * <p>When a command contains a tag form and the intercept results in {@link
 * InterceptResult.Started} or {@link InterceptResult.RejectedFailClosed}, the event is
 * <b>unconditionally cancelled</b>. This keeps literal tags, unresolved screen keys, missing
 * presets, and malformed command lines out of the underlying command dispatcher.
 *
 * <h2>Proxy commands</h2>
 *
 * <p>A proxy runs its own commands before a server sees them, so a line with a tag in it is handed
 * over as a message instead. {@link #onProxyPrompt} decides about it as about a typed one, and
 * sends it back when it is not a prompt.
 */
public class PlayerCommandListener implements Listener {

  /** What a first look at a line finds. */
  private enum Tags {
    NONE,
    SOME,
    /**
     * An unclosed quote, confirmation or item tag. It fails closed, exactly as the engine's own
     * parse would decide.
     */
    MALFORMED
  }

  private final CommandPrompter plugin;
  private final ScreenManager screenManager;
  private final PromptEngine engine;

  public PlayerCommandListener(CommandPrompter plugin, ScreenManager screenManager) {
    this(plugin, screenManager, plugin.getEngine());
  }

  public PlayerCommandListener(
      CommandPrompter plugin, ScreenManager screenManager, PromptEngine engine) {
    this.plugin = plugin;
    this.screenManager = screenManager;
    this.engine = engine;
  }

  /**
   * Checks incoming player commands for prompt tags. If the command has active prompts, starts a
   * session and cancels the event. Players with an active screen cannot run commands not in the
   * {@code allowed-while-in-prompt} list.
   */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
    if (event.isCancelled()) {
      plugin.getPluginLogger().debug("Command already cancelled, skipping");
      return;
    }
    if (CommandEventBridge.isBridgeEvent(event)) {
      // Finished prompt command, re-fired for other plugins. Never prompt it again.
      return;
    }
    var player = event.getPlayer();
    var message = event.getMessage();
    var commandLine = message.startsWith("/") ? message.substring(1) : message;
    var commandName = label(commandLine);
    var hasActiveScreen = screenManager.hasActiveScreen(player);

    plugin
        .getPluginLogger()
        .debug(
            "Command received: player="
                + player.getName()
                + " cmd="
                + commandName
                + " hasScreen="
                + hasActiveScreen);

    var pluginCommand =
        commandName.startsWith("commandprompterpaper:")
            ? commandName.substring("commandprompterpaper:".length())
            : commandName;
    if (pluginCommand.equals("commandprompter")
        || pluginCommand.equals("cmdp")
        || pluginCommand.equals("commandprompter:response")) {
      plugin.getPluginLogger().debug("Command is plugin command, not intercepting");
      return;
    }

    var config = plugin.getConfigLoader().getConfig();
    // The in-prompt block applies to every command; Ignored-Commands only skips tag interception.
    if (hasActiveScreen && !matchesCommand(config.allowedWhileInPrompt(), commandName)) {
      plugin.getPluginLogger().debug("Player has active screen, cancelling event");
      event.setCancelled(true);
    }
    if (matchesCommand(config.ignoredCommands(), commandName)) {
      plugin.getPluginLogger().debug("Command is in ignored-commands list, not intercepting");
      return;
    }
    var tags = scan(commandLine);
    if (tags != Tags.NONE) {
      if (claims(
          player,
          commandLine,
          tags,
          hasActiveScreen,
          () -> screenManager.startSession(player, commandLine))) {
        event.setCancelled(true);
      }
    } else if (hasActiveScreen && event.isCancelled()) {
      // Handle backward compatibility when a screen is already open.
      screenManager.startSession(player, commandLine);
    }
  }

  /**
   * Handles a line that the player typed and that belongs to the proxy. It goes back, to run there
   * once, unless it became a prompt or the player was already told what is wrong with it. Plugins
   * here see no command event for it, as for every other proxy command.
   */
  public void onProxyPrompt(Player player, Message.Prompt prompt) {
    var line = prompt.line();
    var tags = scan(line);
    if (tags != Tags.NONE
        && !matchesCommand(plugin.getConfigLoader().getConfig().ignoredCommands(), label(line))
        && claims(
            player,
            line,
            tags,
            screenManager.hasActiveScreen(player),
            () -> screenManager.startSession(player, line, CommandOrigin.PROXY))) {
      return;
    }
    plugin.getPluginLogger().debug("Not a prompt, sending the line back to the proxy");
    plugin
        .getPrimaryCommandDispatcher()
        .dispatch(
            new PrimaryDispatchRequest(
                player,
                line,
                DispatchMode.PLAYER,
                null,
                null,
                null,
                () -> true,
                CommandOrigin.PROXY,
                Message.Orders.NONE,
                null,
                false),
            outcome -> {
              // Nothing else belongs to it, so the player may change servers at once.
              outcome.whenOver().run();
              var key = outcome.isFailure() ? outcome.error().kind().messageKey() : null;
              if (key != null) {
                player.sendMessage(plugin.getConfigLoader().getI18n().get(key, player));
              }
            });
  }

  private static String label(String commandLine) {
    return commandLine.split(" ", 2)[0].toLowerCase(Locale.ROOT);
  }

  private Tags scan(String commandLine) {
    if (engine == null) return Tags.NONE;
    try {
      return engine.commandHasTagForm(commandLine) ? Tags.SOME : Tags.NONE;
    } catch (IllegalArgumentException e) {
      return Tags.MALFORMED;
    }
  }

  /**
   * Starts a session if the line has prompts in it.
   *
   * @param hasActiveScreen whether a prompt was open before this line
   * @param startSession starts the session for this line
   * @return whether the line must not run as it is: it became a prompt, or its tags are wrong
   */
  private boolean claims(
      Player player,
      String commandLine,
      Tags tags,
      boolean hasActiveScreen,
      Supplier<InterceptResult> startSession) {
    if (engine.isReloadInProgress()) {
      // Do not let a tagged command fall through while ReloadCommand is still tearing down
      // other players. The engine also supplies localized feedback for the rejected session.
      engine.rejectIfReloading(player);
      return true;
    }
    if (plugin.getConfigLoader().getConfig().enablePermission()
        && !player.hasPermission("promptpaper.use")) {
      plugin
          .getPluginLogger()
          .debug(
              "Command had tag form but player "
                  + player.getName()
                  + " lacks promptpaper.use, not cancelling");
      return false;
    }
    // The outcome comes back from startSession: a screen that fails to start tears the session
    // down and erases the engine's per-player record before this line runs.
    InterceptResult lastResult;
    try {
      lastResult = startSession.get();
    } catch (Throwable e) {
      screenManager.discardState(player.getUniqueId());
      plugin
          .getPluginLogger()
          .err("Prompt screen failed for " + player.getName() + ": " + e.getMessage());
      return true;
    }
    // A screen that was already open belongs to an earlier command, so only one opened by
    // this line counts as evidence that this command was intercepted.
    boolean claimed =
        tags == Tags.MALFORMED
            || (!hasActiveScreen && screenManager.hasActiveScreen(player))
            || engine.hasPresetReferences(commandLine)
            || engine.hasStructuralParseError(commandLine)
            || engine.isReloadInProgress()
            || (lastResult != null
                && (lastResult.isStarted()
                    || lastResult.isRejectedFailClosed()
                    || lastResult.isRejectedActiveSession()));
    if (claimed) plugin.getPluginLogger().debug("Command had prompts/presets/errors, claiming it");
    return claimed;
  }

  /**
   * Whether {@code commandName} is covered by a command list ({@code Ignored-Commands} or {@code
   * Allowed-Commands-In-Prompt}). It is when the label as typed or without its {@code namespace:}
   * prefix is listed, or when the label resolves through the server's command map to a command
   * whose primary name or any alias is listed, or to the same command a listed entry resolves to.
   * Listing either {@code msg} or {@code tell} therefore covers both when they are one command. A
   * label that does not resolve to a registered command is matched literally.
   */
  private boolean matchesCommand(List<String> entries, String commandName) {
    int colon = commandName.indexOf(':');
    var unqualified = colon >= 0 ? commandName.substring(colon + 1) : commandName;
    if (entries.stream()
        .anyMatch(c -> c.equalsIgnoreCase(commandName) || c.equalsIgnoreCase(unqualified))) {
      return true;
    }
    var command = resolveCommand(commandName);
    if (command == null) return false;
    for (var entry : entries) {
      if (entry.equalsIgnoreCase(command.getName())) return true;
      if (command.getAliases().stream().anyMatch(entry::equalsIgnoreCase)) return true;
      if (resolveCommand(entry) == command) return true;
    }
    return false;
  }

  private Command resolveCommand(String label) {
    if (label == null || label.isBlank()) return null;
    var server = plugin.getServer();
    var commandMap = server != null ? server.getCommandMap() : null;
    return commandMap != null ? commandMap.getCommand(label.toLowerCase(Locale.ROOT)) : null;
  }
}

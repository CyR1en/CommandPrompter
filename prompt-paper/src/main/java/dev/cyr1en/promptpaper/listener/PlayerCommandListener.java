package dev.cyr1en.promptpaper.listener;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.engine.InterceptResult;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.dispatch.CommandEventBridge;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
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
 */
public class PlayerCommandListener implements Listener {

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
    var commandName =
        (message.startsWith("/") ? message.substring(1) : message)
            .split(" ", 2)[0].toLowerCase(Locale.ROOT);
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
    var commandLine = message.startsWith("/") ? message.substring(1) : message;
    // The in-prompt block applies to every command; Ignored-Commands only skips tag interception.
    if (hasActiveScreen && !matchesCommand(config.allowedWhileInPrompt(), commandName)) {
      plugin.getPluginLogger().debug("Player has active screen, cancelling event");
      event.setCancelled(true);
    }
    if (matchesCommand(config.ignoredCommands(), commandName)) {
      plugin.getPluginLogger().debug("Command is in ignored-commands list, not intercepting");
      return;
    }
    // A malformed tag (unclosed quote, confirmation or item tag) makes the tag scan throw. It is a
    // tag form that fails closed, exactly as the engine's own parse would decide.
    boolean scanFailed = false;
    boolean hasTagForm = false;
    if (engine != null) {
      try {
        hasTagForm = engine.commandHasTagForm(commandLine);
      } catch (IllegalArgumentException e) {
        hasTagForm = true;
        scanFailed = true;
      }
    }
    if (hasTagForm && engine.isReloadInProgress()) {
      // Do not let a tagged command fall through while ReloadCommand is still tearing down
      // other players. The engine also supplies localized feedback for the rejected session.
      event.setCancelled(true);
      engine.rejectIfReloading(player);
      return;
    }

    // Cancel the event if a session starts or the command references a preset or fail-closed tag.
    if (hasTagForm) {
      var allowedToUse = !config.enablePermission() || player.hasPermission("promptpaper.use");
      if (allowedToUse) {
        // The outcome comes back from startSession: a screen that fails to start tears the session
        // down and erases the engine's per-player record before this line runs.
        InterceptResult lastResult;
        try {
          lastResult = screenManager.startSession(player, commandLine);
        } catch (Throwable e) {
          screenManager.discardState(player.getUniqueId());
          plugin
              .getPluginLogger()
              .err("Prompt screen failed for " + player.getName() + ": " + e.getMessage());
          event.setCancelled(true);
          return;
        }
        // A screen that was already open belongs to an earlier command, so only one opened by
        // this event counts as evidence that this command was intercepted.
        boolean shouldCancel =
            scanFailed
                || (!hasActiveScreen && screenManager.hasActiveScreen(player))
                || engine.hasPresetReferences(commandLine)
                || engine.hasStructuralParseError(commandLine)
                || engine.isReloadInProgress()
                || (lastResult != null
                    && (lastResult.isStarted()
                        || lastResult.isRejectedFailClosed()
                        || lastResult.isRejectedActiveSession()));
        if (shouldCancel) {
          plugin.getPluginLogger().debug("Command had prompts/presets/errors, cancelling event");
          event.setCancelled(true);
        }
      } else {
        plugin
            .getPluginLogger()
            .debug(
                "Command had tag form but player "
                    + player.getName()
                    + " lacks promptpaper.use, not cancelling");
      }
    } else if (hasActiveScreen && event.isCancelled()) {
      // Handle backward compatibility when a screen is already open.
      screenManager.startSession(player, commandLine);
      if (screenManager.hasActiveScreen(player)) {
        event.setCancelled(true);
      }
    }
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

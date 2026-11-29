package dev.cyr1en.promptpaper.listener;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.Locale;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Default Bukkit chat listener that captures player chat input when a chat-type screen is active.
 * Registered as a fallback when no {@link dev.cyr1en.promptpaper.hook.hooks.ChatListenerHook} (e.g.
 * CarbonChat) is available. Handles only Paper's {@link AsyncChatEvent}; plugins listening on the
 * legacy {@code AsyncPlayerChatEvent} or {@code PlayerChatEvent} receive the message before it.
 */
public class ChatPromptListener implements Listener {

  private final CommandPrompter plugin;
  private final ScreenManager screenManager;
  private EventPriority registeredPriority;

  public ChatPromptListener(CommandPrompter plugin, ScreenManager screenManager) {
    this.plugin = plugin;
    this.screenManager = screenManager;
  }

  /** Registers the Bukkit chat handler at the current configured priority. */
  public void refreshRegistration() {
    var priority = resolvePriority();
    if (priority == registeredPriority) return;

    if (registeredPriority != null) AsyncChatEvent.getHandlerList().unregister(this);
    plugin
        .getServer()
        .getPluginManager()
        .registerEvent(
            AsyncChatEvent.class,
            this,
            priority,
            (registeredListener, event) -> onPlayerChat((AsyncChatEvent) event),
            plugin,
            false);
    registeredPriority = priority;
  }

  /**
   * Intercepts chat messages when the player has an active chat screen, cancels the event to
   * prevent the message from reaching other listeners, and forwards the plain text the player typed
   * (not a MiniMessage serialization, which would escape {@code <} and {@code \}) to the screen
   * manager on the player's scheduler.
   */
  public void onPlayerChat(AsyncChatEvent event) {
    var player = event.getPlayer();
    plugin
        .getPluginLogger()
        .debug(
            "Chat event: player="
                + player.getName()
                + " cancelled="
                + event.isCancelled()
                + " hasChatScreen="
                + screenManager.hasChatScreen(player));
    if (event.isCancelled()) return;
    if (!screenManager.hasChatScreen(player)) return;
    event.setCancelled(true);
    var message = event.message();
    plugin.getPluginLogger().debug("Chat input captured for " + player.getName());
    screenManager.handleChatInput(
        player, PlainTextComponentSerializer.plainText().serialize(message));
  }

  /**
   * Returns the {@link EventPriority} configured for chat response listeners, falling back to
   * {@link EventPriority#LOWEST} on parse failure.
   */
  public EventPriority resolvePriority() {
    var configPriority = plugin.getConfigLoader().getPromptConfig().responseListenerPriority();
    try {
      return EventPriority.valueOf(configPriority.trim().toUpperCase(Locale.ROOT));
    } catch (Exception e) {
      var logger = plugin.getPluginLogger();
      if (logger != null) {
        logger.warn(
            "Invalid TextPrompt.Response-Listener-Priority '%s', using LOWEST", configPriority);
      }
      return EventPriority.LOWEST;
    }
  }
}

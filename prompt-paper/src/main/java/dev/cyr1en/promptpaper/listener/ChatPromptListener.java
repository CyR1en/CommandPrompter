package dev.cyr1en.promptpaper.listener;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerChatEvent;

/**
 * Default Bukkit chat listener that captures player chat input when a chat-type screen is active.
 * Registered as a fallback when no {@link dev.cyr1en.promptpaper.hook.capability.ChatInputProvider}
 * (e.g. CarbonChat) is available. Answers are taken on Paper's {@link AsyncChatEvent}.
 *
 * <h2>Legacy chat events</h2>
 *
 * <p>When any plugin listens on the legacy {@link AsyncPlayerChatEvent} or {@link PlayerChatEvent},
 * Paper fires {@code AsyncPlayerChatEvent} before the modern event, so those plugins would see an
 * answer before it is hidden. A legacy listener of any plugin also makes Paper run its legacy chat
 * pipeline for every chat message, so this class registers its own {@link EventPriority#LOWEST}
 * legacy handler only once another plugin already listens on a legacy event: checked when the
 * listener is set up and again each time a chat prompt opens ({@link
 * #registerLegacyHandlerIfNeeded}). Once registered, it stays registered. It takes the answer,
 * cancels the event and clears its recipients; the modern handler then skips that message.
 *
 * <p>Accepted gap: a plugin that registers its legacy listener while a chat prompt is already open
 * is not detected until the next chat prompt opens, so it can see that prompt's answer. Chat
 * prompts are not meant for secrets.
 */
public class ChatPromptListener implements Listener {

  private final CommandPrompter plugin;
  private final ScreenManager screenManager;
  private EventPriority registeredPriority;
  private volatile boolean legacyRegistered;

  /**
   * The player whose current message the legacy handler took as an answer. Paper fires the legacy
   * and the modern event for one message on the same thread, legacy first.
   */
  private final ThreadLocal<UUID> legacyCaptured = new ThreadLocal<>();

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
   * Registers the legacy {@link AsyncPlayerChatEvent} handler when another plugin already listens
   * on {@code AsyncPlayerChatEvent} or {@code PlayerChatEvent}, the two lists that make Paper run
   * its legacy chat pipeline. Does nothing when it is already registered or no other plugin
   * listens.
   *
   * @return whether the legacy handler is registered after this call
   */
  public synchronized boolean registerLegacyHandlerIfNeeded() {
    if (legacyRegistered) return true;
    if (!otherPluginListens(AsyncPlayerChatEvent.getHandlerList())
        && !otherPluginListens(PlayerChatEvent.getHandlerList())) {
      return false;
    }
    plugin
        .getServer()
        .getPluginManager()
        .registerEvent(
            AsyncPlayerChatEvent.class,
            this,
            EventPriority.LOWEST,
            (registeredListener, event) -> {
              if (event instanceof AsyncPlayerChatEvent chat) onLegacyChat(chat);
            },
            plugin,
            false);
    legacyRegistered = true;
    plugin
        .getPluginLogger()
        .debug("Another plugin listens on legacy chat events; legacy handler on");
    return true;
  }

  private boolean otherPluginListens(HandlerList handlers) {
    return Arrays.stream(handlers.getRegisteredListeners())
        .anyMatch(registration -> registration.getPlugin() != plugin);
  }

  /**
   * Takes the message as the answer when the player has an open chat prompt: cancels the event and
   * clears its recipients, so legacy listeners that respect cancellation never see it, and marks it
   * so the modern handler does not take it again.
   */
  public void onLegacyChat(AsyncPlayerChatEvent event) {
    legacyCaptured.remove();
    if (event.isCancelled()) return;
    var player = event.getPlayer();
    if (!screenManager.hasChatScreen(player)) return;
    event.setCancelled(true);
    try {
      event.getRecipients().clear();
    } catch (UnsupportedOperationException ignored) {
      // A plugin replaced the recipients with an unmodifiable set; the cancel still hides it.
    }
    legacyCaptured.set(player.getUniqueId());
    plugin.getPluginLogger().debug("Legacy chat input captured for " + player.getName());
    screenManager.handleChatInput(player, event.getMessage());
  }

  /**
   * Intercepts chat messages when the player has an active chat screen, cancels the event to
   * prevent the message from reaching other listeners, and forwards the plain text the player typed
   * (not a MiniMessage serialization, which would escape {@code <} and {@code \}) to the screen
   * manager on the player's scheduler.
   */
  public void onPlayerChat(AsyncChatEvent event) {
    var player = event.getPlayer();
    var capturedBy = legacyCaptured.get();
    if (capturedBy != null) {
      legacyCaptured.remove();
      if (capturedBy.equals(player.getUniqueId())) {
        // Already taken as the answer by the legacy handler; keep it hidden, do not take it again.
        event.setCancelled(true);
        return;
      }
    }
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

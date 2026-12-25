package dev.cyr1en.promptpaper.hook;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.hook.capability.ChatInputProvider;
import dev.cyr1en.promptpaper.listener.ChatPromptListener;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import java.util.Objects;
import org.bukkit.event.HandlerList;

/**
 * Coordinates prompt chat-input ownership between an external {@link ChatInputProvider} (such as
 * CarbonChat) and the built-in Bukkit {@link ChatPromptListener} fallback.
 *
 * <p>If an external chat provider is active at startup, the Bukkit fallback stays dormant. If that
 * external provider later detaches (e.g. its target plugin disables at runtime), the router
 * automatically activates the Bukkit fallback so open and future chat prompts keep working.
 */
public final class ChatInputRouter {

  private final CommandPrompter plugin;
  private final ScreenManager screenManager;
  private final Object lock = new Object();
  private HookManager hookManager;
  private volatile ChatPromptListener fallbackListener;
  private boolean detached;

  public ChatInputRouter(CommandPrompter plugin, ScreenManager screenManager) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    this.screenManager = Objects.requireNonNull(screenManager, "screenManager");
  }

  /** Attaches to {@code hooks}, selecting external chat input or activating Bukkit fallback. */
  public void attach(HookManager hooks) {
    Objects.requireNonNull(hooks, "hooks");
    synchronized (lock) {
      this.hookManager = hooks;
      this.detached = false;
      reconcileLocked();
    }
    hooks.addChangeListener(this::onHooksChanged);
  }

  private void onHooksChanged() {
    synchronized (lock) {
      if (detached || !plugin.isPluginActive()) return;
      reconcileLocked();
    }
  }

  private void reconcileLocked() {
    var external = hookManager.firstProvider(ChatInputProvider.class);
    if (external.isPresent()) {
      if (fallbackListener != null) {
        HandlerList.unregisterAll(fallbackListener);
        fallbackListener = null;
      }
      logInfo("Using " + external.get().name() + " for chat input");
      return;
    }
    if (fallbackListener == null) {
      var listener = new ChatPromptListener(plugin, screenManager);
      listener.refreshRegistration();
      listener.registerLegacyHandlerIfNeeded();
      fallbackListener = listener;
      logInfo("Using default Bukkit chat listener");
    }
  }

  /** Applies updated chat event priority when the Bukkit fallback listener is active. */
  public void refreshPriority() {
    synchronized (lock) {
      if (!detached && fallbackListener != null) {
        fallbackListener.refreshRegistration();
      }
    }
  }

  /**
   * Registers the fallback's legacy chat handler if another plugin now listens on legacy chat
   * events. No-op while an external {@link ChatInputProvider} owns chat input.
   */
  public void refreshLegacyHandler() {
    synchronized (lock) {
      if (!detached && fallbackListener != null) {
        fallbackListener.registerLegacyHandlerIfNeeded();
      }
    }
  }

  /** Returns {@code true} when the default Bukkit fallback chat listener is currently active. */
  public boolean isUsingFallback() {
    return fallbackListener != null;
  }

  /** Unregisters any active fallback listener and disables automatic failover during shutdown. */
  public void detach() {
    synchronized (lock) {
      detached = true;
      var toUnregister = fallbackListener;
      fallbackListener = null;
      if (toUnregister != null) {
        HandlerList.unregisterAll(toUnregister);
      }
    }
  }

  private void logInfo(String message) {
    var logger = plugin.getPluginLogger();
    if (logger != null) logger.info(message);
  }
}

package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.hook.capability.ChatInputProvider;
import java.util.ServiceConfigurationError;
import net.draycia.carbon.api.CarbonChat;
import net.draycia.carbon.api.CarbonChatProvider;
import net.draycia.carbon.api.event.events.CarbonChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;

/**
 * Integration for the CarbonChat plugin. Subscribes to CarbonChat's event bus at priority -100 to
 * capture chat input for active prompts, cancelling the event and clearing recipients. Declines
 * cleanly if CarbonChat's provider is not initialized or subscription fails so the Bukkit fallback
 * handles chat input without leaving a zombie hook registered.
 */
public final class CarbonChatHook {

  public static final String ID = "carbonchat";

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.builder(ID, "CarbonChat").activate(ctx -> activate(ctx)).build();

  private CarbonChatHook() {}

  private static boolean activate(HookContext ctx) {
    if (ctx.hasCapability(ChatInputProvider.class)) return false;
    var screenManager = ctx.plugin() != null ? ctx.plugin().getScreenManager() : null;
    if (screenManager == null) {
      logDebug(ctx, "CarbonChat skipped: ScreenManager is unavailable", null);
      return false;
    }

    var cc = resolveCarbonChat(ctx);
    if (cc == null) return false;

    try {
      logDebug(ctx, "Subscribing to CarbonChat events", null);
      var subscription =
          cc.eventHandler()
              .subscribe(
                  CarbonChatEvent.class,
                  -100,
                  false,
                  event -> {
                    var player = Bukkit.getPlayer(event.sender().uuid());
                    if (player == null || !screenManager.hasChatScreen(player)) return;
                    event.cancelled(true);
                    event.recipients().clear();
                    var msg = PlainTextComponentSerializer.plainText().serialize(event.message());
                    logDebug(
                        ctx,
                        "CarbonChat captured: player=" + player.getName() + " msg=" + msg,
                        null);
                    screenManager.handleChatInput(player, msg);
                  });
      if (subscription == null) {
        logDebug(ctx, "CarbonChat returned no subscription handle", null);
        return false;
      }
      ctx.onClose(subscription::dispose);
      ctx.provide(ChatInputProvider.class, () -> "CarbonChat");
      return true;
    } catch (ServiceConfigurationError e) {
      logDebug(ctx, "CarbonChat event API could not be configured", e);
    } catch (LinkageError e) {
      logDebug(ctx, "CarbonChat event API is unavailable", e);
    } catch (Exception e) {
      logDebug(ctx, "CarbonChat subscription failed", e);
    }
    return false;
  }

  private static CarbonChat resolveCarbonChat(HookContext ctx) {
    try {
      var cc = CarbonChatProvider.carbonChat();
      if (cc == null) {
        logDebug(ctx, "CarbonChat provider returned null", null);
        return null;
      }
      return cc;
    } catch (IllegalStateException e) {
      logDebug(ctx, "CarbonChat is not initialized", e);
    } catch (ServiceConfigurationError e) {
      logDebug(ctx, "CarbonChat provider could not be configured", e);
    } catch (LinkageError e) {
      logDebug(ctx, "CarbonChat provider is unavailable", e);
    } catch (Exception e) {
      logDebug(ctx, "CarbonChat provider lookup failed", e);
    }
    return null;
  }

  private static void logDebug(HookContext ctx, String message, Throwable failure) {
    var logger = ctx.logger();
    if (logger == null) return;
    if (failure == null) logger.debug(message);
    else logger.debug(message + ": " + failure.getMessage());
  }
}

package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.hook.capability.PlaceholderProvider;
import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.entity.Player;

/** Integration for PlaceholderAPI, exposing player-scoped placeholder expansion. */
public final class PapiHook {

  public static final String ID = "placeholderapi";

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.builder(ID, "PlaceholderAPI").activate(ctx -> activate(ctx)).build();

  private PapiHook() {}

  private static boolean activate(HookContext ctx) {
    ctx.provide(PlaceholderProvider.class, PapiHook::expand);
    return true;
  }

  private static String expand(Player player, String text) {
    if (!PlaceholderAPI.containsPlaceholders(text)) return text;
    return PlaceholderAPI.setPlaceholders(player, text);
  }
}

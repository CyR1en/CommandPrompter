package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.FilterKey;
import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.screen.playerui.Viewer;
import java.util.List;
import java.util.Objects;
import net.william278.husktowns.api.HuskTownsAPI;
import net.william278.husktowns.user.User;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Integration for the HuskTowns plugin. Provides the {@code ht} player-list filter returning all
 * online members of the viewer's current town.
 */
public final class HuskTownsHook {

  public static final String ID = "husktowns";
  public static final FilterKey.Simple TOWN = FilterKey.simple("ht", "HuskTowns");

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.builder(ID, "HuskTowns").reserves(TOWN).activate(ctx -> activate(ctx)).build();

  private HuskTownsHook() {}

  private static boolean activate(HookContext ctx) {
    ctx.provideFilter(TOWN, HuskTownsHook::sameTown);
    return true;
  }

  private static List<Player> sameTown(Viewer viewer) {
    var opt = HuskTownsAPI.getInstance().getUserTown(User.of(viewer.id(), viewer.name()));
    if (opt.isEmpty()) return List.of();
    return opt.get().town().getMembers().keySet().stream()
        .map(Bukkit::getPlayer)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }
}

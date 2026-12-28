package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.FilterKey;
import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.UUID;
import net.luckperms.api.LuckPerms;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Integration for the LuckPerms plugin. Provides {@code lpo} (players in the executing player's own
 * primary group) and {@code lpg<group>;} (players in a specific LuckPerms group). Declines cleanly
 * when the LuckPerms Bukkit service registration is unavailable.
 */
public final class LuckPermsHook {

  public static final String ID = "luckperms";
  public static final FilterKey.Simple OWN_GROUP = FilterKey.simple("lpo", "LuckPermsOwnGroup");
  public static final FilterKey.Parameterized GROUP =
      FilterKey.parameterized("lpg([^;\\s]+);", "LuckPermsGroup");

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.builder(ID, "LuckPerms")
          .reserves(OWN_GROUP, GROUP)
          .activate(ctx -> activate(ctx))
          .build();

  private LuckPermsHook() {}

  private static boolean activate(HookContext ctx) {
    var api = resolveApi(ctx);
    if (api == null) return false;

    ctx.provideFilter(
        OWN_GROUP,
        viewer -> {
          var group = getPrimaryGroup(api, viewer.id());
          return group == null ? List.of() : getPlayersWithGroup(api, group);
        },
        viewer -> {
          var group = getPrimaryGroup(api, viewer.id());
          var filter = "lpg" + group + ";";
          // LuckPerms allows a ; in the name of a group, which would start another filter.
          return group != null && GROUP.pattern().matcher(filter).matches() ? filter : null;
        });
    ctx.provideFilter(GROUP, (groupName, viewer) -> getPlayersWithGroup(api, groupName));
    return true;
  }

  private static LuckPerms resolveApi(HookContext ctx) {
    try {
      var registration = Bukkit.getServicesManager().getRegistration(LuckPerms.class);
      return registration != null ? registration.getProvider() : null;
    } catch (ServiceConfigurationError | LinkageError | RuntimeException e) {
      var logger = ctx.logger();
      if (logger != null) logger.debug("LuckPerms API service is unavailable: " + e.getMessage());
      return null;
    }
  }

  private static List<Player> getPlayersWithGroup(LuckPerms api, String groupName) {
    if (groupName == null || groupName.isBlank()) return List.of();
    if (api.getUserManager() == null) return List.of();
    return Bukkit.getOnlinePlayers().stream()
        .<Player>map(p -> p)
        .filter(p -> groupName.equals(getPrimaryGroup(api, p.getUniqueId())))
        .toList();
  }

  private static String getPrimaryGroup(LuckPerms api, UUID player) {
    var userManager = api.getUserManager();
    if (userManager == null) return null;
    var user = userManager.getUser(player);
    return user == null ? null : user.getPrimaryGroup();
  }
}

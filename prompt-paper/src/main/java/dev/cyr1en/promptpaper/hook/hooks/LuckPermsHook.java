package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.FilterKey;
import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import java.util.ServiceConfigurationError;
import java.util.UUID;
import java.util.function.Predicate;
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
        viewer -> inGroup(api, getPrimaryGroup(api, viewer.id())),
        viewer -> {
          var group = getPrimaryGroup(api, viewer.id());
          var filter = "lpg" + group + ";";
          // LuckPerms allows a ; in the name of a group, which would start another filter.
          return group != null && GROUP.pattern().matcher(filter).matches() ? filter : null;
        });
    ctx.provideFilter(GROUP, (group, viewer) -> inGroup(api, group));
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

  private static Predicate<Player> inGroup(LuckPerms api, String group) {
    if (group == null || group.isBlank()) return player -> false;
    return player -> group.equals(getPrimaryGroup(api, player.getUniqueId()));
  }

  private static String getPrimaryGroup(LuckPerms api, UUID player) {
    var userManager = api.getUserManager();
    if (userManager == null) return null;
    var user = userManager.getUser(player);
    return user == null ? null : user.getPrimaryGroup();
  }
}

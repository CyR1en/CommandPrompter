package dev.cyr1en.promptpaper.hook.hooks;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.domains.DefaultDomain;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import dev.cyr1en.promptpaper.hook.FilterKey;
import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import java.util.List;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Integration for the WorldGuard plugin. Provides {@code wgr} (players in the same region), {@code
 * wgrm<id>;} (region members), and {@code wgro<id>;} (region owners) player-list filters.
 */
public final class WorldGuardHook {

  public static final String ID = "worldguard";
  public static final FilterKey.Parameterized MEMBERS =
      FilterKey.parameterized("wgrm([^;\\s]+);", "WorldGuardRegionMembers");
  public static final FilterKey.Parameterized OWNERS =
      FilterKey.parameterized("wgro([^;\\s]+);", "WorldGuardRegionOwners");
  public static final FilterKey.Simple REGION = FilterKey.simple("wgr", "WorldGuardRegion");

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.builder(ID, "WorldGuard")
          .reserves(MEMBERS, OWNERS, REGION)
          .activate(ctx -> activate(ctx))
          .build();

  private WorldGuardHook() {}

  private static boolean activate(HookContext ctx) {
    var logger = ctx.logger();
    if (logger != null) {
      logger.debug("WorldGuard registering filters: Region, Members, Owners");
    }
    ctx.provideFilter(REGION, WorldGuardHook::sameRegion);
    ctx.provideFilter(
        MEMBERS,
        (regionId, relative) -> filterDomain(relative, regionId, ProtectedRegion::getMembers));
    ctx.provideFilter(
        OWNERS,
        (regionId, relative) -> filterDomain(relative, regionId, ProtectedRegion::getOwners));
    return true;
  }

  private static List<Player> sameRegion(Player relative) {
    var world = BukkitAdapter.adapt(relative.getWorld());
    var container = WorldGuard.getInstance().getPlatform().getRegionContainer();
    var regions = container.get(world);
    if (regions == null) return List.of();
    var loc = BukkitAdapter.adapt(relative.getLocation());
    var relativeSet = regions.getApplicableRegions(loc.toVector().toBlockPoint());
    return relative.getWorld().getPlayers().stream()
        .filter(
            p -> {
              var pLoc = BukkitAdapter.adapt(p.getLocation());
              var pSet = regions.getApplicableRegions(pLoc.toVector().toBlockPoint());
              return pSet.getRegions().stream().anyMatch(relativeSet.getRegions()::contains);
            })
        .toList();
  }

  /**
   * Extracts online players contained in a WorldGuard region's domain (members or owners). {@link
   * DefaultDomain#contains(LocalPlayer)} covers UUID, name, and group ({@code g:<group>}) entries.
   */
  private static List<Player> filterDomain(
      Player relative, String regionId, Function<ProtectedRegion, DefaultDomain> extract) {
    var container = WorldGuard.getInstance().getPlatform().getRegionContainer();
    var regions = container.get(BukkitAdapter.adapt(relative.getWorld()));
    if (regions == null) return List.of();
    var region = regions.getRegion(regionId);
    if (region == null) return List.of();
    var domain = extract.apply(region);
    var worldGuard = WorldGuardPlugin.inst();
    return Bukkit.getOnlinePlayers().stream()
        .<Player>map(p -> p)
        .filter(p -> domain.contains(worldGuard.wrapPlayer(p)))
        .toList();
  }
}

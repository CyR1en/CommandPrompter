package dev.cyr1en.promptpaper.hook.hooks;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.domains.DefaultDomain;
import com.sk89q.worldguard.protection.managers.RegionManager;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import dev.cyr1en.promptpaper.hook.FilterKey;
import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.screen.playerui.Viewer;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Location;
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
  public static final FilterKey.Simple REGION = FilterKey.onlyHere("wgr", "WorldGuardRegion");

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
        MEMBERS, (regionId, viewer) -> filterDomain(viewer, regionId, ProtectedRegion::getMembers));
    ctx.provideFilter(
        OWNERS, (regionId, viewer) -> filterDomain(viewer, regionId, ProtectedRegion::getOwners));
    return true;
  }

  private static Predicate<Player> sameRegion(Viewer viewer) {
    var here = Bukkit.getPlayer(viewer.id());
    if (here == null) return player -> false;
    var world = here.getWorld();
    var container = WorldGuard.getInstance().getPlatform().getRegionContainer();
    var regions = container.get(BukkitAdapter.adapt(world));
    if (regions == null) return player -> false;
    var around = regionsAt(regions, here.getLocation());
    return player -> {
      var location = player.getLocation();
      return world.equals(location.getWorld())
          && !Collections.disjoint(regionsAt(regions, location), around);
    };
  }

  private static Set<ProtectedRegion> regionsAt(RegionManager regions, Location location) {
    var block = BukkitAdapter.adapt(location).toVector().toBlockPoint();
    return regions.getApplicableRegions(block).getRegions();
  }

  /**
   * Matches players contained in a WorldGuard region's domain (members or owners). {@link
   * DefaultDomain#contains(LocalPlayer)} covers UUID, name, and group ({@code g:<group>}) entries.
   *
   * <p>For a viewer who is here, the region is the one in their world. For one on another server it
   * may be in any world.
   */
  private static Predicate<Player> filterDomain(
      Viewer viewer, String regionId, Function<ProtectedRegion, DefaultDomain> extract) {
    var container = WorldGuard.getInstance().getPlatform().getRegionContainer();
    var here = Bukkit.getPlayer(viewer.id());
    var domains =
        (here != null ? List.of(here.getWorld()) : Bukkit.getWorlds())
            .stream()
                .map(world -> container.get(BukkitAdapter.adapt(world)))
                .filter(Objects::nonNull)
                .map(regions -> regions.getRegion(regionId))
                .filter(Objects::nonNull)
                .map(extract)
                .toList();
    if (domains.isEmpty()) return player -> false;
    var worldGuard = WorldGuardPlugin.inst();
    return player -> {
      var member = worldGuard.wrapPlayer(player);
      return domains.stream().anyMatch(domain -> domain.contains(member));
    };
  }
}

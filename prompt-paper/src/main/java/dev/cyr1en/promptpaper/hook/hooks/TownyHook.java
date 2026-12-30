package dev.cyr1en.promptpaper.hook.hooks;

import com.palmergames.bukkit.towny.TownyAPI;
import com.palmergames.bukkit.towny.object.Resident;
import dev.cyr1en.promptpaper.hook.FilterKey;
import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.screen.playerui.Viewer;
import java.util.Collection;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.bukkit.entity.Player;

/**
 * Integration for the Towny plugin. Provides {@code tt} (players in the same town) and {@code tn}
 * (players in the same nation) player-list filters.
 */
public final class TownyHook {

  public static final String ID = "towny";
  public static final FilterKey.Simple TOWN = FilterKey.simple("tt", "TownyTown");
  public static final FilterKey.Simple NATION = FilterKey.simple("tn", "TownyNation");

  public static final HookDescriptor DESCRIPTOR =
      HookDescriptor.builder(ID, "Towny")
          .reserves(TOWN, NATION)
          .activate(ctx -> activate(ctx))
          .build();

  private TownyHook() {}

  private static boolean activate(HookContext ctx) {
    ctx.provideFilter(TOWN, TownyHook::sameTown);
    ctx.provideFilter(NATION, TownyHook::sameNation);
    return true;
  }

  private static Predicate<Player> sameTown(Viewer viewer) {
    var resident = TownyAPI.getInstance().getResident(viewer.id());
    var town = resident == null ? null : resident.getTownOrNull();
    return town == null ? player -> false : among(town.getResidents());
  }

  private static Predicate<Player> sameNation(Viewer viewer) {
    var resident = TownyAPI.getInstance().getResident(viewer.id());
    var nation = resident == null ? null : resident.getNationOrNull();
    return nation == null ? player -> false : among(nation.getResidents());
  }

  private static Predicate<Player> among(Collection<Resident> residents) {
    var players =
        residents.stream()
            .map(Resident::getPlayer)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    return players::contains;
  }
}

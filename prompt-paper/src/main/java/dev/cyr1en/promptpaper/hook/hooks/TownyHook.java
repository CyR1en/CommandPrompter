package dev.cyr1en.promptpaper.hook.hooks;

import com.palmergames.bukkit.towny.TownyAPI;
import com.palmergames.bukkit.towny.object.Resident;
import dev.cyr1en.promptpaper.hook.FilterKey;
import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import java.util.List;
import java.util.Objects;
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

  private static List<Player> sameTown(Player relative) {
    var town = TownyAPI.getInstance().getTown(relative);
    if (town == null) return List.of();
    return town.getResidents().stream()
        .map(Resident::getPlayer)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  private static List<Player> sameNation(Player relative) {
    var nation = TownyAPI.getInstance().getNation(relative);
    if (nation == null) return List.of();
    return nation.getResidents().stream()
        .map(Resident::getPlayer)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }
}

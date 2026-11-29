package dev.cyr1en.promptpaper.hook.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Parses WorldGuard filter keys through the real {@link HeadCache#extractFilters}. Only the regex
 * and {@code reConstruct} are exercised; the WorldGuard API itself is not on the test classpath.
 */
class WorldGuardHookTest extends MockBukkitTest {

  private HeadCache cacheWithWorldGuardFilters() {
    var cache = new HeadCache(plugin, scheduler);
    new WorldGuardHook(plugin).registerFilters(cache);
    return cache;
  }

  @Test
  void twoTerminatedRegionTokensParseAsTwoFilters() throws Exception {
    var filters = cacheWithWorldGuardFilters().extractFilters("wgrmspawn;wgroshop;");

    assertEquals(
        List.of("WorldGuardRegionMembers", "WorldGuardRegionOwners"),
        filters.stream().map(CacheFilter::getConfigKey).toList());
    assertEquals("spawn", regionId(filters.get(0)));
    assertEquals("shop", regionId(filters.get(1)));
  }

  @Test
  void terminatedRegionTokenStopsAtItsSemicolon() throws Exception {
    var cache = cacheWithWorldGuardFilters();
    cache.registerFilter(new CacheFilter.SelfFilter());

    var filters = cache.extractFilters("wgrmspawn;s;");

    assertEquals("WorldGuardRegionMembers", filters.get(0).getConfigKey());
    assertEquals("spawn", regionId(filters.get(0)));
  }

  private static String regionId(CacheFilter filter) throws Exception {
    var field = filter.getClass().getDeclaredField("regionId");
    field.setAccessible(true);
    return (String) field.get(filter);
  }
}

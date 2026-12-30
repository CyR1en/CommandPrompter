package dev.cyr1en.promptpaper.hook.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.hook.HookContext;
import dev.cyr1en.promptpaper.hook.HookManager;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptpaper.screen.playerui.Viewer;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Parses WorldGuard filter keys through the real {@link HeadCache#extractFilters}. Only the regex
 * and parameter extraction are exercised; the WorldGuard API itself is not on the test classpath.
 */
class WorldGuardHookTest extends MockBukkitTest {

  private HeadCache cacheWithWorldGuardFilters() {
    var manager =
        new HookManager(
            plugin,
            List.of(WorldGuardHook.DESCRIPTOR),
            "WorldGuard"::equals,
            (l, p) -> {},
            l -> {});
    manager.enableAll();
    when(plugin.hooks()).thenReturn(manager);
    return new HeadCache(plugin, scheduler);
  }

  @Test
  void twoTerminatedRegionTokensParseAsTwoFilters() {
    var filters = cacheWithWorldGuardFilters().extractFilters("wgrmspawn;wgroshop;");

    assertEquals(
        List.of("WorldGuardRegionMembers", "WorldGuardRegionOwners"),
        filters.stream().map(CacheFilter::getConfigKey).toList());
    assertEquals(
        "spawn",
        assertInstanceOf(HookContext.ParameterizedHookFilter.class, filters.get(0)).parameter());
    assertEquals(
        "shop",
        assertInstanceOf(HookContext.ParameterizedHookFilter.class, filters.get(1)).parameter());
  }

  @Test
  void terminatedRegionTokenStopsAtItsSemicolon() {
    var cache = cacheWithWorldGuardFilters();
    cache.registerFilter(new CacheFilter.SelfFilter());

    var filters = cache.extractFilters("wgrmspawn;s;");

    assertEquals("WorldGuardRegionMembers", filters.get(0).getConfigKey());
    assertEquals(
        "spawn",
        assertInstanceOf(HookContext.ParameterizedHookFilter.class, filters.get(0)).parameter());
  }

  @Test
  void detachingWorldGuardTurnsRegionTokensIntoUnavailableFilters() {
    var manager =
        new HookManager(
            plugin,
            List.of(WorldGuardHook.DESCRIPTOR),
            "WorldGuard"::equals,
            (l, p) -> {},
            l -> {});
    manager.enableAll();
    when(plugin.hooks()).thenReturn(manager);
    var cache = new HeadCache(plugin, scheduler);

    manager.onPluginDisable("WorldGuard");

    var filters = cache.extractFilters("wgrmspawn;");
    assertEquals(1, filters.size());
    assertEquals("UnavailableHook", filters.getFirst().getConfigKey());
    var viewer = createPlayer("Viewer");
    assertFalse(filters.getFirst().matcher(Viewer.of(viewer)).test(viewer));
  }
}

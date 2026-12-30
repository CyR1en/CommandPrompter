package dev.cyr1en.promptpaper.screen.playerui;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import java.lang.reflect.Field;
import java.net.MalformedURLException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * Regression tests for the PlayerUI head-cache empty-entry bug.
 *
 * <p>Originally the cache could be left in a state where {@code size()} matched the online player
 * count but every entry was {@code Optional.empty()}, causing {@link
 * dev.cyr1en.promptpaper.screen.playerui.PlayerUIScreen} to open with no heads. Two fixes are
 * exercised here:
 *
 * <ol>
 *   <li>{@code size()} counts only non-empty entries, so the staleness check in {@code
 *       PlayerUIScreen.open()} detects a half-built cache.
 *   <li>{@code onPlayerJoin} uses {@link PlayerJoinEvent} (not {@code PlayerLoginEvent}), so the
 *       player is already in {@code Bukkit.getOnlinePlayers()} when {@code getHeadFor} runs.
 * </ol>
 */
class HeadCacheTest extends MockBukkitTest {

  private HeadCache headCache;
  private PromptConfig promptCfg;

  @BeforeEach
  void setUpHeadCache() {
    promptCfg = mock(PromptConfig.class);
    when(promptCfg.cacheDelay()).thenReturn(0);
    when(promptCfg.skullNameFormat()).thenReturn("&6%s");
    when(promptCfg.skullCustomModelData()).thenReturn(0);
    when(configLoader.getPromptConfig()).thenReturn(promptCfg);

    headCache = new HeadCache(plugin, scheduler);
  }

  @Test
  void formatNameKeepsPapiTokensAndInterpolatesTheOwner() {
    assertEquals("%server_name% - Bob", HeadCache.formatName("%server_name% - %s", "Bob"));
    assertEquals(
        "%vault_prefix%Bob%vault_suffix%",
        HeadCache.formatName("%vault_prefix%%s%vault_suffix%", "Bob"));
    assertEquals(
        "%statistic_time_played% Bob", HeadCache.formatName("%statistic_time_played% %s", "Bob"));
    assertEquals("%s_rank% Bob", HeadCache.formatName("%s_rank% %s", "Bob"));
    assertEquals("Bob-%player_health%", HeadCache.formatName("%s-%player_health%", "Bob"));
    assertEquals("Bob-%", HeadCache.formatName("%s-%%", "Bob"));
    assertEquals("Bob_%player_health%", HeadCache.formatName("%s_%player_health%", "Bob"));
    assertEquals("Bob:%player_health%", HeadCache.formatName("%s:%player_health%", "Bob"));
    assertEquals("Bob%", HeadCache.formatName("%s%%", "Bob"));
  }

  @Test
  void headNamesExpandForTheOwnerAndDoNotResubstitutePapiOutput() {
    var owner = createPlayer("Bob");
    var papi = mockPlaceholders();
    when(promptCfg.skullNameFormat()).thenReturn("%server_name% %s");
    when(papi.expand(owner, "%server_name% Bob")).thenReturn("100% %s Bob");

    var head = headCache.getHeadFor(owner).orElseThrow();
    assertEquals(
        "100% %s Bob",
        PlainTextComponentSerializer.plainText().serialize(head.getItemMeta().displayName()));
  }

  @Test
  void throwingExpansionKeepsHeadNameAndDoesNotLogItsPayload() {
    var owner = createPlayer("Bob");
    var papi = mockPlaceholders();
    var logger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    when(promptCfg.skullNameFormat()).thenReturn("%server_name% %s");
    when(papi.expand(owner, "%server_name% Bob"))
        .thenThrow(new LinkageError("private expansion payload"));

    var head = headCache.getHeadFor(owner).orElseThrow();
    assertEquals(
        "%server_name% Bob",
        PlainTextComponentSerializer.plainText().serialize(head.getItemMeta().displayName()));
    verify(logger)
        .warn("PlaceholderAPI display expansion failed for player %s (%s)", "Bob", "LinkageError");
  }

  /** On Folia, every region has a thread of its own. */
  @Test
  void othersGetTheirHeadsWhileAPlaceholderTakesItsTime() {
    var ann = createPlayer("Ann");
    var bob = createPlayer("Bob");
    var meanwhile = new ArrayList<Optional<ItemStack>>();
    whileNaming(
        bob,
        () -> {
          meanwhile.add(onAnotherThread(() -> headCache.getHeadFor(ann)));
          meanwhile.add(onAnotherThread(() -> headCache.getLastHeadOf(bob)));
        });

    assertTrue(headCache.getHeadFor(bob).isPresent());

    assertEquals(2, meanwhile.stream().filter(Optional::isPresent).count());
    assertEquals(2, headCache.size());
  }

  @Test
  void aHeadIsNotKeptIfItsPlayerLeftWhileItWasBuilt() {
    var bob = createPlayer("Bob");
    whileNaming(bob, () -> headCache.onPlayerQuit(new PlayerQuitEvent(bob, Component.empty())));

    assertTrue(headCache.getHeadFor(bob).isPresent());

    assertEquals(0, headCache.size());
  }

  @Test
  void aHeadIsNotKeptIfTheSettingsChangedWhileItWasBuilt() {
    var bob = createPlayer("Bob");
    var next = mock(PromptConfig.class);
    when(next.skullNameFormat()).thenReturn("new %s");
    whileNaming(bob, () -> when(configLoader.getPromptConfig()).thenReturn(next));

    headCache.getHeadFor(bob);

    assertEquals(0, headCache.size());
    var name = headCache.getHeadFor(bob).orElseThrow().getItemMeta().displayName();
    assertEquals("new Bob", PlainTextComponentSerializer.plainText().serialize(name));
  }

  /** Does something once, while the placeholders in this player's name are filled in. */
  private void whileNaming(Player player, Runnable task) {
    when(promptCfg.skullNameFormat()).thenReturn("%a_rank% %s");
    var done = new AtomicBoolean();
    when(mockPlaceholders().expand(any(), anyString()))
        .thenAnswer(
            call -> {
              if (call.getArgument(0) == player && !done.getAndSet(true)) task.run();
              return call.getArgument(1);
            });
  }

  private static <T> T onAnotherThread(Supplier<T> question) {
    return CompletableFuture.supplyAsync(question).orTimeout(10, TimeUnit.SECONDS).join();
  }

  @Test
  void sizeReturnsZeroForEmptyCache() {
    assertEquals(0, headCache.size());
    assertTrue(headCache.getHeads().isEmpty());
  }

  @Test
  void sizeCountsCachedHeads() {
    headCache.getHeadFor(createPlayer("CachedOne"));

    assertEquals(1, headCache.size());
    assertEquals(1, headCache.getHeads().size());
  }

  @Test
  void onPlayerJoinPopulatesCache() {
    var player = createPlayer("VisibleOne");

    headCache.onPlayerJoin(new PlayerJoinEvent(player, (Component) null));

    assertEquals(1, headCache.size());
    assertFalse(headCache.getHeads().isEmpty());
  }

  @Test
  void onPlayerQuitRemovesCachedHead() {
    var player = createPlayer("Quitter");
    headCache.onPlayerJoin(new PlayerJoinEvent(player, (Component) null));
    assertEquals(1, headCache.size());

    headCache.onPlayerQuit(
        new PlayerQuitEvent(player, (Component) null, PlayerQuitEvent.QuitReason.DISCONNECTED));

    assertEquals(0, headCache.size());
    assertTrue(headCache.getHeads().isEmpty());
  }

  @Test
  void cacheEvictsOldestEntryAtConfiguredSize() {
    when(promptCfg.cacheSize()).thenReturn(2);
    headCache = new HeadCache(plugin, scheduler);

    var eldest = createPlayer("Eldest");
    var second = createPlayer("Second");
    var third = createPlayer("Third");
    headCache.onPlayerJoin(new PlayerJoinEvent(eldest, (Component) null));
    headCache.onPlayerJoin(new PlayerJoinEvent(second, (Component) null));
    headCache.onPlayerJoin(new PlayerJoinEvent(third, (Component) null));

    assertEquals(2, headCache.size());
    assertFalse(
        readCacheMap().containsKey(eldest.getUniqueId()),
        "the eldest entry must be evicted once the cache exceeds its configured size");
    assertTrue(
        readCacheMap().containsKey(second.getUniqueId()), "the second entry must survive eviction");
    assertTrue(
        readCacheMap().containsKey(third.getUniqueId()),
        "the most recent entry must survive eviction");
  }

  @Test
  void unboundedWhenCacheSizeNotPositive() {
    when(promptCfg.cacheSize()).thenReturn(0);
    headCache = new HeadCache(plugin, scheduler);

    for (int i = 0; i < 3; i++) {
      headCache.onPlayerJoin(new PlayerJoinEvent(createPlayer("Unbounded" + i), (Component) null));
    }

    assertEquals(
        3, headCache.size(), "a non-positive Cache-Size must disable eviction (unbounded cache)");
  }

  /** A reload publishes a new PromptConfig; heads built with the old one must not be reused. */
  @Test
  void reloadedConfigRebuildsHeadsAndAppliesNewCacheSize() {
    var bob = createPlayer("Bob");
    var plain = PlainTextComponentSerializer.plainText();
    var before = headCache.getHeadFor(bob).orElseThrow();
    assertEquals("Bob", plain.serialize(before.getItemMeta().displayName()));
    for (int i = 0; i < 4; i++) headCache.getHeadFor(createPlayer("Online" + i));
    assertEquals(5, headCache.size());

    var reloaded = mock(PromptConfig.class);
    when(reloaded.skullNameFormat()).thenReturn("&a[Pick] %s");
    when(reloaded.cacheSize()).thenReturn(2);
    when(configLoader.getPromptConfig()).thenReturn(reloaded);

    var after = headCache.getHeadFor(bob).orElseThrow();
    assertEquals("[Pick] Bob", plain.serialize(after.getItemMeta().displayName()));
    for (int i = 0; i < 4; i++) headCache.getHeadFor(createPlayer("Later" + i));
    assertEquals(2, headCache.size(), "the reloaded Cache-Size must bound the cache");
  }

  @Test
  void invalidNameFormatDoesNotBreakHeadCreation() {
    when(promptCfg.skullNameFormat()).thenReturn("&6%s &7[100%]");
    var bob = createPlayer("Bob");
    var head = assertDoesNotThrow(() -> headCache.getHeadFor(bob)).orElseThrow();

    assertEquals(
        "Bob [100%]",
        PlainTextComponentSerializer.plainText().serialize(head.getItemMeta().displayName()));
    assertEquals("[Bob] 50% off", HeadCache.formatName("[%s] 50% off", "Bob"));
    assertEquals("x 100%", HeadCache.formatName("%s 100%%", "x"), "valid formats are unchanged");
  }

  @Test
  void invalidateRemovesEntry() {
    var player = createPlayer("Target");
    headCache.onPlayerJoin(new PlayerJoinEvent(player, (Component) null));
    assertEquals(1, headCache.size());

    headCache.invalidate(player);

    assertEquals(0, headCache.size());
  }

  /**
   * Regression test for the legacy code rendering bug: when {@code skullNameFormat} contains a
   * legacy {@code &}-code (e.g. {@code &6%s}), the resulting skull's display name Component must
   * carry the color — not the literal {@code &6} characters.
   */
  @Test
  void getHeadForRendersLegacyColorCode() {
    when(promptCfg.skullNameFormat()).thenReturn("&6%s");
    var player = createPlayer("GoldSkull");

    headCache.onPlayerJoin(new PlayerJoinEvent(player, (Component) null));

    Optional<ItemStack> head = headCache.getHeadFor(player);
    assertTrue(head.isPresent());
    var meta = head.get().getItemMeta();
    assertNotNull(meta);
    Component display = meta.displayName();
    assertNotNull(display, "displayName() must be set");
    Style coloredStyle = findStyleWithColor(display);
    assertNotNull(coloredStyle, "expected a style with a color in the component tree");
    assertEquals(
        NamedTextColor.GOLD, coloredStyle.color(), "&6 should render as GOLD, not literal text");
  }

  /**
   * Companion to {@link #getHeadForRendersLegacyColorCode()} — verifies that pure MiniMessage input
   * renders correctly too (no regression on the format we already supported).
   */
  @Test
  void getHeadForRendersMiniMessage() {
    when(promptCfg.skullNameFormat()).thenReturn("<gold>%s");
    var player = createPlayer("MiniSkull");

    headCache.onPlayerJoin(new PlayerJoinEvent(player, (Component) null));

    Optional<ItemStack> head = headCache.getHeadFor(player);
    assertTrue(head.isPresent());
    var meta = head.get().getItemMeta();
    assertNotNull(meta);
    Component display = meta.displayName();
    assertNotNull(display);
    Style coloredStyle = findStyleWithColor(display);
    assertNotNull(coloredStyle);
    assertEquals(NamedTextColor.GOLD, coloredStyle.color());
  }

  @Test
  void getHeadForAppliesCustomModelDataWhenNonZero() {
    when(promptCfg.skullCustomModelData()).thenReturn(42);
    var player = createPlayer("CustomModelPlayer");

    headCache.onPlayerJoin(new PlayerJoinEvent(player, (Component) null));

    Optional<ItemStack> head = headCache.getHeadFor(player);
    assertTrue(head.isPresent());
    assertNotNull(head.get().getItemMeta());
  }

  @Test
  void getHeadForAppliesSkullItemModelAndRebuildsWhenConfigSwaps() {
    installItemModelCapture();
    var logger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    when(promptCfg.skullItemModel()).thenReturn("mypack:pui/head");
    var validPlayer = createPlayer("ValidModelPlayer");

    var firstHead = headCache.getHeadFor(validPlayer).orElseThrow();
    assertEquals("mypack:pui/head", capturedItemModel(firstHead));
    org.mockito.Mockito.verify(logger, org.mockito.Mockito.never())
        .warn(org.mockito.ArgumentMatchers.anyString());

    // Simulate reload publishing a new PromptConfig instance: dropHeadsFromOldConfig() must rebuild
    // with the updated Skull-Item-Model.
    var reloadedCfg = mock(PromptConfig.class);
    when(reloadedCfg.cacheSize()).thenReturn(256);
    when(reloadedCfg.cacheDelay()).thenReturn(1);
    when(reloadedCfg.skullNameFormat()).thenReturn("&6%s");
    when(reloadedCfg.skullCustomModelData()).thenReturn(0);
    when(reloadedCfg.skullItemModel()).thenReturn("mypack:pui/head_v2");
    when(configLoader.getPromptConfig()).thenReturn(reloadedCfg);

    var reloadedHead = headCache.getHeadFor(validPlayer).orElseThrow();
    assertEquals("mypack:pui/head_v2", capturedItemModel(reloadedHead));

    // Invalid model on a mocked config still warns and leaves the item model unset.
    when(reloadedCfg.skullItemModel()).thenReturn("Bad:HeadModel");
    var badPlayer = createPlayer("BadModelPlayer");
    var badHead = headCache.getHeadFor(badPlayer).orElseThrow();
    assertNull(capturedItemModel(badHead));
    org.mockito.Mockito.verify(logger).warn(org.mockito.ArgumentMatchers.contains("Bad:HeadModel"));
  }

  /** Players can type any number of filters that do not exist. */
  @Test
  void onlyTheLastWarningsAreRemembered() {
    var logger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    for (int i = 0; i < 200; i++) headCache.warnOnce("filter " + i, "warning " + i);
    headCache.warnOnce("filter 0", "warning 0");
    verify(logger).warn("warning 0");
    headCache.warnOnce("filter 200", "warning 200");
    headCache.warnOnce("filter 0", "warning 0");
    headCache.warnOnce("filter 200", "warning 200");
    verify(logger, org.mockito.Mockito.times(2)).warn("warning 0");
    verify(logger).warn("warning 200");
  }

  @Test
  void buildCacheWaitsForAllBatchedPlayerTasksBeforeCompletion() {
    for (int i = 0; i < 26; i++) createPlayer("Batch" + i);
    var callbackCount = new AtomicInteger();

    headCache.buildCache(callbackCount::incrementAndGet);

    assertEquals(0, callbackCount.get());
    performOneTick();
    assertEquals(1, callbackCount.get());
    assertEquals(26, headCache.size());
  }

  @Test
  void getHeadForReturnsEmptyForVanishedPlayer() {
    var player = createPlayer("Ghost");
    mockVanishHook(player);

    Optional<ItemStack> head = headCache.getHeadFor(player);

    assertTrue(head.isEmpty(), "vanished players must not receive a head");
    assertEquals(0, headCache.size(), "vanished players must not be cached");
  }

  @Test
  void getHeadForAfterUnvanishCreatesHead() {
    var player = createPlayer("Phasing");
    var vanish = mockVanishHook(player);

    assertTrue(headCache.getHeadFor(player).isEmpty());

    when(vanish.isVanished(player)).thenReturn(false);

    assertTrue(
        headCache.getHeadFor(player).isPresent(),
        "an unvanished player must receive a cached head again");
    assertEquals(1, headCache.size());
  }

  @Test
  void getHeadsExcludesCachedVanishedPlayer() {
    var visible = createPlayer("Visible");
    var ghost = createPlayer("Ghost");
    headCache.onPlayerJoin(new PlayerJoinEvent(visible, (Component) null));
    headCache.onPlayerJoin(new PlayerJoinEvent(ghost, (Component) null));
    assertEquals(2, headCache.size());

    mockVanishHook(ghost);

    assertEquals(
        1,
        headCache.getHeads().size(),
        "getHeads() must exclude players that vanished after being cached");
    assertEquals(
        1,
        headCache.getHeadsSorted().size(),
        "getHeadsSorted() must exclude players that vanished after being cached");
  }

  @Test
  void buildCacheExcludesVanishedPlayers() {
    createPlayer("Visible");
    var ghost = createPlayer("Ghost");
    mockVanishHook(ghost);

    var callbackCount = new AtomicInteger();
    headCache.buildCache(callbackCount::incrementAndGet);

    assertEquals(1, callbackCount.get());
    assertEquals(1, headCache.size(), "buildCache() must not cache vanished players");
  }

  /**
   * Returns a fresh {@link HeadCache} with the built-in filters registered and no active hook
   * filters.
   */
  private HeadCache registeredHeadCache() {
    var cache = new HeadCache(plugin, scheduler);
    cache.registerBuiltInFilters();
    return cache;
  }

  @Test
  void extractFiltersParsesOrderedTokens() {
    var filters = registeredHeadCache().extractFilters("r10s");

    assertEquals(2, filters.size());
    assertTrue(
        filters.get(0) instanceof CacheFilter.RadialFilter,
        "first token must be the radial filter");
    assertTrue(
        filters.get(1) instanceof CacheFilter.SelfFilter, "second token must be the self filter");
  }

  @Test
  void extractFiltersPreservesTokenOrder() {
    var cache = registeredHeadCache();

    assertFilterClasses(
        cache.extractFilters("sr10"), CacheFilter.SelfFilter.class, CacheFilter.RadialFilter.class);
    assertFilterClasses(
        cache.extractFilters("wr10"),
        CacheFilter.WorldFilter.class,
        CacheFilter.RadialFilter.class);
    assertFilterClasses(
        cache.extractFilters("r10w"),
        CacheFilter.RadialFilter.class,
        CacheFilter.WorldFilter.class);
  }

  @Test
  void extractFiltersPrefersLongestMatch() {
    var cache = new HeadCache(plugin, scheduler);
    // Registered BEFORE the built-ins to prove longest-match beats registration order.
    var plainWgr =
        new CacheFilter(Pattern.compile("wgr"), "CustomWgr") {
          @Override
          public CacheFilter reConstruct(String promptKey) {
            return this;
          }

          @Override
          public Predicate<Player> matcher(Viewer viewer) {
            return player -> false;
          }
        };
    cache.registerFilter(plainWgr);
    cache.registerBuiltInFilters();
    var parameterizedWgrm =
        new CacheFilter(Pattern.compile("wgrm(\\S+);"), "CustomWgrm") {
          @Override
          public CacheFilter reConstruct(String promptKey) {
            return this;
          }

          @Override
          public Predicate<Player> matcher(Viewer viewer) {
            return player -> false;
          }
        };
    cache.registerFilter(parameterizedWgrm);

    var wgr = cache.extractFilters("wgr");
    assertEquals(1, wgr.size());
    assertSame(plainWgr, wgr.get(0), "the longer wgr token must win over the built-in w filter");

    var wgrm = cache.extractFilters("wgrmspawn;");
    assertEquals(1, wgrm.size());
    assertSame(
        parameterizedWgrm,
        wgrm.get(0),
        "the parameterized wgrm token must win over plain wgr despite registration order");
  }

  @Test
  void extractFiltersSkipsUnknownTokens() {
    var cache = registeredHeadCache();

    var filters = cache.extractFilters("qr10");
    assertEquals(1, filters.size(), "the unknown prefix must be skipped, not fail the parse");
    assertTrue(filters.get(0) instanceof CacheFilter.RadialFilter);

    assertTrue(
        cache.extractFilters("xyz").isEmpty(),
        "an entirely unrecognized key must yield an empty filter list");
  }

  @Test
  void absentHookKeyIsNotReadAsBuiltInFiltersAndMatchesNobody() {
    var cache = registeredHeadCache();
    var other = server.addPlayer("Other");

    for (var key : List.of("wgrmshop;", "wgroshop;", "lpgstaff;", "wgrmarena5;", "wgr", "tt")) {
      var filters = cache.extractFilters(key);
      assertEquals(1, filters.size(), key + " must be one token, not built-in w/s/r filters");
      assertFalse(
          filters.get(0) instanceof CacheFilter.WorldFilter
              || filters.get(0) instanceof CacheFilter.SelfFilter
              || filters.get(0) instanceof CacheFilter.RadialFilter,
          key + " must not be reinterpreted as a built-in filter");
      assertTrue(
          server.getOnlinePlayers().stream()
              .noneMatch(filters.getFirst().matcher(Viewer.of(other))),
          key + " cannot be evaluated without its plugin, so it must match nobody");
    }

    var combined = cache.extractFilters("r10wgrmshop;s");
    assertEquals(
        List.of("Radial", "UnavailableHook", "Self"),
        combined.stream().map(CacheFilter::getConfigKey).toList());
  }

  @Test
  void outOfRangeRadiusMeansNoLimitInsteadOfThrowing() {
    var cache = registeredHeadCache();
    var viewer = createPlayer("Viewer");
    var far = createPlayer("Far");
    far.teleport(viewer.getLocation().add(1_000_000, 0, 0));

    var filters = assertDoesNotThrow(() -> cache.extractFilters("r99999999999"));

    assertFilterClasses(filters, CacheFilter.RadialFilter.class);
    assertTrue(filters.getFirst().matcher(Viewer.of(viewer)).test(far));
  }

  /** The distance to someone in another world cannot be measured. */
  @Test
  void radialFilterSkipsPlayersInAnotherWorldInsteadOfThrowing() {
    var world = mock(World.class);
    var nether = mock(World.class);
    var viewer = mock(Player.class);
    var near = mock(Player.class);
    var moved = mock(Player.class);
    when(viewer.getLocation()).thenReturn(new Location(world, 0, 64, 0));
    when(near.getLocation()).thenReturn(new Location(world, 3, 64, 0));
    when(moved.getLocation()).thenReturn(new Location(nether, 1, 64, 0));

    var matcher = new CacheFilter.RadialFilter(10).matcher(viewer);

    assertTrue(matcher.test(viewer));
    assertTrue(matcher.test(near));
    assertFalse(assertDoesNotThrow(() -> matcher.test(moved)));
  }

  @Test
  void extractFiltersReconstructsParameters() {
    var cache = new HeadCache(plugin, scheduler);
    cache.registerFilter(new ParamCaptureFilter());
    cache.registerBuiltInFilters();

    var filters = cache.extractFilters("r10zzspawn;");

    assertEquals(2, filters.size());
    assertTrue(filters.get(0) instanceof CacheFilter.RadialFilter);
    assertTrue(
        filters.get(1) instanceof ParamCaptureFilter,
        "the custom parameterized filter must be reconstructed");
    assertEquals(
        "spawn",
        ((ParamCaptureFilter) filters.get(1)).getParam(),
        "reConstruct must extract the parameter from the exact matched token");
  }

  /** Asserts that the extracted filter list has exactly the given classes, in order. */
  @SafeVarargs
  private static void assertFilterClasses(
      List<CacheFilter> filters, Class<? extends CacheFilter>... expected) {
    assertEquals(expected.length, filters.size());
    for (int i = 0; i < expected.length; i++) {
      assertTrue(
          expected[i].isInstance(filters.get(i)),
          "index " + i + " expected " + expected[i].getSimpleName() + " but was " + filters.get(i));
    }
  }

  /**
   * Custom filter mimicking hook parameter extraction (like WorldGuardHook's RegionMembersFilter):
   * captures the {@code zz<param>;} token parameter in {@link #reConstruct}.
   */
  private static class ParamCaptureFilter extends CacheFilter {
    private final String param;

    ParamCaptureFilter() {
      this("");
    }

    ParamCaptureFilter(String param) {
      super(Pattern.compile("zz(\\S+);"), "ParamCapture", 1);
      this.param = param;
    }

    @Override
    public CacheFilter reConstruct(String promptKey) {
      var m = getRegexKey().matcher(promptKey);
      return new ParamCaptureFilter(m.find() ? m.group(1) : "");
    }

    @Override
    public Predicate<Player> matcher(Viewer viewer) {
      return player -> false;
    }

    String getParam() {
      return param;
    }
  }

  @Test
  void getHeadForUsesLivePlayerProfileTextures() {
    var player = offlinePlayer("Skinned");
    giveTextures(player, "c2tpbg==");

    Optional<ItemStack> head = headCache.getHeadFor(player);

    assertTrue(head.isPresent());
    var profile = ((SkullMeta) head.get().getItemMeta()).getPlayerProfile();
    assertNotNull(profile, "a textured player must get their own profile on the skull");
    assertEquals(player.getUniqueId(), profile.getId());
    assertEquals("c2tpbg==", texturesOf(profile), "the skull must carry the live skin textures");
  }

  @Test
  void getHeadForOfflineUuidWithoutTexturesUsesPlainHead() {
    var player = offlinePlayer("NoSkin");
    assertEquals(3, player.getUniqueId().version(), "fixture must use an offline-mode UUID");

    Optional<ItemStack> head = headCache.getHeadFor(player);

    assertTrue(head.isPresent());
    assertNull(
        ((SkullMeta) head.get().getItemMeta()).getPlayerProfile(),
        "an untextured offline-mode skull must not get a profile the server would look up");
  }

  @Test
  void getHeadForMojangUuidWithoutTexturesKeepsOwningPlayer() {
    var player = new PlayerMock(server, "OnlineMode", UUID.randomUUID());
    server.addPlayer(player);

    Optional<ItemStack> head = headCache.getHeadFor(player);

    assertTrue(head.isPresent());
    var profile = ((SkullMeta) head.get().getItemMeta()).getPlayerProfile();
    assertNotNull(profile, "version 4 UUIDs keep the owning-player fallback");
    assertEquals(player.getUniqueId(), profile.getId());
  }

  @Test
  void getHeadForReusesCachedHead() {
    var player = offlinePlayer("Reused");
    giveTextures(player, "c2tpbg==");

    var first = headCache.getHeadFor(player).orElseThrow();
    var entry = readCacheMap().get(player.getUniqueId());
    var second = headCache.getHeadFor(player).orElseThrow();

    assertSame(
        entry,
        readCacheMap().get(player.getUniqueId()),
        "an already cached head must not be rebuilt");
    assertEquals(first, second);
  }

  @Test
  void getHeadForRebuildsUntexturedHeadOnceTexturesArrive() {
    var player = offlinePlayer("LateSkin");
    var plain = headCache.getHeadFor(player).orElseThrow();
    var plainEntry = readCacheMap().get(player.getUniqueId());
    assertEquals(plain, headCache.getHeadFor(player).orElseThrow());
    assertSame(plainEntry, readCacheMap().get(player.getUniqueId()));

    giveTextures(player, "bGF0ZQ==");
    var skinned = headCache.getHeadFor(player).orElseThrow();
    var skinnedEntry = readCacheMap().get(player.getUniqueId());

    assertNotSame(
        plainEntry, skinnedEntry, "the plain head must be replaced once the skin is applied");
    assertEquals("bGF0ZQ==", texturesOf(((SkullMeta) skinned.getItemMeta()).getPlayerProfile()));
    assertEquals(skinned, headCache.getHeadFor(player).orElseThrow());
    assertSame(skinnedEntry, readCacheMap().get(player.getUniqueId()));
  }

  @Test
  void getHeadForDoesNotCacheOfflinePlayer() {
    var player = createPlayer("Gone");
    player.disconnect();

    assertTrue(headCache.getHeadFor(player).isEmpty());
    assertFalse(
        readCacheMap().containsKey(player.getUniqueId()),
        "an offline player must not leave an entry that no quit event would remove");
  }

  @Test
  void plainHeadOfOfflineUuidKeepsOwnerName() {
    var player = offlinePlayer("PlainOwner");

    var head = headCache.getHeadFor(player).orElseThrow();

    assertNull(((SkullMeta) head.getItemMeta()).getOwningPlayer(), "fixture must be a plain head");
    assertEquals(
        "PlainOwner",
        headCache.getOwnerName(head),
        "a plain head must still identify its player for selection");
  }

  @Test
  void texturesPropertyWithoutSkinOrCapeCountsAsUntextured() {
    var player = offlinePlayer("EmptyTextures");
    var profile = player.getPlayerProfile();
    profile.setProperty(new ProfileProperty("textures", "e30="));
    player.setPlayerProfile(profile);

    var head = headCache.getHeadFor(player).orElseThrow();

    assertNull(
        ((SkullMeta) head.getItemMeta()).getPlayerProfile(),
        "a profile with no skin and no cape is looked up by the server, so it must not be used");
  }

  @Test
  void getHeadForRebuildsHeadWhenSkinChanges() {
    var player = offlinePlayer("NewSkin");
    giveTextures(player, "b2xk");
    headCache.getHeadFor(player);
    var oldEntry = readCacheMap().get(player.getUniqueId());

    giveTextures(player, "bmV3");
    var newHead = headCache.getHeadFor(player).orElseThrow();

    assertNotSame(
        oldEntry,
        readCacheMap().get(player.getUniqueId()),
        "a skin change mid-session must rebuild the head");
    assertEquals("bmV3", texturesOf(((SkullMeta) newHead.getItemMeta()).getPlayerProfile()));
    assertEquals(1, headCache.size());
  }

  @Test
  void getHeadForDoesNotCacheFailedBuild() {
    var player = offlinePlayer("Broken");
    when(promptCfg.skullNameFormat()).thenThrow(new IllegalStateException("boom"));

    try {
      headCache.getHeadFor(player);
    } catch (IllegalStateException expected) {
      // the build failed; nothing may be left behind
    }

    assertFalse(readCacheMap().containsKey(player.getUniqueId()));
  }

  /** Online player with an offline-mode (version 3) UUID, as on an offline-mode server. */
  private PlayerMock offlinePlayer(String name) {
    var uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    var player = new PlayerMock(server, name, uuid);
    server.addPlayer(player);
    return player;
  }

  /** Gives the player a skin, as a real decoded {@code textures} property would. */
  private static void giveTextures(PlayerMock player, String value) {
    var profile = player.getPlayerProfile();
    var textures = profile.getTextures();
    try {
      textures.setSkin(URI.create("https://textures.minecraft.net/texture/" + value).toURL());
    } catch (MalformedURLException e) {
      throw new IllegalStateException(e);
    }
    profile.setTextures(textures);
    player.setPlayerProfile(profile);
  }

  /** Returns the skin id given by {@link #giveTextures}, or null if the profile has no skin. */
  private static String texturesOf(PlayerProfile profile) {
    var skin = profile.getTextures().getSkin();
    if (skin == null) return null;
    var path = skin.getPath();
    return path.substring(path.lastIndexOf('/') + 1);
  }

  /**
   * Installs a mocked vanish provider on the plugin's hook manager that reports the given players
   * as vanished.
   */
  private VanishProvider mockVanishHook(Player... vanishedPlayers) {
    var vanish = mock(VanishProvider.class);
    for (Player vanished : vanishedPlayers) {
      when(vanish.isVanished(vanished)).thenReturn(true);
    }
    hooks.replace(VanishProvider.class, vanish);
    return vanish;
  }

  private static Style findStyleWithColor(Component root) {
    if (root.style().color() != null) return root.style();
    for (Component child : root.children()) {
      Style found = findStyleWithColor(child);
      if (found != null) return found;
    }
    return null;
  }

  @SuppressWarnings("unchecked")
  private Map<UUID, ?> readCacheMap() {
    try {
      Field field = HeadCache.class.getDeclaredField("cache");
      field.setAccessible(true);
      return (Map<UUID, ?>) field.get(headCache);
    } catch (ReflectiveOperationException e) {
      throw new RuntimeException("Failed to read cache map", e);
    }
  }
}

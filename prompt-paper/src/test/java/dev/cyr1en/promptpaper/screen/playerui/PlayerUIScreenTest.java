package dev.cyr1en.promptpaper.screen.playerui;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.TitleConfig;
import dev.cyr1en.promptcore.parser.CommandLineParser;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.hook.capability.PlaceholderProvider;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.preset.PlayerUiPrompt;
import dev.cyr1en.promptpaper.preset.UIButton;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.TitleWrapperScreen;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.AnvilInputScreen;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.ScreenProvider;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.gui.ChestGui;
import dev.cyr1en.promptui.gui.Gui;
import dev.cyr1en.promptui.gui.GuiItem;
import dev.cyr1en.promptui.gui.GuiListener;
import dev.cyr1en.promptui.pane.StaticPane;
import dev.cyr1en.promptui.util.BedrockUtil;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

class PlayerUIScreenTest extends MockBukkitTest {

  private PromptTag tag;
  private PlayerUIScreen screen;
  private AtomicReference<ScreenResult> resultRef;
  private org.bukkit.entity.Player player;
  private MockedStatic<Bukkit> bukkit;
  private org.bukkit.event.Listener openCanceller;
  private PromptEngine engine;
  private ScreenManager screenManager;
  private PlayerUIScreen managedScreen;

  @BeforeEach
  void setUpPlayerUI() {
    // MockBukkit implements chest creation only for legacy titles.
    bukkit = mockStatic(Bukkit.class, CALLS_REAL_METHODS);
    bukkit
        .when(
            () ->
                Bukkit.createInventory(any(InventoryHolder.class), anyInt(), any(Component.class)))
        .thenAnswer(
            call ->
                server.createInventory(
                    call.<InventoryHolder>getArgument(0), call.<Integer>getArgument(1)));
    new GuiListener(plugin);
    player = createPlayer("TestPlayer");
    tag = new PromptTag("<p:Choose>", "p", null, "Choose");

    var headCache = mock(HeadCache.class);
    when(plugin.getHeadCache()).thenReturn(headCache);

    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.playerUISize()).thenReturn(54);
    lenient().when(promptConfig.sorted()).thenReturn(false);
    lenient().when(promptConfig.skullNameFormat()).thenReturn("&6%s");
    lenient().when(promptConfig.skullCustomModelData()).thenReturn(0);
    lenient().when(promptConfig.emptyMessage()).thenReturn("&cNo players found!");
    lenient().when(promptConfig.getFilterFormat("World")).thenReturn("&6%s");
    lenient().when(promptConfig.getFilterFormat("Radial")).thenReturn("&c%s");
    lenient().when(promptConfig.worldFilterFormat()).thenReturn("&6%s");
    lenient().when(promptConfig.radialFilterFormat()).thenReturn("&c%s");
    lenient().when(promptConfig.previousItem()).thenReturn("FEATHER");
    lenient().when(promptConfig.previousCustomModelData()).thenReturn(0);
    lenient().when(promptConfig.previousColumn()).thenReturn(3);
    lenient().when(promptConfig.previousText()).thenReturn("&7Previous");
    lenient().when(promptConfig.nextItem()).thenReturn("FEATHER");
    lenient().when(promptConfig.nextCustomModelData()).thenReturn(0);
    lenient().when(promptConfig.nextColumn()).thenReturn(7);
    lenient().when(promptConfig.nextText()).thenReturn("Next");
    lenient().when(promptConfig.cancelItem()).thenReturn("BARRIER");
    lenient().when(promptConfig.cancelCustomModelData()).thenReturn(0);
    lenient().when(promptConfig.cancelColumn()).thenReturn(5);
    lenient().when(promptConfig.cancelText()).thenReturn("&7Cancel");
    lenient().when(promptConfig.searchItem()).thenReturn("NAME_TAG");
    lenient().when(promptConfig.searchCustomModelData()).thenReturn(0);
    lenient().when(promptConfig.searchColumn()).thenReturn(9);
    lenient().when(promptConfig.searchText()).thenReturn("&6Search");
    lenient().when(promptConfig.searchAnvilItemTitle()).thenReturn("&6&lPlayer Search");
    lenient().when(promptConfig.searchAnvilItem()).thenReturn("NAME_TAG");
    lenient().when(promptConfig.searchAnvilItemCustomModelData()).thenReturn(42);
    lenient().when(promptConfig.searchAnvilItemText()).thenReturn("&7Type here");
    lenient().when(promptConfig.searchResultItem()).thenReturn("PAPER");
    lenient().when(promptConfig.searchCancelItem()).thenReturn("BARRIER");
    lenient().when(promptConfig.searchCancelItemText()).thenReturn("&cCancel");
    lenient().when(promptConfig.searchCancelItemHoverText()).thenReturn("&cClick to Cancel");

    screen = picker(player, tag, null, List.of());
    resultRef = new AtomicReference<>();
    screen.onResult(resultRef::set);

    when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("", ScreenType.CHAT, "p", ScreenType.PLAYER));
    engine = new PromptEngine(plugin, scheduler);
    screenManager =
        new ScreenManager(plugin, engine, null, scheduler, (p, t, context) -> managedScreen);
    registerPromptHandlers(screenManager);
  }

  /** A picker for the players of this server. */
  private PlayerUIScreen picker(
      Player viewer, PromptTag tag, PlayerUiPrompt preset, List<ScreenProvider> providers) {
    return new PlayerUIScreen(
        plugin,
        viewer,
        tag,
        preset,
        providers,
        new LocalPlayerSource(plugin, viewer, tag.filter(), true));
  }

  /** The heads of the first page. */
  private static List<ItemStack> filteredHeads(PlayerUIScreen screen) throws Exception {
    var field = PlayerUIScreen.class.getDeclaredField("source");
    field.setAccessible(true);
    var answer = ((PlayerSource) field.get(screen)).page(null, 0, 45).toCompletableFuture().join();
    return ((PlayerSource.Page) answer)
        .rows().stream().map(row -> row.head().get()).filter(Objects::nonNull).toList();
  }

  /** Picks the player a head belongs to, as a click on it does. */
  private void selectHead(PlayerUIScreen screen, ItemStack head) throws Exception {
    var target = Bukkit.getPlayerExact(plugin.getHeadCache().getOwnerName(head));
    if (target == null) return;
    var pick = PlayerUIScreen.class.getDeclaredMethod("pick", PickedPlayer.class);
    pick.setAccessible(true);
    pick.invoke(screen, new PickedPlayer(target.getUniqueId(), target.getName(), ""));
  }

  /** Opens the picker as the player's active prompt, as a command with a player tag does. */
  private void openAsPrompt(PlayerUIScreen picker, Player viewer) {
    managedScreen = picker;
    screenManager.startSession(viewer, "msg <p:Choose>");
    assertTrue(picker.isOpen());
  }

  /** The first GUI of a server registers the one {@link GuiListener}, which then stays. */
  private int handlersOnceAGuiWasBuilt() {
    new ChestGui(plugin, 1);
    return registeredHandlers();
  }

  @AfterEach
  void clearPlayerUiTestState() {
    if (openCanceller != null) org.bukkit.event.HandlerList.unregisterAll(openCanceller);
    Gui.clearRegistry();
    if (bukkit != null) bukkit.close();
  }

  @Test
  void constructorStoresTag() {
    assertNotNull(screen);
    assertFalse(screen.isOpen());
  }

  @Test
  void isOpenReturnsFalseInitially() {
    assertFalse(screen.isOpen());
  }

  @Test
  void onResultStoresCallback() {
    var screen2 = picker(createPlayer(), tag, null, List.of());
    screen2.onResult(result -> {});
    assertNotNull(screen2);
  }

  /** Another plugin cancelling the open must fail it, not leave an invisible "open" prompt. */
  @Test
  void cancelledOpenFailsInsteadOfStayingInvisiblyOpen() {
    var cancelledScreen = picker(paperPlayer("Blocked"), tag, null, List.of());
    cancelInventoryOpens();
    int handlers = handlersOnceAGuiWasBuilt();

    assertThrows(IllegalStateException.class, cancelledScreen::open);

    assertFalse(cancelledScreen.isOpen(), "a cancelled open must not report the screen as open");
    assertEquals(
        handlers, registeredHandlers(), "a cancelled open must not leave a listener behind");
  }

  /** Nothing closes a picker that never opened, so the failed open must release its GUI. */
  @ParameterizedTest
  @EnumSource(
      value = EventPriority.class,
      names = {"NORMAL", "MONITOR"})
  void cancelledOpenLeavesNoRegisteredGui(EventPriority priority) {
    var cancelledScreen = picker(paperPlayer("Blocked"), tag, null, List.of());
    cancelInventoryOpens(priority);

    assertThrows(IllegalStateException.class, cancelledScreen::open);

    assertEquals(Set.of(), Gui.getGuis(), "a cancelled open must not keep its GUI registered");
    assertEquals(Set.of(), Gui.getActiveGuis(), "a cancelled open must not keep a viewer");
  }

  /**
   * Paper closes a showing menu before it fires the open event. When the open is then cancelled it
   * returns the player's own inventory view, not null.
   */
  @Test
  void cancelledOpenOverAShowingMenuFailsAndLeavesNoRegisteredGui() {
    var viewer =
        new TestPlayerMock(server, "MenuViewer") {
          @Override
          public org.bukkit.inventory.InventoryView openInventory(
              org.bukkit.inventory.Inventory inventory) {
            var former = getOpenInventory().getTopInventory();
            boolean menuWasShowing =
                former != null
                    && former.getType() == org.bukkit.event.inventory.InventoryType.CHEST;
            super.openInventory(inventory);
            boolean shown = getOpenInventory().getTopInventory() == inventory;
            return shown || menuWasShowing ? getOpenInventory() : null;
          }
        };
    server.addPlayer(viewer);
    viewer.openInventory(server.createInventory(null, 9));
    cancelInventoryOpens();
    var cancelledScreen = picker(viewer, tag, null, List.of());

    assertThrows(IllegalStateException.class, cancelledScreen::open);

    assertFalse(cancelledScreen.isOpen(), "nothing is shown, so the screen is not open");
    assertEquals(Set.of(), Gui.getGuis(), "a cancelled open must not keep its GUI registered");
  }

  /** Other code may keep the picker's inventory and open it again. Its items must stay put. */
  @Test
  void pickerReopenedByOtherCodeAfterItsCloseStillBlocksTransfers() {
    var viewer = paperPlayer("Viewer");
    var pickerInventory = lastOpenedInventory();
    picker(viewer, tag, null, List.of()).open();
    assertTrue(swapIntoTheTopIsCancelled(viewer));
    viewer.closeInventory();

    viewer.openInventory(pickerInventory.get());

    assertTrue(swapIntoTheTopIsCancelled(viewer));
  }

  /** A picker whose open was cancelled was never closed, and other code may still open it. */
  @Test
  void pickerOpenedByOtherCodeAfterACancelledOpenStillBlocksTransfers() {
    var viewer = paperPlayer("Blocked");
    var pickerInventory = lastOpenedInventory();
    cancelInventoryOpens();
    var cancelledScreen = picker(viewer, tag, null, List.of());
    assertThrows(IllegalStateException.class, cancelledScreen::open);
    org.bukkit.event.HandlerList.unregisterAll(openCanceller);

    viewer.openInventory(pickerInventory.get());

    assertTrue(swapIntoTheTopIsCancelled(viewer));
  }

  /** Records the inventory of each open event before any other listener can cancel it. */
  private AtomicReference<org.bukkit.inventory.Inventory> lastOpenedInventory() {
    var opened = new AtomicReference<org.bukkit.inventory.Inventory>();
    server
        .getPluginManager()
        .registerEvent(
            InventoryOpenEvent.class,
            new org.bukkit.event.Listener() {},
            EventPriority.LOWEST,
            (listener, event) -> opened.set(((InventoryOpenEvent) event).getInventory()),
            plugin);
    return opened;
  }

  /** A number-key swap would move an item out of the top inventory unless the GUI cancels it. */
  private boolean swapIntoTheTopIsCancelled(Player viewer) {
    var swap =
        new org.bukkit.event.inventory.InventoryClickEvent(
            viewer.getOpenInventory(),
            org.bukkit.event.inventory.InventoryType.SlotType.CONTAINER,
            0,
            org.bukkit.event.inventory.ClickType.NUMBER_KEY,
            org.bukkit.event.inventory.InventoryAction.HOTBAR_SWAP);
    server.getPluginManager().callEvent(swap);
    return swap.isCancelled();
  }

  /** A cancelled reopen after a search happens outside the manager's open: report it. */
  @Test
  void cancelledReopenAfterSearchReportsOpenFailure() throws Exception {
    stubRealCacheWithBuiltins();
    var anvil = mock(AnvilInputScreen.class);
    var provider = mock(ScreenProvider.class);
    when(provider.createAnvil(any(), any(), any())).thenReturn(anvil);
    var searchScreen = picker(paperPlayer("Searcher"), tag, null, List.of(provider));
    var failure = new AtomicReference<Throwable>();
    searchScreen.onOpenFailure(failure::set);
    searchScreen.open();
    startSearch(searchScreen);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<Consumer<ScreenResult>> resultCaptor = ArgumentCaptor.forClass(Consumer.class);
    verify(anvil).onResult(resultCaptor.capture());

    cancelInventoryOpens();
    resultCaptor.getValue().accept(ScreenResult.answer("x"));
    performOneTick();

    assertInstanceOf(IllegalStateException.class, failure.get());
    assertFalse(searchScreen.isOpen());
  }

  /** A player whose cancelled inventory open returns null, as on Paper (MockBukkit does not). */
  private Player paperPlayer(String name) {
    var paperPlayer =
        new TestPlayerMock(server, name) {
          @Override
          public org.bukkit.inventory.InventoryView openInventory(
              org.bukkit.inventory.Inventory inventory) {
            var view = super.openInventory(inventory);
            return getOpenInventory().getTopInventory() == inventory ? view : null;
          }
        };
    server.addPlayer(paperPlayer);
    return paperPlayer;
  }

  private void cancelInventoryOpens() {
    cancelInventoryOpens(EventPriority.NORMAL);
  }

  private void cancelInventoryOpens(EventPriority priority) {
    openCanceller = new org.bukkit.event.Listener() {};
    server
        .getPluginManager()
        .registerEvent(
            InventoryOpenEvent.class,
            openCanceller,
            priority,
            (listener, event) -> ((InventoryOpenEvent) event).setCancelled(true),
            plugin);
  }

  @Test
  void closeWithoutOpenIsNoop() {
    assertFalse(screen.isOpen());
    screen.close();
    assertFalse(screen.isOpen());
  }

  /**
   * Regression test for the vanish leak: a filtered prompt must never display a head for a player
   * hidden by a vanish plugin, and the vanished player must not enter the head cache.
   */
  @Test
  void filteredPromptExcludesVanishedPlayers() throws Exception {
    var visible = createPlayer("Visible");
    var ghost = createPlayer("Ghost");

    hooks.replace(VanishProvider.class, p -> p.equals(ghost));

    var realCache = new HeadCache(plugin, scheduler);
    realCache.registerBuiltInFilters();
    when(plugin.getHeadCache()).thenReturn(realCache);

    var filteredTag = new PromptTag("<p:w:Choose>", "p", "w", "Choose");
    var filteredScreen = picker(player, filteredTag, null, List.of());
    filteredScreen.onResult(result -> {});

    var heads = filteredHeads(filteredScreen);

    var skullNames =
        heads.stream()
            .map(ItemStack::getItemMeta)
            .filter(SkullMeta.class::isInstance)
            .map(SkullMeta.class::cast)
            .map(
                skull -> skull.getOwningPlayer() != null ? skull.getOwningPlayer().getName() : null)
            .filter(Objects::nonNull)
            .toList();
    assertTrue(skullNames.contains("TestPlayer"), "prompting player should be listed");
    assertTrue(skullNames.contains("Visible"), "visible player should be listed");
    assertFalse(
        skullNames.contains("Ghost"), "vanished players must not appear in filtered prompts");
    assertTrue(
        realCache.getHeadFor(ghost).isEmpty(), "vanished players must not enter the head cache");
  }

  /**
   * Regression for #85: the display list is decoupled from the head cache, so an unpopulated cache
   * must never hide online players.
   */
  @Test
  void unfilteredShowsPlayersRegardlessOfCacheState() throws Exception {
    var realCache = stubRealCacheWithBuiltins();
    createPlayer("Alpha");
    createPlayer("Beta");
    // Intentionally leave the cache unpopulated.
    assertEquals(0, realCache.size());

    var names = skullNames(screen);

    assertTrue(names.contains("TestPlayer"), "prompting player must be shown from Bukkit");
    assertTrue(names.contains("Alpha"), "online player must be shown despite empty cache");
    assertTrue(names.contains("Beta"), "online player must be shown despite empty cache");
  }

  @Test
  void unknownFilterShowsAllOnlinePlayersWithEmptyOrBoundedCache() throws Exception {
    when(promptConfig.cacheSize()).thenReturn(1);
    var realCache = stubRealCacheWithBuiltins();
    createPlayer("Alpha");
    createPlayer("Beta");
    var unknownFilterScreen = buildFilteredScreen("qqq");
    assertEquals(0, realCache.size());

    var names = skullNames(unknownFilterScreen);
    assertEquals(3, names.size());
    assertTrue(names.containsAll(List.of("TestPlayer", "Alpha", "Beta")));
    assertEquals(1, realCache.size());

    var cachedNames = skullNames(unknownFilterScreen);
    assertEquals(3, cachedNames.size());
    assertTrue(cachedNames.containsAll(List.of("TestPlayer", "Alpha", "Beta")));
  }

  @Test
  void emptyStateExpandsConfigTextForTheViewer() throws Exception {
    var papi = mockPlaceholders();
    when(promptConfig.emptyMessage()).thenReturn("%empty%");
    when(papi.expand(player, "%empty%")).thenReturn("Nobody is here");
    var method = PlayerUIScreen.class.getDeclaredMethod("buildEmptyStateItem", PromptConfig.class);
    method.setAccessible(true);

    var item = (GuiItem) method.invoke(screen, promptConfig);

    assertEquals(
        "Nobody is here",
        PlainTextComponentSerializer.plainText()
            .serialize(item.getItem().getItemMeta().displayName()));
  }

  /**
   * Regression for #86: the empty-state item must use the configured {@code PlayerUI.Empty-Message}
   * on a BARRIER with no click action.
   */
  @Test
  void buildEmptyStateItemUsesConfiguredMessage() throws Exception {
    var method = PlayerUIScreen.class.getDeclaredMethod("buildEmptyStateItem", PromptConfig.class);
    method.setAccessible(true);
    var guiItem = (GuiItem) method.invoke(screen, promptConfig);

    assertEquals(Material.BARRIER, guiItem.getItem().getType());
    assertFalse(guiItem.hasAction(), "the empty-state item must not be clickable");
    var meta = guiItem.getItem().getItemMeta();
    assertNotNull(meta);
    Component display = meta.displayName();
    assertNotNull(display, "the empty-state item must carry the configured message");
    Style coloredStyle = findStyleWithColor(display);
    assertNotNull(coloredStyle, "expected a style with a color in the component tree");
    assertEquals(
        NamedTextColor.RED,
        coloredStyle.color(),
        "&c in the configured empty message should render as RED, not literal text");
  }

  /**
   * Regression for #86: a filtered prompt with no matching players yields an empty head list (which
   * the screen renders as the empty-state item).
   */
  @Test
  void filteredHeadsEmptyWhenNoPlayers() throws Exception {
    stubRealCacheWithBuiltins();
    // The only online player is the prompting player, whom a radial filter
    // includes by definition (distance 0); disconnect him so the server has
    // no players matching r10 and the filtered list is empty.
    ((org.mockbukkit.mockbukkit.entity.PlayerMock) player).disconnect();

    var names = skullNames(buildFilteredScreen("r10"));

    assertTrue(names.isEmpty(), "no matching players must yield an empty head list");
  }

  /**
   * Regression for #88: starting a search must prefer an anvil provider and configure it with the
   * {@code PlayerUI.Search.AnvilItem.*} values; the anvil answer then filters the currently
   * displayed heads.
   */
  @Test
  void searchUsesAnvilWithConfiguredValues() throws Exception {
    stubRealCacheWithBuiltins();
    createPlayer("Nearby");
    createPlayer("Other");

    var anvilScreen = mock(AnvilInputScreen.class);
    var provider = mock(ScreenProvider.class);
    when(provider.createAnvil(any(), any(), any())).thenReturn(anvilScreen);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Map<String, String>> configCaptor = ArgumentCaptor.forClass(Map.class);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<Consumer<ScreenResult>> resultCaptor = ArgumentCaptor.forClass(Consumer.class);

    var searchScreen = picker(player, tag, null, List.of(provider));

    searchScreen.open();
    startSearch(searchScreen);

    verify(anvilScreen).configure(configCaptor.capture());
    var config = configCaptor.getValue();
    assertNotNull(config, "the anvil screen must be configured");
    assertEquals("&6&lPlayer Search", config.get("customTitle"));
    assertEquals("NAME_TAG", config.get("anvilItem"));
    assertEquals("42", config.get("itemCustomModelData"));
    assertEquals("&7Type here", config.get("promptMessage"));
    assertEquals("true", config.get("enableTitle"));
    assertEquals("PAPER", config.get("anvilResultItem"));
    assertEquals("true", config.get("enableCancelItem"));
    assertEquals("BARRIER", config.get("anvilCancelItem"));
    assertEquals("&cCancel", config.get("cancelItemMessage"));
    assertEquals("&cClick to Cancel", config.get("cancelItemHoverText"));

    verify(anvilScreen).onResult(resultCaptor.capture());
    var onResult = resultCaptor.getValue();
    assertNotNull(onResult, "the anvil screen must receive a result callback");
    onResult.accept(ScreenResult.answer("near"));
    performOneTick();

    assertEquals(
        List.of("Nearby"),
        displayedPlayers(player),
        "the anvil search term must filter the displayed heads case-insensitively");
  }

  /**
   * Regression for #88: without any provider the search must fall back to the chat instruction and
   * still filter the displayed heads via chat input.
   */
  @Test
  void searchAnvilExpandsItsConfigTextOnce() throws Exception {
    var papi = mockPlaceholders();
    when(papi.expand(any(), anyString())).thenAnswer(call -> "expanded " + call.getArgument(1));
    when(promptConfig.searchAnvilItemTitle()).thenReturn("%search_title%");
    when(promptConfig.searchAnvilItemText()).thenReturn("%search_text%");
    when(promptConfig.searchCancelItemText()).thenReturn("%cancel_name%");
    when(promptConfig.searchCancelItemHoverText()).thenReturn("%cancel_lore%");
    var anvil = mock(AnvilInputScreen.class);

    var searchScreen = screenWithAnvil(anvil);
    searchScreen.open();
    startSearch(searchScreen);

    ArgumentCaptor<Map<String, String>> cfg = ArgumentCaptor.captor();
    verify(anvil).configure(cfg.capture());
    assertEquals("expanded %search_title%", cfg.getValue().get("customTitle"));
    assertEquals("expanded %search_text%", cfg.getValue().get("promptMessage"));
    assertEquals("expanded %search_text%", cfg.getValue().get("displayText"));
    assertEquals("expanded %cancel_name%", cfg.getValue().get("cancelItemMessage"));
    assertEquals("expanded %cancel_lore%", cfg.getValue().get("cancelItemHoverText"));
    verify(papi).expand(player, "%search_title%");
    verify(papi).expand(player, "%search_text%");
  }

  @Test
  void searchFallsBackToChatWithoutProviders() throws Exception {
    stubRealCacheWithBuiltins();
    createPlayer("Nearby");
    createPlayer("Other");

    var searchScreen = picker(player, tag, null, List.of());

    openAsPrompt(searchScreen, player);
    startSearch(searchScreen);

    String instruction = ((org.mockbukkit.mockbukkit.entity.PlayerMock) player).nextMessage();
    assertNotNull(instruction, "chat fallback must send the search instruction");
    assertTrue(
        instruction.toLowerCase().contains("search"),
        "chat fallback message should mention search, was: " + instruction);
    verify(i18n).get(eq("player_ui.search_instruction"), same(player));

    chat(player, "near");

    assertEquals(
        List.of("Nearby"),
        displayedPlayers(player),
        "the chat search term must filter the displayed heads case-insensitively");
  }

  @Test
  void closingPlayerUiCancelsPendingSearchAnvilOpen() throws Exception {
    var anvil = mock(AnvilInputScreen.class);
    var pendingOpen = server.getScheduler().runTask(plugin, () -> fail("orphaned anvil opened"));
    doAnswer(
            call -> {
              pendingOpen.cancel();
              return null;
            })
        .when(anvil)
        .close();
    var searchScreen = screenWithAnvil(anvil);
    searchScreen.open();
    startSearch(searchScreen);
    verify(anvil).open();

    searchScreen.close();

    verify(anvil).close();
    assertTrue(pendingOpen.isCancelled());
  }

  @Test
  void chatSearchQueuesOnlyTheFirstMessage() throws Exception {
    var queued = new ArrayDeque<Consumer<ScheduledTask>>();
    var entityScheduler = mock(EntityScheduler.class);
    var scheduled = mock(ScheduledTask.class);
    when(entityScheduler.run(eq(plugin), any(), any()))
        .thenAnswer(
            call -> {
              queued.add(call.getArgument(1));
              return scheduled;
            });
    // A null task would mean that the player is gone, and the prompt would end.
    when(entityScheduler.runDelayed(eq(plugin), any(), any(), anyLong())).thenReturn(scheduled);
    var searching =
        new TestPlayerMock(server, "Searcher") {
          @Override
          public EntityScheduler getScheduler() {
            return entityScheduler;
          }
        };
    server.addPlayer(searching);
    stubRealCacheWithBuiltins();
    createPlayer("Nearby");
    createPlayer("Other");
    var searchScreen = picker(searching, tag, null, List.of());
    openAsPrompt(searchScreen, searching);
    startSearch(searchScreen);

    assertTrue(chat(searching, "near").isCancelled(), "the search term must not reach chat");
    assertFalse(chat(searching, "other").isCancelled(), "only one message is the search term");

    assertEquals(1, queued.size());
    queued.remove().accept(scheduled);
    assertEquals(List.of("Nearby"), displayedPlayers(searching));
    assertFalse(chat(searching, "later").isCancelled(), "the picker shows again, so no search");
  }

  @Test
  void chatSearchHidesTheTermFromOtherPluginsAndLeavesOtherPlayersAlone() throws Exception {
    stubRealCacheWithBuiltins();
    var other = createPlayer("Other");
    var seen = new ArrayList<String>();
    server
        .getPluginManager()
        .registerEvent(
            AsyncChatEvent.class,
            new org.bukkit.event.Listener() {},
            EventPriority.LOW,
            (listener, event) -> seen.add(((AsyncChatEvent) event).getPlayer().getName()),
            plugin,
            true);
    var searchScreen = picker(player, tag, null, List.of());
    openAsPrompt(searchScreen, player);
    startSearch(searchScreen);

    assertFalse(chat(other, "hello").isCancelled());
    assertTrue(chat(player, "oth").isCancelled());

    assertEquals(List.of("Other"), seen);
    assertEquals(List.of("Other"), displayedPlayers(player));
  }

  @Test
  void chatSearchBehindATitleIsAnswered() throws Exception {
    stubRealCacheWithBuiltins();
    createPlayer("Nearby");
    var searchScreen = picker(player, tag, null, List.of());
    managedScreen = searchScreen;
    var titled =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            (p, t, context) ->
                new TitleWrapperScreen(
                    managedScreen, new TitleConfig("Welcome", "", 10), p, scheduler, plugin));
    registerPromptHandlers(titled);
    titled.startSession(player, "msg <p:Choose>");
    performTicks(10);
    startSearch(searchScreen);

    assertTrue(chat(player, "near").isCancelled());

    assertEquals(List.of("Nearby"), displayedPlayers(player));
  }

  /** A chat event runs on its own thread, so two messages can arrive at the same moment. */
  @Test
  void chatSearchClaimsOneOfManyMessagesSentAtOnce() throws Exception {
    stubRealCacheWithBuiltins();
    var entityScheduler = mock(EntityScheduler.class);
    var queued = new java.util.concurrent.atomic.AtomicInteger();
    var searching =
        new TestPlayerMock(server, "Searcher") {
          @Override
          public EntityScheduler getScheduler() {
            return entityScheduler;
          }
        };
    when(entityScheduler.run(eq(plugin), any(), any()))
        .thenAnswer(
            call -> {
              queued.incrementAndGet();
              return mock(ScheduledTask.class);
            });
    var searchScreen = picker(searching, tag, null, List.of());
    searchScreen.open();
    startSearch(searchScreen);
    var start = new java.util.concurrent.CountDownLatch(1);
    try (var threads = java.util.concurrent.Executors.newFixedThreadPool(8)) {
      var claims = new ArrayList<java.util.concurrent.Future<Boolean>>();
      for (int i = 0; i < 64; i++) {
        var message = Component.text("term " + i);
        claims.add(
            threads.submit(
                () -> {
                  start.await();
                  return searchScreen.onChat(message);
                }));
      }
      start.countDown();
      int claimed = 0;
      for (var claim : claims) if (claim.get()) claimed++;
      assertEquals(1, claimed);
    }
    assertEquals(1, queued.get());
  }

  @Test
  void chatAfterTheSearchingPromptEndedIsLeftAlone() throws Exception {
    stubRealCacheWithBuiltins();
    var searchScreen = picker(player, tag, null, List.of());
    openAsPrompt(searchScreen, player);
    startSearch(searchScreen);

    screenManager.cancelAll(player);

    assertFalse(chat(player, "near").isCancelled());
    assertFalse(searchScreen.onChat(Component.text("near")), "a closed picker takes no message");
    assertFalse(searchScreen.isOpen());
  }

  @Test
  void pickerAndItsChatSearchRegisterNoListener() throws Exception {
    stubRealCacheWithBuiltins();
    int handlers = handlersOnceAGuiWasBuilt();
    var searchScreen = picker(player, tag, null, List.of());

    openAsPrompt(searchScreen, player);
    assertEquals(handlers, registeredHandlers(), "while the picker shows");
    startSearch(searchScreen);
    assertEquals(handlers, registeredHandlers(), "while the search waits for chat");
    chat(player, "test");
    assertTrue(searchScreen.isOpen());
    assertEquals(handlers, registeredHandlers(), "after the search");
    player.closeInventory();
    assertFalse(engine.hasActiveSession(player));
    assertEquals(handlers, registeredHandlers(), "after the close");
  }

  @Test
  void quitClosesThePickerAndItsSearchScreen() throws Exception {
    var anvil = mock(AnvilInputScreen.class);
    var searchScreen = screenWithAnvil(anvil);
    openAsPrompt(searchScreen, player);
    searchScreen.onResult(resultRef::set);
    startSearch(searchScreen);

    ((PlayerMock) player).disconnect();

    verify(anvil).close();
    assertFalse(engine.hasActiveSession(player));
    assertNull(resultRef.get());
  }

  @Test
  void replacingChestDoesNotDeliverExitFromPreviousChest() {
    screen.open();

    screen.open();

    assertNull(resultRef.get());
    player.closeInventory();
    assertTrue(resultRef.get().cancelled());
  }

  @Test
  void searchRebuildsFromOnlineEligiblePlayersForEveryQuery() throws Exception {
    stubRealCacheWithBuiltins();
    var vanish = mock(VanishProvider.class);
    hooks.replace(VanishProvider.class, vanish);
    var ghost = createPlayer("OldGhost");
    var offline = createPlayer("OldOffline");
    createPlayer("NewTarget");
    openAsPrompt(screen, player);
    assertTrue(displayedPlayers(player).containsAll(List.of("OldGhost", "OldOffline")));

    startSearch(screen);
    when(vanish.isVanished(ghost)).thenReturn(true);
    offline.disconnect();
    createPlayer("OldVisible");
    chat(player, "old");
    assertEquals(List.of("OldVisible"), displayedPlayers(player));

    startSearch(screen);
    chat(player, "new");
    assertEquals(List.of("NewTarget"), displayedPlayers(player));
  }

  @Test
  void liveHeadNamesDriveSortAndSearchWithoutChangingCachedItems() throws Exception {
    var cache = stubRealCacheWithBuiltins();
    var papi = mockPlaceholders();
    var alice = createPlayer("Alice");
    var zoe = createPlayer("Zoe");
    when(promptConfig.sorted()).thenReturn(true);
    when(promptConfig.skullNameFormat()).thenReturn("%server_name% %s");
    when(papi.expand(any(), anyString()))
        .thenAnswer(call -> call.<String>getArgument(1).replace("%server_name%", "Initial"));
    cache.getHeadFor(alice);

    when(papi.expand(alice, "%server_name% Alice")).thenReturn("Zulu Alice");
    when(papi.expand(zoe, "%server_name% Zoe")).thenReturn("Alpha Zoe");
    openAsPrompt(screen, player);
    assertEquals(List.of("Zoe", "TestPlayer", "Alice"), displayedPlayers(player));

    startSearch(screen);
    when(papi.expand(alice, "%server_name% Alice")).thenReturn("Unique Alice");
    chat(player, "unique");

    assertEquals(List.of("Alice"), displayedPlayers(player));
    assertEquals(
        "Initial Alice",
        PlainTextComponentSerializer.plainText()
            .serialize(cache.getHeadFor(alice).orElseThrow().getItemMeta().displayName()));
  }

  @Test
  void firstFilterNamesExpandForTheOwnerBeforeSorting() {
    stubRealCacheWithBuiltins();
    var papi = mockPlaceholders();
    var alice = createPlayer("Alice");
    var zoe = createPlayer("Zoe");
    when(promptConfig.sorted()).thenReturn(true);
    when(promptConfig.getFilterFormat("World")).thenReturn("%vault_prefix%%s");
    when(papi.expand(alice, "%vault_prefix%Alice")).thenReturn("Zulu Alice");
    when(papi.expand(zoe, "%vault_prefix%Zoe")).thenReturn("Alpha Zoe");
    when(papi.expand(player, "%vault_prefix%TestPlayer")).thenReturn("Middle TestPlayer");

    buildFilteredScreen("w").open();

    assertEquals(List.of("Zoe", "TestPlayer", "Alice"), displayedPlayers(player));
  }

  /** The provider sees every name that is expanded, and each expanded name is parsed next. */
  @Test
  void secondOpenDoesNotExpandNamesWithoutPlaceholdersAgain() {
    stubRealCacheWithBuiltins();
    var papi = echoingPlaceholders();
    createPlayer("Alice");
    var names = Map.of("TestPlayer", "<gold>TestPlayer", "Alice", "<gold>Alice");

    screen.open();
    assertEquals(names, displayedNames(player));
    clearInvocations(papi);
    screen.open();

    assertEquals(names, displayedNames(player));
    verify(papi, never()).expand(any(), contains("Alice"));
    verify(papi, never()).expand(any(), contains("TestPlayer"));

    // The World format is the default format here, so it needs no other name either.
    buildFilteredScreen("w").open();
    assertEquals(names, displayedNames(player));
    verify(papi, never()).expand(any(), contains("Alice"));
  }

  @Test
  void pickersWithDifferentFormatsKeepTheirOwnNamesAndTheCachedOne() {
    stubRealCacheWithBuiltins();
    var papi = echoingPlaceholders();
    when(promptConfig.getFilterFormat("World")).thenReturn("&b[World] %s");
    var defaultNames = Map.of("TestPlayer", "<gold>TestPlayer");
    var worldNames = Map.of("TestPlayer", "<aqua>[World] TestPlayer");
    var radialNames = Map.of("TestPlayer", "<red>TestPlayer");

    for (int i = 0; i < 2; i++) {
      buildFilteredScreen("w").open();
      assertEquals(worldNames, displayedNames(player));
      buildFilteredScreen("r10").open();
      assertEquals(radialNames, displayedNames(player));
      clearInvocations(papi);
      screen.open();
      assertEquals(defaultNames, displayedNames(player));
      verify(papi, never()).expand(any(), contains("TestPlayer"));
    }
  }

  @Test
  void namesWithPlaceholdersFollowTheirValueOnEveryOpen() {
    stubRealCacheWithBuiltins();
    var papi = mockPlaceholders();
    when(promptConfig.skullNameFormat()).thenReturn("&6%s %player_health%");
    when(promptConfig.getFilterFormat("World")).thenReturn("&b%s %player_health%");

    for (var health : List.of("20", "7", "20")) {
      when(papi.expand(any(), anyString()))
          .thenAnswer(call -> call.<String>getArgument(1).replace("%player_health%", health));
      screen.open();
      assertEquals(Map.of("TestPlayer", "<gold>TestPlayer " + health), displayedNames(player));
      buildFilteredScreen("w").open();
      assertEquals(Map.of("TestPlayer", "<aqua>TestPlayer " + health), displayedNames(player));
    }
  }

  /** The server allows a percent sign in a name once Paper's username validation is off. */
  @Test
  void ownerNameThatIsAPlaceholderFollowsItsValueOnEveryOpen() {
    stubRealCacheWithBuiltins();
    var papi = mockPlaceholders();
    createPlayer("%player_ping%");

    for (var ping : List.of("30", "45")) {
      when(papi.expand(any(), anyString()))
          .thenAnswer(call -> call.<String>getArgument(1).replace("%player_ping%", ping));
      screen.open();
      assertEquals(
          Map.of("TestPlayer", "<gold>TestPlayer", "%player_ping%", "<gold>" + ping),
          displayedNames(player));
    }
  }

  /** Display text is cut at the limit only while a placeholder provider is active. */
  @Test
  void overlongNameFollowsThePlaceholderProviderComingAndGoing() {
    stubRealCacheWithBuiltins();
    var padding = "x".repeat(PapiTextUtil.MAX_DISPLAY_LENGTH);
    when(promptConfig.skullNameFormat()).thenReturn(padding + "%s");
    var fullName = Map.of("TestPlayer", padding + "TestPlayer");

    screen.open();
    assertEquals(fullName, displayedNames(player));
    echoingPlaceholders();
    screen.open();
    assertEquals(Map.of("TestPlayer", padding), displayedNames(player));
    hooks.clear(PlaceholderProvider.class);
    screen.open();
    assertEquals(fullName, displayedNames(player));
  }

  @Test
  void changingAStackFromTheCacheDoesNotChangeThePicker() {
    var cache = stubRealCacheWithBuiltins();
    createPlayer("Alice");
    screen.open();
    var shown = displayedHeads(player);

    vandalize(cache.getHeadFor(player).orElseThrow());
    screen.open();
    assertEquals(shown, displayedHeads(player), "a head from getHeadFor must be a copy");

    vandalize(cache.getHeadFor(player, "%s").orElseThrow());
    screen.open();
    assertEquals(shown, displayedHeads(player), "a head in a given format must be a copy");

    cache.getHeads().forEach(PlayerUIScreenTest::vandalize);
    screen.open();
    assertEquals(shown, displayedHeads(player), "the heads from getHeads must be copies");
  }

  private static void vandalize(ItemStack head) {
    var meta = head.getItemMeta();
    meta.displayName(Component.text("Renamed"));
    meta.lore(List.of(Component.text("Added lore")));
    head.setItemMeta(meta);
    head.setAmount(5);
  }

  @Test
  void reloadedNameFormatShowsOnTheNextOpenAndIsThenReused() {
    stubRealCacheWithBuiltins();
    var papi = echoingPlaceholders();
    createPlayer("Alice");
    screen.open();
    assertEquals(
        Map.of("TestPlayer", "<gold>TestPlayer", "Alice", "<gold>Alice"), displayedNames(player));

    // A reload publishes a new config instance; every other setting stays as it was.
    var reloaded = mock(PromptConfig.class, delegatesTo(promptConfig));
    doReturn("&a[Pick] %s").when(reloaded).skullNameFormat();
    when(configLoader.getPromptConfig()).thenReturn(reloaded);
    var newNames = Map.of("TestPlayer", "<green>[Pick] TestPlayer", "Alice", "<green>[Pick] Alice");

    screen.open();
    assertEquals(newNames, displayedNames(player));
    clearInvocations(papi);
    screen.open();
    assertEquals(newNames, displayedNames(player));
    verify(papi, never()).expand(any(), contains("Alice"));
  }

  /** Installs a provider that knows no placeholder and returns each text as it is. */
  private PlaceholderProvider echoingPlaceholders() {
    var papi = mockPlaceholders();
    when(papi.expand(any(), anyString())).thenAnswer(call -> call.getArgument(1));
    return papi;
  }

  /** The player heads in the open picker. */
  private static List<ItemStack> displayedHeads(Player viewer) {
    return Arrays.stream(viewer.getOpenInventory().getTopInventory().getContents())
        .filter(item -> item != null && item.getType() == Material.PLAYER_HEAD)
        .map(PlayerUIScreenTest::withoutGuiId)
        .toList();
  }

  /** Each GUI item gets a new random id on every open, which is no part of the head. */
  private static ItemStack withoutGuiId(ItemStack item) {
    var copy = item.clone();
    var meta = copy.getItemMeta();
    meta.getPersistentDataContainer().remove(GuiItem.getUUIDKey());
    copy.setItemMeta(meta);
    return copy;
  }

  /**
   * Maps the owner of each head in the open picker to the head's name as MiniMessage, without the
   * {@code <!italic>} that every head name starts with.
   */
  private Map<String, String> displayedNames(Player viewer) {
    return displayedHeads(viewer).stream()
        .collect(
            Collectors.toMap(
                plugin.getHeadCache()::getOwnerName,
                head -> {
                  var name = ComponentUtil.serialize(head.getItemMeta().displayName());
                  assertTrue(name.startsWith("<!italic>"), name);
                  return name.substring("<!italic>".length());
                }));
  }

  @Test
  void controlPaneExpandsDefaultsAndKeepsPresetTextAndLore() throws Exception {
    var papi = mockPlaceholders();
    when(papi.expand(any(), anyString())).thenAnswer(call -> "expanded " + call.getArgument(1));
    when(promptConfig.previousText()).thenReturn("%config_previous%");
    when(promptConfig.nextText()).thenReturn("%config_next%");
    when(promptConfig.cancelText()).thenReturn("%config_cancel%");
    when(promptConfig.searchText()).thenReturn("%config_search%");
    var plain = PlainTextComponentSerializer.plainText();
    var defaults = controlPane(screen).display();
    for (var entry : Map.of(2, "previous", 6, "next", 4, "cancel", 8, "search").entrySet()) {
      var label = defaults.getItem(entry.getKey(), 0).getItem().getItemMeta().displayName();
      assertEquals("expanded %config_" + entry.getValue() + "%", plain.serialize(label));
    }

    var preset =
        new PlayerUiPrompt(
            "player_ui",
            "pui",
            "Choose",
            null,
            new UIButton(true, 0, "%already_expanded%", "BARRIER", "%already_expanded_lore%", 0),
            null,
            null,
            true);
    var overrides = controlPane(picker(player, tag, preset, List.of())).display();
    var meta = overrides.getItem(0, 0).getItem().getItemMeta();
    assertEquals("%already_expanded%", plain.serialize(meta.displayName()));
    assertEquals("%already_expanded_lore%", plain.serialize(meta.lore().getFirst()));
    verify(papi, never()).expand(player, "%already_expanded%");
    verify(papi, never()).expand(player, "%already_expanded_lore%");
  }

  @Test
  void customTitleOverridesInlineTitleWithPapiAndLeavesPresetTitleUntouched() {
    var capturedTitles = new java.util.ArrayList<Component>();
    bukkit
        .when(
            () ->
                Bukkit.createInventory(any(InventoryHolder.class), anyInt(), any(Component.class)))
        .thenAnswer(
            call -> {
              capturedTitles.add(call.getArgument(2));
              return server.createInventory(
                  call.<InventoryHolder>getArgument(0), call.<Integer>getArgument(1));
            });

    var papi = mockPlaceholders();
    when(papi.expand(player, "&6Pick (%player_name%)")).thenReturn("&6Pick (TestPlayer)");
    when(papi.expand(player, "%blank_title%")).thenReturn("");
    var plain = PlainTextComponentSerializer.plainText();

    // 1. Default empty Custom-Title keeps the inline tag title
    when(promptConfig.playerUICustomTitle()).thenReturn("");
    screen.open();
    assertEquals("Choose", plain.serialize(capturedTitles.getLast()));
    screen.close();

    // 2. Non-empty Custom-Title overrides inline PlayerUI title and expands PAPI for the viewer
    when(promptConfig.playerUICustomTitle()).thenReturn("&6Pick (%player_name%)");
    var inlinePrompt =
        new PlayerUiPrompt(
            "player_ui",
            "inline-1",
            "Choose",
            null,
            null,
            null,
            null,
            true,
            null,
            null,
            false,
            true);
    var inlineScreen = picker(player, tag, inlinePrompt, List.of());
    inlineScreen.open();
    var renderedInlineTitle = capturedTitles.getLast();
    assertEquals("Pick (TestPlayer)", plain.serialize(renderedInlineTitle));
    assertEquals(NamedTextColor.GOLD, findStyleWithColor(renderedInlineTitle).color());
    inlineScreen.close();

    // 3. Custom-Title expanding to empty falls back to the inline tag title
    when(promptConfig.playerUICustomTitle()).thenReturn("%blank_title%");
    screen.open();
    assertEquals("Choose", plain.serialize(capturedTitles.getLast()));
    screen.close();

    // 4. Preset PlayerUI keeps its own already-expanded title and never re-expands PAPI
    when(promptConfig.playerUICustomTitle()).thenReturn("&6Pick (%player_name%)");
    var presetTag = new PromptTag("<p:%preset_title%>", "p", null, "%preset_title%");
    var presetPrompt =
        new PlayerUiPrompt(
            "player_ui", "pui_preset", "%preset_title%", null, null, null, null, true);
    var presetScreen = picker(player, presetTag, presetPrompt, List.of());
    presetScreen.open();
    assertEquals("%preset_title%", plain.serialize(capturedTitles.getLast()));
    presetScreen.close();

    verify(papi).expand(player, "&6Pick (%player_name%)");
    verify(papi).expand(player, "%blank_title%");
    verify(papi, never()).expand(player, "%preset_title%");
  }

  @Test
  void staleHeadsCannotSelectVanishedOfflineOrFilteredPlayers() throws Exception {
    var cache = stubRealCacheWithBuiltins();
    var vanish = mock(VanishProvider.class);
    hooks.replace(VanishProvider.class, vanish);
    var ghost = createPlayer("Ghost");
    var offline = createPlayer("Offline");
    var moving = createPlayer("Moving");
    var heads =
        List.of(ghost, offline, moving).stream()
            .map(p -> cache.getHeadFor(p).orElseThrow())
            .toList();
    var filtered = buildFilteredScreen("r10");
    filtered.onResult(resultRef::set);
    filtered.open();

    when(vanish.isVanished(ghost)).thenReturn(true);
    offline.disconnect();
    teleportRelative(moving, 100, 0);

    for (var head : heads) {
      selectHead(filtered, head);
      assertNull(resultRef.get());
    }
    assertTrue(filtered.isOpen());
  }

  @Test
  void bedrockSearchUsesNativeRenameConfig() throws Exception {
    lenient().when(promptConfig.searchResultItem()).thenReturn("EMERALD");
    var anvil = mock(AnvilInputScreen.class);
    var searchScreen = screenWithAnvil(anvil);
    BedrockUtil.setBedrockChecker(player.getUniqueId()::equals);
    try {
      startSearch(searchScreen);

      @SuppressWarnings("unchecked")
      ArgumentCaptor<Map<String, String>> config = ArgumentCaptor.forClass(Map.class);
      verify(anvil).configure(config.capture());
      // With Geyser-Anvil-Forms disabled (the MockBukkitTest default) a Bedrock player gets the
      // native rename-recipe anvil: matching input/result items and no cancel slot.
      assertEquals("false", config.getValue().get("enableCancelItem"));
      assertEquals("EMERALD", config.getValue().get("anvilItem"));
      assertEquals("EMERALD", config.getValue().get("anvilResultItem"));
      verify(anvil).open();
    } finally {
      BedrockUtil.reset();
    }
  }

  private PlayerUIScreen screenWithAnvil(AnvilInputScreen anvil) {
    var provider = mock(ScreenProvider.class);
    when(provider.createAnvil(any(), any(), any())).thenReturn(anvil);
    return picker(player, tag, null, List.of(provider));
  }

  private static void startSearch(PlayerUIScreen screen) throws Exception {
    var startSearch = PlayerUIScreen.class.getDeclaredMethod("startSearch");
    startSearch.setAccessible(true);
    startSearch.invoke(screen);
  }

  private static List<String> displayedPlayers(Player player) {
    return owningPlayerNames(
        Arrays.stream(player.getOpenInventory().getTopInventory().getContents())
            .filter(Objects::nonNull)
            .toList());
  }

  private AsyncChatEvent chat(Player player, String message) {
    var text = Component.text(message);
    var event =
        new AsyncChatEvent(
            false,
            player,
            Set.of(),
            ChatRenderer.defaultRenderer(),
            text,
            text,
            SignedMessage.system(message, null));
    server.getPluginManager().callEvent(event);
    return event;
  }

  /**
   * Stubs the plugin's head cache with a real {@link HeadCache} registered with the built-in
   * filters and no integration-hook filters.
   */
  private HeadCache stubRealCacheWithBuiltins() {
    hooks.clear(VanishProvider.class);
    var realCache = new HeadCache(plugin, scheduler);
    realCache.registerBuiltInFilters();
    when(plugin.getHeadCache()).thenReturn(realCache);
    return realCache;
  }

  /**
   * Builds a screen for the given raw filter string (e.g. {@code r10s}) against the currently
   * stubbed head cache.
   */
  private PlayerUIScreen buildFilteredScreen(String filter) {
    var filteredTag = new PromptTag("<p:" + filter + ":Choose>", "p", filter, "Choose");
    var filteredScreen = picker(player, filteredTag, null, List.of());
    filteredScreen.onResult(result -> {});
    return filteredScreen;
  }

  /** Extracts the owning-player names of the resulting skulls. */
  private static List<String> skullNames(PlayerUIScreen screen) throws Exception {
    var heads = filteredHeads(screen);
    return heads.stream()
        .map(ItemStack::getItemMeta)
        .filter(SkullMeta.class::isInstance)
        .map(SkullMeta.class::cast)
        .map(skull -> skull.getOwningPlayer() != null ? skull.getOwningPlayer().getName() : null)
        .filter(Objects::nonNull)
        .toList();
  }

  private void teleportRelative(Player target, double dx, double dz) {
    target.teleport(player.getLocation().clone().add(dx, 0, dz));
  }

  @Test
  void combinedRadialSelfFiltersIntersect() throws Exception {
    stubRealCacheWithBuiltins();
    var nearby = createPlayer("Nearby");
    teleportRelative(nearby, 5, 0);
    var far = createPlayer("Far");
    teleportRelative(far, 100, 0);

    var skullNames = skullNames(buildFilteredScreen("r10s"));

    assertTrue(
        skullNames.contains("Nearby"), "nearby player must survive the radial∩self intersection");
    assertFalse(skullNames.contains("TestPlayer"), "self filter must exclude the prompting player");
    assertFalse(skullNames.contains("Far"), "far player must be excluded by the radial filter");
  }

  @Test
  void selfRadialOrderDoesNotMatter() throws Exception {
    stubRealCacheWithBuiltins();
    var nearby = createPlayer("Nearby");
    teleportRelative(nearby, 5, 0);
    var far = createPlayer("Far");
    teleportRelative(far, 100, 0);

    var skullNames = skullNames(buildFilteredScreen("sr10"));

    assertTrue(
        skullNames.contains("Nearby"), "nearby player must survive the self∩radial intersection");
    assertFalse(skullNames.contains("TestPlayer"), "self filter must exclude the prompting player");
    assertFalse(skullNames.contains("Far"), "far player must be excluded by the radial filter");
  }

  @Test
  void worldRadialIntersect() throws Exception {
    stubRealCacheWithBuiltins();
    var nearby = createPlayer("Nearby");
    teleportRelative(nearby, 5, 0);
    var far = createPlayer("Far");
    teleportRelative(far, 100, 0);

    for (var filter : List.of("wr10", "r10w")) {
      var skullNames = skullNames(buildFilteredScreen(filter));
      assertTrue(
          skullNames.contains("TestPlayer"),
          filter + ": prompting player must be present (same world, in radius)");
      assertTrue(skullNames.contains("Nearby"), filter + ": nearby player must be present");
      assertFalse(
          skullNames.contains("Far"),
          filter + ": far player must be excluded by the radial filter");
    }
  }

  @Test
  void parameterizedFilterCombinesWithBuiltin() throws Exception {
    hooks.clear(VanishProvider.class);
    var realCache = new HeadCache(plugin, scheduler);
    realCache.registerFilter(new NameMatchFilter());
    realCache.registerBuiltInFilters();
    when(plugin.getHeadCache()).thenReturn(realCache);

    var zed = createPlayer("Zed");
    teleportRelative(zed, 5, 0);
    var other = createPlayer("Other");
    teleportRelative(other, 7, 0);

    var skullNames = skullNames(buildFilteredScreen("r10zzZed;"));

    assertTrue(
        skullNames.contains("Zed"),
        "parameterized filter must intersect with the radial filter, keeping only Zed");
    assertFalse(
        skullNames.contains("TestPlayer"), "Zed-only custom filter must drop the prompting player");
    assertFalse(skullNames.contains("Other"), "Zed-only custom filter must drop Other");
    assertEquals(1, skullNames.size(), "exactly one head must survive the intersection");
  }

  /**
   * Regression: a dash in a typed filter name dropped the whole filter, so the picker listed every
   * player.
   */
  @Test
  void typedFilterNameWithADashReachesTheFilterInFull() throws Exception {
    stubRealCacheWithBuiltins().registerFilter(new NameMatchFilter());
    createPlayer("Senior-Mod");
    createPlayer("Senior");
    createPlayer("Mod");
    var typed =
        new CommandLineParser().parse("/msg <p:zzSenior-Mod;s:Choose>").promptTags().getFirst();

    var skullNames = skullNames(picker(player, typed, null, List.of()));

    assertEquals(List.of("Senior-Mod"), skullNames);
  }

  /**
   * Regression: a plain head (offline-mode UUID, no skin) has no owning player, but clicking it
   * must still answer the prompt with that player's name.
   */
  @Test
  void clickingPlainHeadSelectsItsPlayer() throws Exception {
    var realCache = stubRealCacheWithBuiltins();
    var plain = offlinePlayer("PlainClick");
    var head = realCache.getHeadFor(plain).orElseThrow();
    assertNull(((SkullMeta) head.getItemMeta()).getOwningPlayer(), "fixture must be a plain head");

    selectHead(screen, head.clone());

    assertNotNull(resultRef.get(), "clicking a plain head must answer the prompt");
    assertEquals("PlainClick", resultRef.get().answer());
  }

  /** Regression: filter formats must apply to plain heads too. */
  @Test
  void filterFormatAppliesToPlainHeads() throws Exception {
    stubRealCacheWithBuiltins();
    var plain = offlinePlayer("PlainNearby");
    teleportRelative(plain, 5, 0);

    var colors = skullDisplayColors(buildFilteredScreen("r10s"));

    assertEquals(1, colors.size(), "the plain head must be listed");
    assertEquals(NamedTextColor.RED, colors.get(0), "the radial format must apply to a plain head");
  }

  /** Online player with an offline-mode (version 3) UUID and no skin. */
  private PlayerMock offlinePlayer(String name) {
    var uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    var offline = new TestPlayerMock(server, name, uuid);
    server.addPlayer(offline);
    offline.teleport(player.getLocation());
    return offline;
  }

  /**
   * Regression: for combined keys, the head display format must come from the FIRST (leftmost)
   * filter only — radial in {@code r10s} — while the remaining filters contribute player sets only.
   * The shared cache entry must keep its global format.
   */
  @Test
  void combinedFiltersUseFirstFilterFormat() throws Exception {
    var realCache = stubRealCacheWithBuiltins();
    var nearby = createPlayer("Nearby");
    teleportRelative(nearby, 5, 0);

    var radialFirstColors = skullDisplayColors(buildFilteredScreen("r10s"));
    assertFalse(radialFirstColors.isEmpty());
    assertTrue(
        radialFirstColors.stream().allMatch(c -> c == NamedTextColor.RED),
        "r10s heads must use the first (radial) filter format");

    var cachedHead = realCache.getHeadFor(nearby);
    assertTrue(cachedHead.isPresent());
    assertEquals(
        NamedTextColor.GOLD,
        cachedHead.get().getItemMeta().displayName().color(),
        "applying a filter format must not mutate the shared cache entry");

    var selfFirstColors = skullDisplayColors(buildFilteredScreen("sr10"));
    assertTrue(
        selfFirstColors.stream().allMatch(c -> c == NamedTextColor.GOLD),
        "sr10 heads must keep the global format when the first filter has no format");
  }

  /**
   * Regression: the same intersection (world ∩ radial) renders with the format of whichever key
   * appears first in the filter string.
   */
  @Test
  void formatFollowsLeftmostFilterKey() throws Exception {
    stubRealCacheWithBuiltins();
    var nearby = createPlayer("Nearby");
    teleportRelative(nearby, 5, 0);

    var worldFirstColors = skullDisplayColors(buildFilteredScreen("wr10"));
    assertTrue(
        worldFirstColors.stream().allMatch(c -> c == NamedTextColor.GOLD),
        "wr10 must use the world format");

    var radialFirstColors = skullDisplayColors(buildFilteredScreen("r10w"));
    assertTrue(
        radialFirstColors.stream().allMatch(c -> c == NamedTextColor.RED),
        "r10w must use the radial format");
  }

  /** Extracts the display-name colors of the resulting skulls. */
  private static List<TextColor> skullDisplayColors(PlayerUIScreen screen) throws Exception {
    var heads = filteredHeads(screen);
    return heads.stream()
        .map(ItemStack::getItemMeta)
        .map(meta -> meta != null ? meta.displayName() : null)
        .filter(Objects::nonNull)
        .map(Component::color)
        .filter(Objects::nonNull)
        .toList();
  }

  /** Extracts the owning-player names from a list of head item stacks. */
  private static List<String> owningPlayerNames(List<ItemStack> heads) {
    return heads.stream()
        .map(ItemStack::getItemMeta)
        .filter(SkullMeta.class::isInstance)
        .map(SkullMeta.class::cast)
        .map(skull -> skull.getOwningPlayer() != null ? skull.getOwningPlayer().getName() : null)
        .filter(Objects::nonNull)
        .toList();
  }

  private static Style findStyleWithColor(Component root) {
    if (root.style().color() != null) return root.style();
    for (Component child : root.children()) {
      Style found = findStyleWithColor(child);
      if (found != null) return found;
    }
    return null;
  }

  /**
   * Custom filter mimicking a hook's parameterized filter: matches {@code zz<name>;} tokens and
   * returns only online players whose name equals the captured parameter.
   */
  @Test
  void uiButtonConstructorValidatesSlotBounds() {
    assertDoesNotThrow(() -> new UIButton(true, 0, "Text", "BARRIER", "Hover", 0));
    assertDoesNotThrow(() -> new UIButton(true, 8, "Text", "BARRIER", "Hover", 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> new UIButton(true, -1, "Text", "BARRIER", "Hover", 0));
    assertThrows(
        IllegalArgumentException.class, () -> new UIButton(true, 9, "Text", "BARRIER", "Hover", 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> new UIButton(true, 53, "Text", "BARRIER", "Hover", 0));
  }

  @Test
  void buildControlPaneRendersHoverTextAsLore() throws Exception {
    var preset =
        new PlayerUiPrompt(
            "player_ui",
            "test-pui",
            "Choose",
            "online",
            new UIButton(true, 0, "&cCancel", "BARRIER", "&7Click to cancel{br}&8Second line", 0),
            new UIButton(true, 1, "&ePrev", "FEATHER", "&7Go back", 0),
            new UIButton(true, 2, "&aNext", "FEATHER", "&7Go forward", 0),
            true);

    var puiScreen = picker(player, tag, preset, List.of());
    var method = PlayerUIScreen.class.getDeclaredMethod("buildControlPane", PromptConfig.class);
    method.setAccessible(true);
    var pane = (StaticPane) method.invoke(puiScreen, promptConfig);

    var display = pane.display();
    var cancelItem = display.getItem(0, 0);
    assertNotNull(cancelItem);
    var cancelMeta = cancelItem.getItem().getItemMeta();
    assertNotNull(cancelMeta);
    assertNotNull(cancelMeta.lore());
    assertEquals(2, cancelMeta.lore().size());

    var prevItem = display.getItem(1, 0);
    assertNotNull(prevItem);
    var prevMeta = prevItem.getItem().getItemMeta();
    assertNotNull(prevMeta);
    assertNotNull(prevMeta.lore());
    assertEquals(1, prevMeta.lore().size());
  }

  /** As PlayerUiPrompt documents: a null preset button uses the default, show:false hides it. */
  @Test
  void nullPresetButtonUsesConfigDefaultAndShowFalseHidesIt() throws Exception {
    var preset =
        new PlayerUiPrompt(
            "player_ui",
            "test-pui",
            "Choose",
            null,
            null,
            new UIButton(false, 0, "&ePrev", "FEATHER", "&7Go back", 0),
            null,
            true);

    var display = controlPane(picker(player, tag, preset, List.of())).display();

    assertEquals(Material.BARRIER, display.getItem(4, 0).getItem().getType(), "default cancel");
    assertEquals(Material.FEATHER, display.getItem(6, 0).getItem().getType(), "default next");
    assertNull(display.getItem(0, 0), "show:false hides the previous button");
    assertNull(display.getItem(2, 0), "a hidden preset button does not fall back to the default");
  }

  /** A preset's explicit button keeps its slot over the search button, and the clash is logged. */
  @Test
  void presetButtonWinsItsSlotOverSearchAndClashIsLogged() throws Exception {
    var logger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    var preset =
        new PlayerUiPrompt(
            "player_ui",
            "test-pui",
            "Choose",
            null,
            null,
            null,
            new UIButton(true, 8, "&aNext", "FEATHER", "&7Go forward", 0),
            true);

    var display = controlPane(picker(player, tag, preset, List.of())).display();

    assertEquals(Material.FEATHER, display.getItem(8, 0).getItem().getType(), "preset next");
    verify(logger)
        .warn(
            org.mockito.ArgumentMatchers.contains(
                "search_column uses slot 8 already taken by next_button"));
  }

  /** A preset's explicit button keeps its slot over a config-default button added after it. */
  @Test
  void presetButtonWinsItsSlotOverConfigDefaultButton() throws Exception {
    var logger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    // Preset previous at slot 6, where the default next (column 7) lands afterwards.
    var preset =
        new PlayerUiPrompt(
            "player_ui",
            "test-pui",
            "Choose",
            null,
            null,
            new UIButton(true, 6, "&ePrev", "ARROW", "&7Go back", 0),
            null,
            true);

    var display = controlPane(picker(player, tag, preset, List.of())).display();

    assertEquals(Material.ARROW, display.getItem(6, 0).getItem().getType(), "preset previous");
    verify(logger)
        .warn(
            org.mockito.ArgumentMatchers.contains(
                "next_column uses slot 6 already taken by previous_button"));
  }

  /** A preset's explicit button replaces a config-default button that was added before it. */
  @Test
  void presetButtonReplacesEarlierConfigDefaultButton() throws Exception {
    var logger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    // Preset cancel at slot 2, where the default previous (column 3) was placed first.
    var preset =
        new PlayerUiPrompt(
            "player_ui",
            "test-pui",
            "Choose",
            null,
            new UIButton(true, 2, "&cCancel", "REDSTONE", "&7Cancel", 0),
            null,
            null,
            true);

    var display = controlPane(picker(player, tag, preset, List.of())).display();

    assertEquals(Material.REDSTONE, display.getItem(2, 0).getItem().getType(), "preset cancel");
    verify(logger)
        .warn(
            org.mockito.ArgumentMatchers.contains(
                "cancel_button uses slot 2 and replaces previous_column"));
  }

  /** Among explicit preset buttons the fixed order stays: the later one wins. */
  @Test
  void laterPresetButtonWinsAmongPresetButtons() throws Exception {
    var logger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    var preset =
        new PlayerUiPrompt(
            "player_ui",
            "test-pui",
            "Choose",
            null,
            new UIButton(true, 1, "&cCancel", "REDSTONE", "&7Cancel", 0),
            new UIButton(true, 1, "&ePrev", "ARROW", "&7Go back", 0),
            null,
            true);

    var display = controlPane(picker(player, tag, preset, List.of())).display();

    assertEquals(Material.REDSTONE, display.getItem(1, 0).getItem().getType(), "cancel is later");
    verify(logger)
        .warn(
            org.mockito.ArgumentMatchers.contains(
                "cancel_button uses slot 1 and replaces previous_button"));
  }

  /** Among config-default buttons the fixed order stays: search, added last, wins. */
  @Test
  void searchWinsAmongConfigDefaultButtons() throws Exception {
    var logger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    when(promptConfig.searchColumn()).thenReturn(7);

    var display = controlPane(picker(player, tag, null, List.of())).display();

    assertEquals(Material.NAME_TAG, display.getItem(6, 0).getItem().getType(), "search");
    verify(logger)
        .warn(
            org.mockito.ArgumentMatchers.contains(
                "search_column uses slot 6 and replaces next_column"));
  }

  private StaticPane controlPane(PlayerUIScreen puiScreen) throws Exception {
    var method = PlayerUIScreen.class.getDeclaredMethod("buildControlPane", PromptConfig.class);
    method.setAccessible(true);
    return (StaticPane) method.invoke(puiScreen, promptConfig);
  }

  @Test
  void buildControlPaneAndEmptyItemApplyItemModelsWithoutDuplicateWarnings() throws Exception {
    installItemModelCapture();
    var logger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    when(promptConfig.previousItemModel()).thenReturn("mypack:pui/prev");
    when(promptConfig.nextItemModel()).thenReturn("mypack:pui/next");
    when(promptConfig.cancelItemModel()).thenReturn("Bad:Cancel");
    when(promptConfig.searchItemModel()).thenReturn("mypack:pui/search");
    when(promptConfig.emptyItemModel()).thenReturn("mypack:pui/empty");

    var display = controlPane(screen).display();
    assertEquals("mypack:pui/prev", capturedItemModel(display.getItem(2, 0).getItem()));
    assertEquals("mypack:pui/next", capturedItemModel(display.getItem(6, 0).getItem()));
    assertNull(capturedItemModel(display.getItem(4, 0).getItem()));
    assertEquals("mypack:pui/search", capturedItemModel(display.getItem(8, 0).getItem()));

    var buildEmpty =
        PlayerUIScreen.class.getDeclaredMethod("buildEmptyStateItem", PromptConfig.class);
    buildEmpty.setAccessible(true);
    var emptyItem = (GuiItem) buildEmpty.invoke(screen, promptConfig);
    assertEquals(Material.BARRIER, emptyItem.getItem().getType());
    assertEquals("mypack:pui/empty", capturedItemModel(emptyItem.getItem()));

    // Preset buttons also apply their configured item models cleanly without re-warning.
    var preset =
        new PlayerUiPrompt(
            "player_ui",
            "pui_models",
            "Pick",
            null,
            new UIButton(true, 4, "Cancel", "BARRIER", "H", 0, "Bad:PresetCancel"),
            new UIButton(true, 1, "Prev", "ARROW", "H", 0, "mypack:preset/prev"),
            new UIButton(true, 7, "Next", "ARROW", "H", 0, "mypack:preset/next"),
            true);
    var presetDisplay = controlPane(picker(player, tag, preset, List.of())).display();
    assertEquals("mypack:preset/prev", capturedItemModel(presetDisplay.getItem(1, 0).getItem()));
    assertEquals("mypack:preset/next", capturedItemModel(presetDisplay.getItem(7, 0).getItem()));
    assertNull(capturedItemModel(presetDisplay.getItem(4, 0).getItem()));
    // Warnings belong to PaperConfigLoader (YAML) and PromptFactory (presets), not per render.
    verify(logger, org.mockito.Mockito.never()).warn(org.mockito.ArgumentMatchers.anyString());
  }

  @Test
  void searchAnvilForwardsDedicatedResultAndCancelSettingsAndSyncsNativeBedrock() throws Exception {
    lenient().when(promptConfig.searchAnvilItemModel()).thenReturn("mypack:pui/search_input");
    lenient().when(promptConfig.searchResultItem()).thenReturn("EMERALD");
    lenient().when(promptConfig.searchResultItemHideTooltips()).thenReturn(true);
    lenient().when(promptConfig.searchResultItemCustomModelData()).thenReturn(101);
    lenient().when(promptConfig.searchResultItemModel()).thenReturn("mypack:pui/search_result");
    lenient().when(promptConfig.searchResultItemEnchanted()).thenReturn(true);
    lenient().when(promptConfig.searchCancelItem()).thenReturn("RED_DYE");
    lenient().when(promptConfig.searchCancelItemText()).thenReturn("&cBack");
    lenient().when(promptConfig.searchCancelItemHideTooltips()).thenReturn(true);
    lenient().when(promptConfig.searchCancelItemCustomModelData()).thenReturn(202);
    lenient().when(promptConfig.searchCancelItemModel()).thenReturn("mypack:pui/search_cancel");
    lenient().when(promptConfig.searchCancelItemEnchanted()).thenReturn(true);
    lenient().when(promptConfig.searchCancelItemHoverText()).thenReturn("&7Return");
    // Unrelated sections must not override the dedicated search anvil settings.
    lenient().when(promptConfig.cancelItem()).thenReturn("BARRIER");
    lenient().when(promptConfig.cancelItemModel()).thenReturn("mypack:pui/chest_cancel");
    lenient().when(promptConfig.anvilResultItem()).thenReturn("PAPER");
    lenient().when(promptConfig.resultItemItemModel()).thenReturn("mypack:anvil/result");

    var javaAnvil = mock(AnvilInputScreen.class);
    var javaScreen = screenWithAnvil(javaAnvil);
    startSearch(javaScreen);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Map<String, String>> javaCaptor = ArgumentCaptor.forClass(Map.class);
    verify(javaAnvil).configure(javaCaptor.capture());
    var javaConfig = javaCaptor.getValue();
    assertEquals("mypack:pui/search_input", javaConfig.get("itemItemModel"));
    assertEquals("EMERALD", javaConfig.get("anvilResultItem"));
    assertEquals("true", javaConfig.get("resultItemHideTooltips"));
    assertEquals("101", javaConfig.get("resultItemCustomModelData"));
    assertEquals("mypack:pui/search_result", javaConfig.get("resultItemItemModel"));
    assertEquals("true", javaConfig.get("resultItemAnvilEnchanted"));
    assertEquals("RED_DYE", javaConfig.get("anvilCancelItem"));
    assertEquals("&cBack", javaConfig.get("cancelItemMessage"));
    assertEquals("true", javaConfig.get("cancelItemHideTooltips"));
    assertEquals("202", javaConfig.get("cancelItemCustomModelData"));
    assertEquals("mypack:pui/search_cancel", javaConfig.get("cancelItemItemModel"));
    assertEquals("true", javaConfig.get("cancelItemAnvilEnchanted"));
    assertEquals("&7Return", javaConfig.get("cancelItemHoverText"));

    var bedrockAnvil = mock(AnvilInputScreen.class);
    var bedrockScreen = screenWithAnvil(bedrockAnvil);
    BedrockUtil.setBedrockChecker(player.getUniqueId()::equals);
    try {
      startSearch(bedrockScreen);
      @SuppressWarnings("unchecked")
      ArgumentCaptor<Map<String, String>> bedrockCaptor = ArgumentCaptor.forClass(Map.class);
      verify(bedrockAnvil).configure(bedrockCaptor.capture());
      var bedrockConfig = bedrockCaptor.getValue();
      assertEquals("EMERALD", bedrockConfig.get("anvilItem"));
      assertEquals("EMERALD", bedrockConfig.get("anvilResultItem"));
      assertEquals("101", bedrockConfig.get("itemCustomModelData"));
      assertEquals("101", bedrockConfig.get("resultItemCustomModelData"));
      assertEquals("mypack:pui/search_result", bedrockConfig.get("itemItemModel"));
      assertEquals("mypack:pui/search_result", bedrockConfig.get("resultItemItemModel"));
      assertEquals("true", bedrockConfig.get("itemHideTooltips"));
      assertEquals("true", bedrockConfig.get("resultItemHideTooltips"));
      assertEquals("true", bedrockConfig.get("itemAnvilEnchanted"));
      assertEquals("true", bedrockConfig.get("resultItemAnvilEnchanted"));
      assertEquals("false", bedrockConfig.get("enableCancelItem"));
    } finally {
      BedrockUtil.reset();
    }
  }

  @Test
  void searchAnvilNormalizesAirAndNonItemMaterialsToPaper() throws Exception {
    lenient().when(promptConfig.searchAnvilItem()).thenReturn("AIR");
    lenient().when(promptConfig.searchResultItem()).thenReturn("AIR");
    lenient().when(promptConfig.searchCancelItem()).thenReturn("WATER");

    var javaAnvil = mock(AnvilInputScreen.class);
    startSearch(screenWithAnvil(javaAnvil));

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Map<String, String>> javaCaptor = ArgumentCaptor.forClass(Map.class);
    verify(javaAnvil).configure(javaCaptor.capture());
    assertEquals("PAPER", javaCaptor.getValue().get("anvilItem"));
    assertEquals("PAPER", javaCaptor.getValue().get("anvilResultItem"));
    assertEquals("PAPER", javaCaptor.getValue().get("anvilCancelItem"));

    var bedrockAnvil = mock(AnvilInputScreen.class);
    BedrockUtil.setBedrockChecker(player.getUniqueId()::equals);
    try {
      startSearch(screenWithAnvil(bedrockAnvil));
      @SuppressWarnings("unchecked")
      ArgumentCaptor<Map<String, String>> bedrockCaptor = ArgumentCaptor.forClass(Map.class);
      verify(bedrockAnvil).configure(bedrockCaptor.capture());
      assertEquals("PAPER", bedrockCaptor.getValue().get("anvilItem"));
      assertEquals("PAPER", bedrockCaptor.getValue().get("anvilResultItem"));
      assertEquals("false", bedrockCaptor.getValue().get("enableCancelItem"));
    } finally {
      BedrockUtil.reset();
    }
  }

  // region Bedrock form search (Geyser-Anvil-Forms)

  private RecordingFormProvider enableFormSearch() {
    when(config.geyserAnvilForms()).thenReturn(true);
    var provider = new RecordingFormProvider();
    hooks.with(dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider.class, provider);
    return provider;
  }

  @Test
  void bedrockFormSearchSubmitsTermAndFiltersHeads() throws Exception {
    stubRealCacheWithBuiltins();
    createPlayer("Nearby");
    createPlayer("Other");
    var provider = enableFormSearch();

    var searchScreen = picker(player, tag, null, List.of());
    searchScreen.open();
    startSearch(searchScreen);

    assertEquals(0, provider.sendCount, "the form must wait for the chest close delay");
    performTicks(PlayerUIScreen.BEDROCK_FORM_SEARCH_DELAY_TICKS);
    assertEquals(1, provider.sendCount);
    assertEquals("&6&lPlayer Search", provider.lastForm.title().replace('§', '&'));

    provider.submit("near");

    assertEquals(List.of("Nearby"), displayedPlayers(player));
  }

  @Test
  void bedrockFormSearchPrefillsCurrentQueryAsRawText() throws Exception {
    stubRealCacheWithBuiltins();
    createPlayer("Nearby");
    var provider = enableFormSearch();

    var searchScreen = picker(player, tag, null, List.of());
    searchScreen.open();
    startSearch(searchScreen);
    performTicks(PlayerUIScreen.BEDROCK_FORM_SEARCH_DELAY_TICKS);
    // A MiniMessage-looking query must round-trip verbatim: it is plain text, never parsed.
    provider.submit("<red>near");

    startSearch(searchScreen);
    performTicks(PlayerUIScreen.BEDROCK_FORM_SEARCH_DELAY_TICKS);

    assertEquals(2, provider.sendCount);
    assertEquals("<red>near", provider.lastForm.defaultText(), "searchQuery must pre-fill raw");
  }

  @Test
  void bedrockFormSearchDismissReopensWithUnchangedQuery() throws Exception {
    stubRealCacheWithBuiltins();
    createPlayer("Nearby");
    createPlayer("Other");
    var provider = enableFormSearch();

    var searchScreen = picker(player, tag, null, List.of());
    searchScreen.open();
    startSearch(searchScreen);
    performTicks(PlayerUIScreen.BEDROCK_FORM_SEARCH_DELAY_TICKS);
    provider.submit("near");
    assertEquals(List.of("Nearby"), displayedPlayers(player));

    startSearch(searchScreen);
    performTicks(PlayerUIScreen.BEDROCK_FORM_SEARCH_DELAY_TICKS);
    provider.dismiss();

    // The previous query is kept, so the same filtered list reopens (a cleared query would
    // show every online player).
    assertEquals(List.of("Nearby"), displayedPlayers(player));
  }

  @Test
  void closingPlayerUiDuringFormDelayCancelsTheForm() throws Exception {
    stubRealCacheWithBuiltins();
    var provider = enableFormSearch();

    var searchScreen = picker(player, tag, null, List.of());
    searchScreen.onResult(resultRef::set);
    searchScreen.open();
    startSearch(searchScreen);

    searchScreen.close();
    performTicks(10);

    assertEquals(0, provider.sendCount, "a closed screen must never send the delayed form");
    assertNull(resultRef.get());
  }

  @Test
  void closingPlayerUiWhileFormOpenClosesItWithoutReopening() throws Exception {
    stubRealCacheWithBuiltins();
    var provider = enableFormSearch();

    var searchScreen = picker(player, tag, null, List.of());
    searchScreen.onResult(resultRef::set);
    searchScreen.open();
    startSearch(searchScreen);
    performTicks(PlayerUIScreen.BEDROCK_FORM_SEARCH_DELAY_TICKS);
    assertEquals(1, provider.sendCount);

    searchScreen.close();
    performTicks(5);

    assertEquals(1, provider.closeCount, "closing must dismiss the open Bedrock form");
    provider.submit("late");
    assertNull(resultRef.get(), "late form responses after close must be ignored");
  }

  @Test
  void failedBedrockFormSearchFallsBackToAnvil() throws Exception {
    stubRealCacheWithBuiltins();
    createPlayer("Nearby");
    var provider = enableFormSearch();
    provider.sendResult = false;
    var anvil = mock(AnvilInputScreen.class);
    var searchScreen = screenWithAnvil(anvil);
    searchScreen.open();
    startSearch(searchScreen);

    performTicks(PlayerUIScreen.BEDROCK_FORM_SEARCH_DELAY_TICKS);

    assertEquals(1, provider.sendCount);
    verify(anvil).open();
  }

  @Test
  void quittingDuringFormDelayCancelsFormAndSkipsFallbackSearch() throws Exception {
    stubRealCacheWithBuiltins();
    var provider = enableFormSearch();
    var anvil = mock(AnvilInputScreen.class);
    var searchScreen = screenWithAnvil(anvil);
    openAsPrompt(searchScreen, player);
    searchScreen.onResult(resultRef::set);
    startSearch(searchScreen);

    ((PlayerMock) player).disconnect();
    performTicks(PlayerUIScreen.BEDROCK_FORM_SEARCH_DELAY_TICKS + 5);

    assertEquals(0, provider.sendCount, "quit during the delay must cancel the pending form");
    verify(anvil, never()).open();
    assertFalse(
        searchScreen.onChat(Component.text("near")),
        "no chat search may start for a disconnected player");
    assertNull(resultRef.get());
  }

  @Test
  void disconnectBeforeFormFallbackSkipsAnvilAndChatSearch() throws Exception {
    stubRealCacheWithBuiltins();
    var provider = enableFormSearch();
    provider.sendResult = false;
    var anvil = mock(AnvilInputScreen.class);
    // Deliberately not the player's active prompt: the quit does not close it, so the lifecycle
    // token stays valid, isolating the isOnline guard inside the form's open-failure path.
    var searchScreen = screenWithAnvil(anvil);
    searchScreen.onResult(resultRef::set);
    startSearch(searchScreen);

    ((PlayerMock) player).disconnect();
    performTicks(PlayerUIScreen.BEDROCK_FORM_SEARCH_DELAY_TICKS);

    assertEquals(1, provider.sendCount, "the delayed send must still be attempted");
    verify(anvil, never()).open();
    assertNull(
        ((PlayerMock) player).nextMessage(),
        "a disconnected player must not get a fallback chat search");
    assertFalse(searchScreen.onChat(Component.text("near")));
    assertNull(resultRef.get());
  }

  private static final class RecordingFormProvider
      implements dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider {
    int sendCount;
    int closeCount;
    boolean sendResult = true;
    dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider.TextInputForm lastForm;
    private Consumer<String> onSubmit;
    private Runnable onClose;

    @Override
    public boolean supports(Player player) {
      return true;
    }

    @Override
    public boolean sendTextInputForm(
        Player player,
        dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider.TextInputForm form,
        Consumer<String> onSubmit,
        Runnable onClose) {
      sendCount++;
      lastForm = form;
      this.onSubmit = onSubmit;
      this.onClose = onClose;
      return sendResult;
    }

    @Override
    public void closeForm(Player player) {
      closeCount++;
    }

    void submit(String value) {
      onSubmit.accept(value);
    }

    void dismiss() {
      onClose.run();
    }
  }

  // endregion

  private static class NameMatchFilter extends CacheFilter {
    private final String name;

    NameMatchFilter() {
      this("");
    }

    NameMatchFilter(String name) {
      super(Pattern.compile("zz(\\S+);"), "NameMatch", 1);
      this.name = name;
    }

    @Override
    public CacheFilter reConstruct(String promptKey) {
      var m = getRegexKey().matcher(promptKey);
      return new NameMatchFilter(m.find() ? m.group(1) : "");
    }

    @Override
    public List<Player> filter(Viewer viewer) {
      return Bukkit.getOnlinePlayers().stream()
          .<Player>map(p -> p)
          .filter(p -> p.getName().equals(name))
          .toList();
    }
  }
}

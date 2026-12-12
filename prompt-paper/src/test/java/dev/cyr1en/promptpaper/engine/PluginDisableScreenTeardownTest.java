package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.approval.ApprovalCoordinator;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationGuiHolder;
import dev.cyr1en.promptpaper.screen.item.ItemScreenHolder;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptui.gui.Gui;
import java.util.ArrayList;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * Disabling the plugin while a player has a prompt GUI open. Paper clears {@code isEnabled} before
 * it calls {@code onDisable}, so the player schedulers refuse new tasks, and it unregisters every
 * listener of the plugin right afterwards. A GUI still open at that point has no click guard.
 */
class PluginDisableScreenTeardownTest extends MockBukkitTest {

  private MockedStatic<Bukkit> bukkit;
  private PromptEngine engine;
  private ScreenManager screenManager;

  @BeforeEach
  void init() {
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

    // Paper's main thread and Folia's normal shutdown thread both own the players.
    bukkit.when(() -> Bukkit.isOwnedByCurrentRegion(any(Player.class))).thenReturn(true);
    when(promptConfig.getScreenMappings())
        .thenReturn(
            Map.of(
                "", ScreenType.CHAT,
                "i", ScreenType.ITEM,
                "p", ScreenType.PLAYER,
                "c", ScreenType.CONFIRMATION));
    var headCache = mock(HeadCache.class);
    when(plugin.getHeadCache()).thenReturn(headCache);
    lenient().when(promptConfig.playerUISize()).thenReturn(54);
    lenient().when(promptConfig.skullNameFormat()).thenReturn("&6%s");
    lenient().when(promptConfig.emptyMessage()).thenReturn("&cNo players found!");
    lenient().when(promptConfig.worldFilterFormat()).thenReturn("&6%s");
    lenient().when(promptConfig.radialFilterFormat()).thenReturn("&c%s");
    lenient().when(promptConfig.previousItem()).thenReturn("FEATHER");
    lenient().when(promptConfig.previousColumn()).thenReturn(3);
    lenient().when(promptConfig.previousText()).thenReturn("&7Previous");
    lenient().when(promptConfig.nextItem()).thenReturn("FEATHER");
    lenient().when(promptConfig.nextColumn()).thenReturn(7);
    lenient().when(promptConfig.nextText()).thenReturn("Next");
    lenient().when(promptConfig.cancelItem()).thenReturn("BARRIER");
    lenient().when(promptConfig.cancelColumn()).thenReturn(5);
    lenient().when(promptConfig.cancelText()).thenReturn("&7Cancel");
    lenient().when(promptConfig.searchItem()).thenReturn("NAME_TAG");
    lenient().when(promptConfig.searchColumn()).thenReturn(9);
    lenient().when(promptConfig.searchText()).thenReturn("&6Search");

    engine = new PromptEngine(plugin, scheduler);
    var factory = new PromptFactory(plugin);
    screenManager = new ScreenManager(plugin, engine, factory, scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    when(plugin.getPromptFactory()).thenReturn(factory);
    when(plugin.getScreenManager()).thenReturn(screenManager);
    doCallRealMethod().when(plugin).onDisable();
  }

  @AfterEach
  void closeStatic() {
    if (bukkit != null) bukkit.close();
  }

  /** What Paper's {@code disablePlugin} does around {@code onDisable}. */
  private void disablePlugin() {
    when(plugin.isEnabled()).thenReturn(false);
    when(plugin.isPluginActive()).thenReturn(false);
    plugin.onDisable();
    HandlerList.unregisterAll((org.bukkit.plugin.Plugin) plugin);
  }

  /** The top inventory the player has open, or null when only their own inventory is open. */
  private static Inventory top(Player player) {
    var view = player.getOpenInventory();
    var top = view == null ? null : view.getTopInventory();
    return top == null || top.getType() == InventoryType.CRAFTING ? null : top;
  }

  private static boolean clickTopSlot(Player player, int slot, ClickType click) {
    var event =
        new InventoryClickEvent(
            player.getOpenInventory(),
            InventoryType.SlotType.CONTAINER,
            slot,
            click,
            click == ClickType.SHIFT_LEFT
                ? InventoryAction.MOVE_TO_OTHER_INVENTORY
                : InventoryAction.PICKUP_ALL);
    Bukkit.getPluginManager().callEvent(event);
    return event.isCancelled();
  }

  @Test
  void disableClosesTheItemPickerSoItsCopiesCannotBeTaken() {
    var player = createPlayer("ItemUser");
    player.getInventory().setItem(0, new ItemStack(Material.DIAMOND_BLOCK, 64));
    screenManager.startSession(player, "say <i:Pick>");
    assertInstanceOf(ItemScreenHolder.class, top(player).getHolder());

    disablePlugin();

    assertNull(top(player), "item picker left open");
    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void itemPickerClosesOnTheOwningRegionWhenShutdownWorkCanStillRun() {
    var pending = new ArrayList<Runnable>();
    var manager =
        new ScreenManager(
            plugin,
            engine,
            new PromptFactory(plugin),
            scheduler,
            null,
            p -> (task, retired) -> pending.add(task));
    when(plugin.getScreenManager()).thenReturn(manager);
    var player = createPlayer("RegionUser");
    player.getInventory().setItem(0, new ItemStack(Material.DIAMOND_BLOCK, 64));
    manager.startSession(player, "say <i:Pick>");
    assertInstanceOf(ItemScreenHolder.class, top(player).getHolder());

    manager.teardownBuiltInScreens();

    assertEquals(1, pending.size());
    assertInstanceOf(ItemScreenHolder.class, top(player).getHolder());
    assertTrue(clickTopSlot(player, 27, ClickType.SHIFT_LEFT), "guard the copied hotbar stack");
    pending.getFirst().run();
    assertNull(top(player));
    assertFalse(manager.hasActiveScreen(player));
  }

  @Test
  void liveDisableClosesOnlyThePickersOwnedByTheCurrentRegion() {
    var local = createPlayer("Local");
    var remote = createPlayer("Remote");
    screenManager.startSession(local, "say <i:Pick>");
    screenManager.startSession(remote, "msg <p:Who?> hi");
    var foreignInventory = top(remote);
    assertInstanceOf(ItemScreenHolder.class, top(local).getHolder());
    assertTrue(Gui.getGui(foreignInventory) != null);
    bukkit.when(() -> Bukkit.isOwnedByCurrentRegion(remote)).thenReturn(false);

    disablePlugin();

    assertNull(top(local));
    assertFalse(screenManager.hasActiveScreen(local));
    assertFalse(screenManager.hasActiveScreen(remote));
    // A disabled plugin cannot schedule the foreign close. Simulate returning to the owner.
    bukkit.when(() -> Bukkit.isOwnedByCurrentRegion(remote)).thenReturn(true);
    assertEquals(foreignInventory, top(remote));
    remote.closeInventory();
  }

  @Test
  void disableClosesThePlayerPicker() {
    var player = createPlayer("HeadUser");
    createPlayer("Other");
    screenManager.startSession(player, "msg <p:Who?> hi");
    assertTrue(Gui.getGui(top(player)) != null, "player picker should be open");

    disablePlugin();

    assertNull(top(player), "player picker left open");
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  void disableClosesTheConfirmationGui() {
    var player = createPlayer("ConfirmUser");
    screenManager.startSession(player, "say <c:Proceed? -mode:gui>");
    performOneTick();
    assertInstanceOf(ConfirmationGuiHolder.class, top(player).getHolder());
    assertTrue(clickTopSlot(player, 0, ClickType.LEFT), "the open GUI guards its slots");

    disablePlugin();

    assertNull(top(player), "confirmation GUI left open");
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  void disableShutsDownApprovalCoordinatorThroughGetter() {
    var approvalCoordinator = mock(ApprovalCoordinator.class);
    when(plugin.getApprovalCoordinator()).thenReturn(approvalCoordinator);

    disablePlugin();

    verify(approvalCoordinator).shutdown();
  }
}

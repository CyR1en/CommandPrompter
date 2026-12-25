package dev.cyr1en.promptui.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class GuiRegistryTest {

  private final JavaPlugin plugin = mock(JavaPlugin.class);
  private final Player player = mock(Player.class);
  private final InventoryView view = mock(InventoryView.class);
  private final AtomicInteger clicks = new AtomicInteger();
  private GuiListener listener;
  private MockedStatic<Bukkit> bukkit;

  @BeforeEach
  void setUp() {
    var server = mock(Server.class);
    var storage = mock(PlayerInventory.class);
    when(plugin.getServer()).thenReturn(server);
    when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
    when(player.getInventory()).thenReturn(storage);
    when(player.getOpenInventory()).thenReturn(view);
    when(view.getPlayer()).thenReturn(player);
    when(view.getBottomInventory()).thenReturn(storage);
    when(view.getInventory(0)).thenAnswer(call -> view.getTopInventory());
    listener = new GuiListener(plugin);
    bukkit = mockStatic(Bukkit.class);
    bukkit
        .when(
            () ->
                Bukkit.createInventory(
                    any(InventoryHolder.class), anyInt(), nullable(Component.class)))
        .thenAnswer(
            call -> {
              var inventory = mock(Inventory.class);
              when(inventory.getHolder()).thenReturn(call.getArgument(0));
              return inventory;
            });
    when(player.openInventory(any(Inventory.class)))
        .thenAnswer(
            call -> {
              Inventory inventory = call.getArgument(0);
              when(view.getTopInventory()).thenReturn(inventory);
              listener.onInventoryOpen(new InventoryOpenEvent(view));
              return view;
            });
  }

  @AfterEach
  void tearDown() {
    Gui.clearRegistry();
    bukkit.close();
  }

  @Test
  void lookupNeverAsksTheInventoryForItsHolder() {
    var inventory = Bukkit.createInventory(chest(), 27, (Component) null);

    assertNull(Gui.getGui(inventory));

    verify(inventory, never()).getHolder();
    verify(inventory, never()).getHolder(anyBoolean());
  }

  @Test
  void anotherInventoryIsLeftAloneAndNotAskedForItsHolderOnceItIsOpen() {
    var inventory = mock(Inventory.class);
    player.openInventory(inventory);
    clearInvocations(inventory);

    assertFalse(swapIntoTheTopIsCancelled());
    click();
    close();

    verify(inventory, never()).getHolder();
    verify(inventory, never()).getHolder(anyBoolean());
  }

  @Test
  void guiOpenedDirectlyWhileUnregisteredReceivesClicksAndBlocksTransfers() {
    var gui = chest();
    var inventory = Bukkit.createInventory(gui, 27, (Component) null);
    assertNull(Gui.getGui(inventory));

    player.openInventory(inventory);

    assertSame(gui, Gui.getGui(inventory));
    assertTrue(gui.isViewer(player));
    assertTrue(swapIntoTheTopIsCancelled());
    assertEquals(1, clicks.get());
  }

  @Test
  void cancelledOpenRegistersNothing() {
    var gui = chest();
    var inventory = Bukkit.createInventory(gui, 27, (Component) null);
    when(view.getTopInventory()).thenReturn(inventory);
    var open = new InventoryOpenEvent(view);
    open.setCancelled(true);

    listener.onInventoryOpen(open);

    assertNull(Gui.getGui(inventory));
    assertFalse(gui.isViewer(player));
  }

  @Test
  void shownGuiIsFoundAndReceivesClicks() {
    var gui = chest();

    gui.show(player);
    click();

    assertSame(gui, Gui.getGui(gui.getInventory()));
    assertEquals(1, clicks.get());
  }

  @Test
  void guiShownAgainAfterItsLastCloseIsFoundAndReceivesClicks() {
    var gui = chest();
    gui.show(player);
    close();
    assertFalse(Gui.getGuis().contains(gui));

    gui.show(player);
    click();

    assertSame(gui, Gui.getGui(gui.getInventory()));
    assertEquals(1, clicks.get());
  }

  @Test
  void builtGuiOpenedDirectlyReceivesClicks() {
    var gui = chest();
    gui.update();

    player.openInventory(gui.getInventory());
    click();

    assertTrue(gui.isViewer(player));
    assertEquals(1, clicks.get());
  }

  @Test
  void guiReopenedDirectlyAfterItsLastCloseReceivesClicksAndBlocksTransfers() {
    var gui = chest();
    gui.show(player);
    close();
    assertNull(Gui.getGui(gui.getInventory()));

    player.openInventory(gui.getInventory());

    assertTrue(swapIntoTheTopIsCancelled());
    assertEquals(1, clicks.get());
  }

  /**
   * On Folia two players' events run on two threads. The last viewer's close lands after the second
   * player's open has found the GUI and before it marks its viewer.
   */
  @Test
  void lastViewerClosingDuringAnotherPlayersOpenLeavesTheGuiRegistered() {
    var gui = chest();
    var inventory = Bukkit.createInventory(gui, 27, (Component) null);
    player.openInventory(inventory);
    var other = mock(Player.class);
    var otherView = mock(InventoryView.class);
    var otherStorage = mock(PlayerInventory.class);
    when(other.getInventory()).thenReturn(otherStorage);
    when(otherView.getTopInventory()).thenReturn(inventory);
    when(otherView.getBottomInventory()).thenReturn(otherStorage);
    when(otherView.getInventory(0)).thenReturn(inventory);
    var closes = new AtomicInteger();
    var closeFailure = new AtomicReference<Throwable>();
    when(otherView.getPlayer())
        .thenAnswer(
            call -> {
              if (closes.getAndIncrement() == 0) {
                var closing =
                    new Thread(
                        () ->
                            listener.onInventoryClose(
                                new InventoryCloseEvent(view, InventoryCloseEvent.Reason.PLAYER)));
                closing.setUncaughtExceptionHandler((thread, failure) -> closeFailure.set(failure));
                closing.start();
                closing.join();
              }
              return other;
            });

    listener.onInventoryOpen(new InventoryOpenEvent(otherView));

    assertNull(closeFailure.get());
    assertFalse(gui.isViewer(player));
    assertTrue(gui.isViewer(other));
    assertSame(gui, Gui.getGui(inventory));
    var swap =
        new InventoryClickEvent(
            otherView,
            InventoryType.SlotType.CONTAINER,
            0,
            ClickType.NUMBER_KEY,
            InventoryAction.HOTBAR_SWAP);
    listener.onInventoryClick(swap);
    assertTrue(swap.isCancelled());

    listener.onInventoryClose(
        new InventoryCloseEvent(otherView, InventoryCloseEvent.Reason.PLAYER));

    assertFalse(Gui.getGuis().contains(gui));
    assertFalse(Gui.getActiveGuis().contains(gui));
  }

  private ChestGui chest() {
    var gui = new ChestGui(plugin, 3);
    gui.setOnGlobalClick(event -> clicks.incrementAndGet());
    return gui;
  }

  private void click() {
    listener.onInventoryClick(
        new InventoryClickEvent(
            view, InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL));
  }

  /** A number-key swap would move an item out of the top inventory unless a GUI cancels it. */
  private boolean swapIntoTheTopIsCancelled() {
    var swap =
        new InventoryClickEvent(
            view,
            InventoryType.SlotType.CONTAINER,
            0,
            ClickType.NUMBER_KEY,
            InventoryAction.HOTBAR_SWAP);
    listener.onInventoryClick(swap);
    return swap.isCancelled();
  }

  private void close() {
    listener.onInventoryClose(new InventoryCloseEvent(view, InventoryCloseEvent.Reason.PLAYER));
    when(view.getTopInventory()).thenReturn(null);
  }
}

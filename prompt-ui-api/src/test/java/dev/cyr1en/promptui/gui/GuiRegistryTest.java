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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicInteger;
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
  void unregisteredInventoryHeldByAGuiIsNotFound() {
    var gui = chest();
    var inventory = Bukkit.createInventory(gui, 27, (Component) null);
    assertSame(gui, inventory.getHolder());

    assertNull(Gui.getGui(inventory));
    player.openInventory(inventory);
    click();

    assertEquals(0, clicks.get());
    assertFalse(gui.isViewer(player));
  }

  @Test
  void lookupMissNeverAsksTheInventoryForItsHolder() {
    var inventory = mock(Inventory.class);

    assertNull(Gui.getGui(inventory));
    player.openInventory(inventory);
    click();
    close();

    verify(inventory, never()).getHolder();
    verify(inventory, never()).getHolder(anyBoolean());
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
  void guiReopenedDirectlyAfterItsLastCloseNeedsRegisteringAgain() {
    var gui = chest();
    gui.show(player);
    close();

    player.openInventory(gui.getInventory());
    click();
    assertEquals(0, clicks.get());

    Gui.addInventory(gui.getInventory(), gui);
    click();
    assertEquals(1, clicks.get());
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

  private void close() {
    listener.onInventoryClose(new InventoryCloseEvent(view, InventoryCloseEvent.Reason.PLAYER));
    when(view.getTopInventory()).thenReturn(null);
  }
}

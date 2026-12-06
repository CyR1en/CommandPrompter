package dev.cyr1en.promptui.gui;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptui.inventory.UUIDTagType;
import dev.cyr1en.promptui.pane.PaginatedPane;
import dev.cyr1en.promptui.pane.StaticPane;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

class GuiComponentAndPaneTest {

  private static GuiItem trackedItem(String label, List<String> clicks) {
    var store = new HashMap<NamespacedKey, Object>();
    var pdc = mock(PersistentDataContainer.class);
    doAnswer(
            inv -> {
              store.put(inv.getArgument(0), inv.getArgument(2));
              return null;
            })
        .when(pdc)
        .set(any(NamespacedKey.class), eq(UUIDTagType.INSTANCE), any(UUID.class));
    when(pdc.get(any(NamespacedKey.class), eq(UUIDTagType.INSTANCE)))
        .thenAnswer(inv -> store.get(inv.getArgument(0)));

    var meta = mock(ItemMeta.class);
    when(meta.getPersistentDataContainer()).thenReturn(pdc);

    var stack = mock(ItemStack.class);
    when(stack.clone()).thenReturn(stack);
    when(stack.getItemMeta()).thenReturn(meta);

    var guiItem = new GuiItem(stack, event -> clicks.add(label));
    guiItem.applyUUID();
    return guiItem;
  }

  private static InventoryClickEvent clickOf(GuiItem item) {
    var event = mock(InventoryClickEvent.class);
    when(event.getCurrentItem()).thenReturn(item.getItem());
    return event;
  }

  @Test
  void componentRendersByPriorityAndRoutesClicksToForegroundFirst() {
    var clicks = new ArrayList<String>();
    var component = new GuiComponent(9, 2);

    var bgItem = trackedItem("bg", clicks);
    var lowItem = trackedItem("low", clicks);
    var highItem = trackedItem("high", clicks);
    var hiddenItem = trackedItem("hidden", clicks);

    component.addItem(bgItem, 1, 0);

    var lowPane = new StaticPane(9, 2);
    lowPane.setPriority(1);
    lowPane.addItem(lowItem, 1, 0);
    lowPane.addItem(lowItem, 2, 0);

    var highPane = new StaticPane(3, 1);
    highPane.setPriority(5);
    highPane.addItem(highItem, 0, 0); // offset (1, 0) -> slot (1, 0)

    var hiddenPane = new StaticPane(9, 2);
    hiddenPane.setPriority(10);
    hiddenPane.setVisible(false);
    hiddenPane.addItem(hiddenItem, 1, 0);

    component.addPane(lowPane);
    component.addPane(Slot.of(1, 0), highPane);
    component.addPane(hiddenPane);

    var rendered = component.display();
    assertSame(highItem, rendered.getItem(1, 0), "higher priority visible pane wins");
    assertSame(lowItem, rendered.getItem(2, 0));

    var gui = mock(Gui.class);
    assertTrue(component.click(gui, clickOf(highItem), 1));
    assertTrue(component.click(gui, clickOf(lowItem), 2));
    assertFalse(component.click(gui, clickOf(highItem), 99), "out-of-bounds raw slot");
    assertEquals(List.of("high", "low"), clicks);
  }

  @Test
  void componentPlacesItemsIntoTopAndPlayerInventories() {
    var component = new GuiComponent(9, 1);
    var item = trackedItem("placed", new ArrayList<>());
    component.addItem(item, 4, 0);

    var top = mock(Inventory.class);
    when(top.getSize()).thenReturn(27);
    component.placeItems(top, 0, 1);
    verify(top).setItem(13, item.getItem());

    var playerInv = mock(PlayerInventory.class);
    component.placeItems(playerInv, 0, 2);
    verify(playerInv).setItem(22, item.getItem());
  }

  @Test
  void paginatedPaneClampsWrapsHandlesEmptyAndCopies() {
    var clicks = new ArrayList<String>();
    var empty = new PaginatedPane(9, 1);
    assertEquals(0, empty.getPageCount());
    assertNull(empty.display().getItem(0, 0));
    assertFalse(
        empty.click(
            mock(Gui.class),
            mock(GuiComponent.class),
            mock(InventoryClickEvent.class),
            Slot.of(0, 0)));
    empty.next();
    empty.previous();
    empty.setPage(5);
    assertEquals(0, empty.getPage());

    var page0 = new StaticPane(9, 1);
    var item0 = trackedItem("p0", clicks);
    page0.addItem(item0, 0, 0);

    var page1 = new StaticPane(9, 1);
    var item1 = trackedItem("p1", clicks);
    page1.addItem(item1, 0, 0);

    var paginated = new PaginatedPane(9, 1);
    paginated.addPane(page0);
    paginated.addPane(page1);

    assertSame(item0, paginated.display().getItem(0, 0));
    paginated.next();
    assertEquals(1, paginated.getPage());
    assertSame(item1, paginated.display().getItem(0, 0));
    paginated.next();
    assertEquals(0, paginated.getPage(), "next wraps around");
    paginated.previous();
    assertEquals(1, paginated.getPage(), "previous wraps around");
    paginated.setPage(99);
    assertEquals(1, paginated.getPage(), "setPage clamps high");
    paginated.setPage(-5);
    assertEquals(0, paginated.getPage(), "setPage clamps low");

    assertTrue(
        paginated.click(mock(Gui.class), mock(GuiComponent.class), clickOf(item0), Slot.of(0, 0)));
    assertEquals(List.of("p0"), clicks);

    var copy = paginated.copy();
    assertEquals(2, copy.getPageCount());
    assertEquals(paginated.getPage(), copy.getPage());
  }

  @Test
  void guiItemContainerAndStaticPaneEnforceBounds() {
    assertThrows(IllegalArgumentException.class, () -> new GuiItemContainer(0, 1));
    assertThrows(IllegalArgumentException.class, () -> new StaticPane(1, 0));

    var container = new GuiItemContainer(3, 2);
    var item = trackedItem("x", new ArrayList<>());
    assertThrows(IndexOutOfBoundsException.class, () -> container.setItem(3, 0, item));
    assertNull(container.getItem(3, 0));
    assertNull(container.getRow(2));

    container.fill(item);
    assertEquals(6, container.getCellCount());
    assertNotNull(container.getRow(1)[2]);
    container.clear();
    assertNull(container.getItem(0, 0));

    var pane = new StaticPane(2, 2);
    assertThrows(IllegalArgumentException.class, () -> pane.addItem(item, 2, 0));
  }
}

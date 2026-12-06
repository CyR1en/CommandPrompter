package dev.cyr1en.promptui.inventory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.junit.jupiter.api.Test;

class HumanEntityCacheTest {

  private static ItemStack mockItem(boolean empty) {
    var item = mock(ItemStack.class);
    when(item.clone()).thenReturn(item);
    when(item.isEmpty()).thenReturn(empty);
    when(item.getEnchantments()).thenReturn(Map.of());
    return item;
  }

  @Test
  void storeAndClearIsIdempotentAndRestoresOriginalItems() {
    var cache = new HumanEntityCache();
    var entity = mock(HumanEntity.class);
    var inv = mock(PlayerInventory.class);
    var item = mockItem(false);
    when(entity.getInventory()).thenReturn(inv);
    when(inv.getItem(0)).thenReturn(item);

    assertTrue(cache.storeAndClear(entity));
    assertFalse(cache.storeAndClear(entity), "second store must not overwrite saved snapshot");
    assertTrue(cache.contains(entity));
    assertEquals(1, cache.getCachedEntities().size());

    cache.restoreAndForget(entity);
    assertFalse(cache.contains(entity));
    verify(inv).setItem(0, item);
  }

  @Test
  void storeAndClearRollsBackPartiallyClearedSlotsOnPlatformFailure() {
    var cache = new HumanEntityCache();
    var entity = mock(HumanEntity.class);
    var inv = mock(PlayerInventory.class);
    var item0 = mockItem(false);
    var item1 = mockItem(false);
    when(entity.getInventory()).thenReturn(inv);
    when(inv.getItem(0)).thenReturn(item0);
    when(inv.getItem(1)).thenReturn(item1);
    doNothing().when(inv).setItem(0, null);
    doThrow(new IllegalStateException("slot 1 failed")).when(inv).setItem(1, null);

    assertThrows(IllegalStateException.class, () -> cache.storeAndClear(entity));
    assertFalse(cache.contains(entity));
    verify(inv).setItem(0, item0);
    verify(inv).setItem(1, item1);
  }

  @Test
  void dropAndForgetSkipsEmptyItemsAndDropsNormalItems() {
    var cache = new HumanEntityCache();
    var entity = mock(HumanEntity.class);
    var inv = mock(PlayerInventory.class);
    var world = mock(World.class);
    var location = new Location(world, 1, 2, 3);
    var normal = mockItem(false);
    var empty = mockItem(true);

    when(entity.getInventory()).thenReturn(inv);
    when(entity.getWorld()).thenReturn(world);
    when(entity.getLocation()).thenReturn(location);
    when(inv.getItem(0)).thenReturn(normal);
    when(inv.getItem(1)).thenReturn(empty);

    cache.storeAndClear(entity);
    cache.dropAndForget(entity);

    assertFalse(cache.contains(entity));
    verify(world).dropItemNaturally(location, normal);
    verify(world, never()).dropItemNaturally(location, empty);
  }

  @Test
  void addStoresPickedUpItemsUntilFullAndRestoreAllRestoresEveryone() {
    var cache = new HumanEntityCache();
    var entity = mock(HumanEntity.class);
    var inv = mock(PlayerInventory.class);
    when(entity.getInventory()).thenReturn(inv);

    var pickup = mockItem(false);
    assertFalse(cache.add(entity, pickup), "uncached entity cannot accept items");

    // Fill 35 slots, leaving only slot 35 open.
    for (int i = 0; i < 35; i++) {
      var filler = mockItem(false);
      when(inv.getItem(i)).thenReturn(filler);
    }
    cache.storeAndClear(entity);

    assertTrue(cache.add(entity, pickup));
    assertFalse(cache.add(entity, mockItem(false)), "cache is now full");

    cache.restoreAll();
    assertFalse(cache.contains(entity));
    verify(inv).setItem(35, pickup);
  }

  @Test
  void uuidTagTypeRoundTripsAnyUuid() {
    var ctx = mock(PersistentDataAdapterContext.class);
    var original = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    byte[] bytes = UUIDTagType.INSTANCE.toPrimitive(original, ctx);
    assertEquals(16, bytes.length);
    assertEquals(original, UUIDTagType.INSTANCE.fromPrimitive(bytes, ctx));
    assertEquals(byte[].class, UUIDTagType.INSTANCE.getPrimitiveType());
    assertEquals(UUID.class, UUIDTagType.INSTANCE.getComplexType());
  }
}

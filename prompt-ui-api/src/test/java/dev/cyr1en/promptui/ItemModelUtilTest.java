package dev.cyr1en.promptui;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ItemModelUtilTest {

  @AfterEach
  void tearDown() {
    ItemModelUtil.reset();
  }

  @Test
  void parseAcceptsNamespacedAndBareKeys() {
    assertEquals(
        new NamespacedKey("mypack", "ui/next_arrow"),
        ItemModelUtil.parse("mypack:ui/next_arrow").orElseThrow());
    assertEquals(
        NamespacedKey.minecraft("diamond_sword"),
        ItemModelUtil.parse("diamond_sword").orElseThrow());
    assertEquals(
        new NamespacedKey("my-pack.v2", "icons/btn_01.active"),
        ItemModelUtil.parse("my-pack.v2:icons/btn_01.active").orElseThrow());
    assertTrue(ItemModelUtil.isValid("custom:ui/cancel"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "   ",
        "MyPack:icon",
        "mypack:UpperCase",
        "mypack:with space",
        "a:b:c",
        ":leading_colon",
        "trailing_colon:",
        "mypack:bad\nchar",
        "mypack:bad\u0000char",
        "mypack:semi;colon"
      })
  void parseRejectsInvalidKeys(String raw) {
    assertTrue(ItemModelUtil.parse(raw).isEmpty(), "Expected invalid key to be rejected: " + raw);
    assertFalse(ItemModelUtil.isValid(raw));
  }

  @Test
  void parseRejectsNullAndOversizedKeysIncludingDefaultNamespacePrefix() {
    assertTrue(ItemModelUtil.parse(null).isEmpty());
    var maxLen = "a:" + "b".repeat(ItemModelUtil.MAX_KEY_LENGTH - 2);
    assertTrue(ItemModelUtil.parse(maxLen).isPresent());
    var tooLong = "a:" + "b".repeat(ItemModelUtil.MAX_KEY_LENGTH - 1);
    assertTrue(ItemModelUtil.parse(tooLong).isEmpty());

    // Bare paths receive "minecraft:" (10 chars); canonical form must still stay <= 256 chars.
    var maxBare = "b".repeat(ItemModelUtil.MAX_KEY_LENGTH - "minecraft:".length());
    assertTrue(ItemModelUtil.parse(maxBare).isPresent());
    var tooLongBare = "b".repeat(ItemModelUtil.MAX_KEY_LENGTH - "minecraft:".length() + 1);
    assertTrue(ItemModelUtil.parse(tooLongBare).isEmpty());
  }

  @Test
  void summarizeTruncatesLongValuesAndSanitizesControlChars() {
    var longVal = "BAD_" + "X".repeat(120);
    var summarized = ItemModelUtil.summarize(longVal);
    assertEquals(ItemModelUtil.MAX_LOG_VALUE_LENGTH + 3, summarized.length());
    assertTrue(summarized.endsWith("..."));

    assertEquals("bad?line?end", ItemModelUtil.summarize("bad\nline\rend"));
    assertEquals("null", ItemModelUtil.summarize(null));
  }

  @Test
  void resolveIsSilentOnNullOrBlankAndWarnsWithTruncatedRawOnMalformed() {
    var warnings = new ArrayList<String>();
    assertTrue(ItemModelUtil.resolve(null, "ctx", warnings::add).isEmpty());
    assertTrue(ItemModelUtil.resolve("", "ctx", warnings::add).isEmpty());
    assertTrue(ItemModelUtil.resolve("   ", "ctx", warnings::add).isEmpty());
    assertTrue(warnings.isEmpty());

    var hugeBad = "Bad:" + "A".repeat(200);
    assertTrue(ItemModelUtil.resolve(hugeBad, "test slot", warnings::add).isEmpty());
    assertEquals(1, warnings.size());
    assertTrue(warnings.getFirst().contains("..."));
    assertTrue(warnings.getFirst().contains("test slot"));
    assertFalse(warnings.getFirst().contains(hugeBad));
  }

  @Test
  void applySetsItemModelOnMeta() {
    var meta = mock(ItemMeta.class);
    var warnings = new ArrayList<String>();

    assertTrue(ItemModelUtil.apply(meta, "mypack:ui/arrow", "prev button", warnings::add));
    verify(meta).setItemModel(new NamespacedKey("mypack", "ui/arrow"));
    assertTrue(warnings.isEmpty());
  }

  @Test
  void applyPreParsedKeyWritesToMetaAndItemStack() {
    var stack = mock(ItemStack.class);
    var meta = mock(ItemMeta.class);
    when(stack.getItemMeta()).thenReturn(meta);
    var key = new NamespacedKey("mypack", "catalog/blade");

    assertTrue(ItemModelUtil.apply(stack, key));
    verify(meta).setItemModel(key);
    verify(stack).setItemMeta(meta);

    assertFalse(ItemModelUtil.apply(stack, (NamespacedKey) null));
    assertFalse(ItemModelUtil.apply((ItemMeta) null, key));
  }

  @Test
  void applySkipsOnBlankOrInvalidWithoutTouchingMeta() {
    var meta = mock(ItemMeta.class);
    var warnings = new ArrayList<String>();

    assertFalse(ItemModelUtil.apply(meta, "", "prev button", warnings::add));
    assertFalse(ItemModelUtil.apply(meta, "INVALID!", "prev button", warnings::add));
    verify(meta, never()).setItemModel(any());
    assertEquals(1, warnings.size());
  }

  @Test
  void applyHandlesPre1214LinkageErrorsGracefullyAndWarnsOnce() {
    var warnings = new ArrayList<String>();
    var metaNoSuch = mock(ItemMeta.class);
    doThrow(new NoSuchMethodError("setItemModel")).when(metaNoSuch).setItemModel(any());

    assertFalse(ItemModelUtil.apply(metaNoSuch, "mypack:ui/arrow", "ctx", warnings::add));
    assertFalse(ItemModelUtil.apply(metaNoSuch, "mypack:ui/arrow", "ctx", warnings::add));
    assertEquals(1, warnings.size());
    assertTrue(warnings.getFirst().contains("unavailable"));

    ItemModelUtil.reset();
    warnings.clear();
    var metaAbstract = mock(ItemMeta.class);
    doThrow(new AbstractMethodError("setItemModel")).when(metaAbstract).setItemModel(any());
    assertFalse(ItemModelUtil.apply(metaAbstract, "mypack:ui/arrow", "ctx", warnings::add));
    assertEquals(1, warnings.size());
  }

  @Test
  void customApplierSeamReceivesResolvedKeyAndRestoresOnReset() {
    var seen = new ArrayList<NamespacedKey>();
    var meta = mock(ItemMeta.class);
    ItemModelUtil.setApplier(
        (m, k) -> {
          seen.add(k);
          return true;
        });

    assertTrue(ItemModelUtil.apply(meta, "mypack:ui/custom", "ctx", null));
    assertEquals(1, seen.size());
    assertEquals(new NamespacedKey("mypack", "ui/custom"), seen.getFirst());
    verify(meta, never()).setItemModel(any());

    ItemModelUtil.reset();
    assertTrue(ItemModelUtil.apply(meta, "mypack:ui/native", "ctx", null));
    verify(meta).setItemModel(new NamespacedKey("mypack", "ui/native"));
  }

  @Test
  void applyOnItemStackWritesBackMeta() {
    var stack = mock(ItemStack.class);
    var meta = mock(ItemMeta.class);
    when(stack.getItemMeta()).thenReturn(meta);

    assertTrue(ItemModelUtil.apply(stack, "mypack:catalog/blade", "catalog", null));
    verify(meta).setItemModel(new NamespacedKey("mypack", "catalog/blade"));
    verify(stack).setItemMeta(meta);
  }
}

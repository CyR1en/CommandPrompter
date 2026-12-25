package dev.cyr1en.promptpaper.screen.dialog;

import dev.cyr1en.promptui.ItemModelUtil;
import java.util.function.Consumer;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Builds {@link ItemStack} instances for dialog {@code item} body elements, applying optional
 * {@code minecraft:item_model} overrides. Kept separate from Paper's Dialog API types so it can be
 * unit-tested directly under MockBukkit 1.21.
 */
public final class DialogBodyItems {

  private DialogBodyItems() {}

  public static ItemStack build(
      Material material, int amount, String itemModel, String context, Consumer<String> warn) {
    var stack = new ItemStack(material, amount);
    ItemModelUtil.apply(stack, itemModel, context, warn);
    return stack;
  }
}

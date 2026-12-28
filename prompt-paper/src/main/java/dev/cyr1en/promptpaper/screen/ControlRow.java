package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.sub.ControlItem;
import dev.cyr1en.promptpaper.preset.UIButton;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.ItemModelUtil;
import dev.cyr1en.promptui.gui.GuiItem;
import dev.cyr1en.promptui.pane.StaticPane;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;

/**
 * The buttons in the last row of a menu with pages. A button gets its slot and texts when it is
 * added, not for every page: that logs what is wrong with the settings, and a player could fill the
 * log by turning pages.
 */
public final class ControlRow {
  private static final int SLOTS = 9;

  /**
   * @param explicit whether a preset set it, rather than the settings
   * @param numbered whether the page is written below it
   * @param shown whether it is there now
   */
  private record Control(
      String name,
      UIButton button,
      boolean explicit,
      boolean numbered,
      BooleanSupplier shown,
      Consumer<InventoryClickEvent> action) {}

  private final CommandPrompter plugin;
  private final Player player;
  private final Map<Integer, Control> controls = new TreeMap<>();
  private Supplier<ItemStack> notice = () -> null;
  private int noticeSlot;

  public ControlRow(CommandPrompter plugin, Player player) {
    this.plugin = plugin;
    this.player = player;
  }

  /**
   * Adds the button of a preset, or the one from the settings if the preset leaves it out. When two
   * buttons share a slot, one that a preset sets wins over one from the settings. Otherwise the
   * later one wins.
   *
   * @param name what presets and settings call it, such as {@code previous}
   * @param numbered whether the page is written below it
   */
  public void add(
      String name,
      UIButton fromPreset,
      ControlItem fromSettings,
      boolean numbered,
      Consumer<InventoryClickEvent> action) {
    boolean explicit = fromPreset != null;
    var fullName = name + (explicit ? "_button" : "_column");
    var button = explicit ? fromPreset : configured(fullName, fromSettings);
    if (!button.show()) return;
    int slot = button.slot();
    var other = controls.get(slot);
    boolean otherStays = other != null && other.explicit() && !explicit;
    if (other != null) {
      plugin
          .getPluginLogger()
          .warn(
              "PlayerUI "
                  + fullName
                  + " uses slot "
                  + slot
                  + (otherStays ? " already taken by " : " and replaces ")
                  + other.name()
                  + (otherStays ? ", so it is not shown" : "")
                  + "; give the control buttons different slots");
    }
    if (!otherStays) {
      controls.put(slot, new Control(fullName, button, explicit, numbered, () -> true, action));
    }
  }

  /**
   * Adds a button that is only there at times. A preset can put its own buttons anywhere, so this
   * one never takes a slot from another: it goes to the free one closest to its own. Call this
   * after every {@link #add}.
   */
  public void addOptional(
      String name,
      ControlItem fromSettings,
      BooleanSupplier shown,
      Consumer<InventoryClickEvent> action) {
    var fullName = name + "_column";
    var button = configured(fullName, fromSettings);
    controls.put(
        freeSlot(button.slot()), new Control(fullName, button, false, false, shown, action));
  }

  /**
   * Shows an item that does nothing, in the free slot closest to the left. Call this after every
   * button is added.
   *
   * @param item makes the item for each page, or returns null when there is nothing to say
   */
  public void addNotice(Supplier<ItemStack> item) {
    noticeSlot = freeSlot(0);
    notice = item;
  }

  private int freeSlot(int wanted) {
    return IntStream.range(0, SLOTS)
        .filter(free -> !controls.containsKey(free))
        .boxed()
        .min(Comparator.comparingInt(free -> Math.abs(free - wanted)))
        .orElseThrow();
  }

  /** The button that the settings describe, with its text expanded for the player. */
  private UIButton configured(String name, ControlItem item) {
    int slot = item.column() - 1;
    if (slot < 0 || slot >= SLOTS) {
      plugin
          .getPluginLogger()
          .warn(
              "PlayerUI slot for "
                  + name
                  + " out of bounds (0-8): "
                  + slot
                  + ", clamping to range");
    }
    return new UIButton(
        true,
        Math.clamp(slot, 0, SLOTS - 1),
        PapiTextUtil.expandForPlayer(plugin, player, item.text()),
        item.item(),
        "",
        item.customModelData(),
        item.itemModel());
  }

  /**
   * The row as it looks on one page.
   *
   * @param page the number of the page, from 1 on
   */
  public StaticPane pane(int page, int pages) {
    var line = pageLine(page, pages);
    var pane = new StaticPane(SLOTS, 1);
    controls.forEach(
        (slot, control) -> {
          if (!control.shown().getAsBoolean()) return;
          var item = itemFor(control.button(), control.numbered() ? line : null);
          pane.addItem(new GuiItem(item, control.action()), slot, 0);
        });
    var said = notice.get();
    if (said != null) pane.addItem(new GuiItem(said), noticeSlot, 0);
    return pane;
  }

  /** What {@code PlayerUI.Page-Line} says about this page, or null if it is switched off. */
  private Component pageLine(int page, int pages) {
    var line = plugin.getConfigLoader().getPromptConfig().pageLine();
    if (line == null || line.isBlank()) return null;
    var numbered =
        line.replace("%page%", String.valueOf(page)).replace("%pages%", String.valueOf(pages));
    return ComponentUtil.mini("<!italic>" + PapiTextUtil.expandForPlayer(plugin, player, numbered));
  }

  private static ItemStack itemFor(UIButton button, Component lastLine) {
    var material = Material.matchMaterial(button.buttonIcon());
    var item = new ItemStack(material != null ? material : Material.PAPER);
    item.editMeta(
        meta -> {
          meta.displayName(ComponentUtil.mini("<!italic>" + button.buttonText()));
          var lore = new ArrayList<Component>();
          if (!button.buttonHoverText().isBlank()) {
            for (var line : button.buttonHoverText().split("\\{br}|\\r?\\n|\\\\n")) {
              lore.add(ComponentUtil.mini("<!italic>" + line));
            }
          }
          if (lastLine != null) lore.add(lastLine);
          if (!lore.isEmpty()) meta.lore(lore);
          if (button.customModelData() != 0) {
            var data = meta.getCustomModelDataComponent();
            data.setFloats(List.of((float) button.customModelData()));
            meta.setCustomModelDataComponent(data);
          }
          ItemModelUtil.apply(meta, button.itemModel(), null, null);
        });
    return item;
  }
}

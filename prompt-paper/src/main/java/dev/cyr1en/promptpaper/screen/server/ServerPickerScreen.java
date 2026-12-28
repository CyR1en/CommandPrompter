package dev.cyr1en.promptpaper.screen.server;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.config.sub.ControlItem;
import dev.cyr1en.promptpaper.preset.ServerUiPrompt;
import dev.cyr1en.promptpaper.preset.UIButton;
import dev.cyr1en.promptpaper.screen.AwaitsProxy;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ItemModelUtil;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.gui.ChestGui;
import dev.cyr1en.promptui.gui.Gui;
import dev.cyr1en.promptui.gui.GuiItem;
import dev.cyr1en.promptui.gui.Slot;
import dev.cyr1en.promptui.pane.OutlinePane;
import dev.cyr1en.promptui.pane.StaticPane;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Shows the servers behind the proxy in a chest menu, one page of the proxy's list at a time. */
public final class ServerPickerScreen implements InputScreen, AwaitsProxy {
  private final CommandPrompter plugin;
  private final Player player;
  private final ServerUiPrompt prompt;
  private final PromptConfig config;
  private final ServerList list;
  private final int rows;
  private final int pageSize;
  private final OutlinePane items;
  private Consumer<ScreenResult> callback;
  private Consumer<Throwable> openFailureCallback;
  private ChestGui gui;
  private int offset;
  private int total;
  private boolean waiting;
  private boolean open;

  /**
   * @param wholeNetwork false to offer only the server the player is on
   */
  public ServerPickerScreen(
      CommandPrompter plugin, Player player, ServerUiPrompt prompt, boolean wholeNetwork) {
    this.plugin = plugin;
    this.player = player;
    this.prompt = prompt;
    this.config = plugin.getConfigLoader().getPromptConfig();
    this.list = new ServerList(plugin, player, wholeNetwork);
    this.rows = config.playerUi().size() / 9;
    this.pageSize = 9 * (rows - 1);
    this.items = new OutlinePane(9, rows - 1);
  }

  @Override
  public void open() {
    fetch(0);
  }

  private void fetch(int from) {
    waiting = true;
    list.page(from, pageSize, page -> show(from, page), this::fail);
  }

  private void show(int from, ServerList.Page page) {
    if (page.servers().isEmpty()) {
      fetch(0);
      return;
    }
    waiting = false;
    offset = from;
    total = page.total();
    items.clear();
    for (var server : page.servers()) {
      items.addItem(new GuiItem(itemFor(server), event -> pick(server.name())));
    }
    if (gui == null) openMenu();
    else gui.update();
  }

  private void openMenu() {
    var opening = new ChestGui(plugin, rows);
    gui = opening;
    opening.setTitle(ComponentUtil.mini(prompt.promptText()));
    opening.setOnTopClick(event -> event.setCancelled(true));
    opening.addPane(Slot.of(0, 0), items);
    opening.addPane(Slot.of(0, rows - 1), controls());
    opening.setOnClose(
        event -> {
          if (gui != opening || !open) return;
          gui = null;
          stopWaiting();
          callback.accept(ScreenResult.guiExit());
        });
    opening.update();
    // Another plugin can cancel the open. Then nothing is shown and no close event follows. Paper
    // returns null, or the player's own inventory if a menu was showing before.
    var opened = player.openInventory(opening.getInventory());
    if (opened == null || !opening.getInventory().equals(opened.getTopInventory())) {
      gui = null;
      opening.removeViewer(player);
      Gui.removeInventoryIfUnused(opening);
      throw new IllegalStateException("Inventory opening was cancelled");
    }
    open = true;
  }

  private void turn(int pages) {
    if (waiting || total <= pageSize) return;
    int count = Math.ceilDiv(total, pageSize);
    fetch(Math.floorMod(offset / pageSize + pages, count) * pageSize);
  }

  private void pick(String server) {
    close();
    callback.accept(ScreenResult.answer(server));
  }

  private void cancel() {
    close();
    callback.accept(ScreenResult.manualCancel());
  }

  private void fail(Throwable failure) {
    if (open && failure instanceof ServerList.NoAnswer) {
      // The page stays, and the buttons can ask again.
      waiting = false;
      return;
    }
    if (openFailureCallback != null) openFailureCallback.accept(failure);
  }

  private ItemStack itemFor(ServerList.Server server) {
    var ui = config.serverUi();
    var material = material(server.icon(), material(ui.defaultIcon(), Material.COMPASS));
    var lines =
        Stream.of(
                server.here() ? ui.hereLine() : "",
                server.up()
                    ? ui.playersLine().replace("%players%", Integer.toString(server.players()))
                    : ui.offlineLine())
            .filter(line -> !line.isBlank())
            .map(line -> ComponentUtil.mini(expand(line)))
            .toList();
    return item(material, server.title(), lines, 0, null);
  }

  private static Material material(String name, Material fallback) {
    var material = Material.matchMaterial(name);
    return material != null && material.isItem() && !material.isAir() ? material : fallback;
  }

  private static ItemStack item(
      Material material, Component name, List<Component> lines, int modelData, String itemModel) {
    var item = new ItemStack(material);
    item.editMeta(
        meta -> {
          meta.displayName(upright(name));
          meta.lore(lines.stream().map(ServerPickerScreen::upright).toList());
          if (modelData != 0) {
            var data = meta.getCustomModelDataComponent();
            data.setFloats(List.of((float) modelData));
            meta.setCustomModelDataComponent(data);
          }
          ItemModelUtil.apply(meta, itemModel, null, null);
        });
    return item;
  }

  /** Minecraft shows names and lore in italics unless told otherwise. */
  private static Component upright(Component text) {
    return text.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
  }

  private String expand(String text) {
    return PapiTextUtil.expandForPlayer(plugin, player, text);
  }

  /**
   * @param preset whether the preset set this button, rather than the {@code PlayerUI} settings
   */
  private record Control(String name, UIButton button, boolean preset, Runnable action) {}

  /**
   * The row of buttons. If two share a slot, one that the preset set stays, else the later one, as
   * in PlayerUI.
   */
  private StaticPane controls() {
    var ui = config.playerUi();
    var placed = new HashMap<Integer, Control>();
    for (var control :
        List.of(
            control("previous_button", prompt.previousButton(), ui.previous(), () -> turn(-1)),
            control("next_button", prompt.nextButton(), ui.next(), () -> turn(1)),
            control("cancel_button", prompt.cancelButton(), ui.cancel(), this::cancel))) {
      if (!control.button().show()) continue;
      int slot = control.button().slot();
      var other = placed.get(slot);
      boolean otherStays = other != null && other.preset() && !control.preset();
      if (other != null) {
        plugin
            .getPluginLogger()
            .warn(
                "The server picker does not show %s: %s has the same slot (%d)",
                otherStays ? control.name() : other.name(),
                otherStays ? other.name() : control.name(),
                slot);
      }
      if (!otherStays) placed.put(slot, control);
    }
    var pane = new StaticPane(9, 1);
    placed.forEach(
        (slot, control) ->
            pane.addItem(
                new GuiItem(itemFor(control.button()), event -> control.action().run()), slot, 0));
    return pane;
  }

  private Control control(String name, UIButton preset, ControlItem configured, Runnable action) {
    if (preset != null) return new Control(name, preset, true, action);
    var button =
        new UIButton(
            true,
            Math.clamp(configured.column() - 1, 0, 8),
            expand(configured.text()),
            configured.item(),
            "",
            configured.customModelData(),
            configured.itemModel());
    return new Control(name, button, false, action);
  }

  private static ItemStack itemFor(UIButton button) {
    var hover = new ArrayList<Component>();
    if (!button.buttonHoverText().isBlank()) {
      for (var line : button.buttonHoverText().split("\\{br}|\\r?\\n|\\\\n")) {
        hover.add(ComponentUtil.mini(line));
      }
    }
    return item(
        material(button.buttonIcon(), Material.PAPER),
        ComponentUtil.mini(button.buttonText()),
        hover,
        button.customModelData(),
        button.itemModel());
  }

  @Override
  public void stopWaiting() {
    list.cancel();
    open = false;
  }

  @Override
  public void close() {
    stopWaiting();
    if (gui == null) return;
    gui = null;
    player.closeInventory();
  }

  @Override
  public boolean isOpen() {
    return open;
  }

  @Override
  public void onResult(Consumer<ScreenResult> callback) {
    this.callback = callback;
  }

  @Override
  public void onOpenFailure(Consumer<Throwable> callback) {
    this.openFailureCallback = callback;
  }
}

package dev.cyr1en.promptpaper.screen.server;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchSanitizer;
import dev.cyr1en.promptpaper.preset.ServerUiPrompt;
import dev.cyr1en.promptpaper.screen.AwaitsProxy;
import dev.cyr1en.promptpaper.screen.ControlRow;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.gui.ChestGui;
import dev.cyr1en.promptui.gui.Gui;
import dev.cyr1en.promptui.gui.GuiItem;
import dev.cyr1en.promptui.gui.Slot;
import dev.cyr1en.promptui.pane.OutlinePane;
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
  private final ControlRow controls;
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
    this.controls = controls();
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
    if (gui == null) {
      openMenu();
      return;
    }
    gui.getGuiComponent().clearPanes();
    fill(gui);
    gui.update();
  }

  /** Puts the servers of the page into the menu, and the buttons below them. */
  private void fill(ChestGui menu) {
    int pages = Math.max(1, Math.ceilDiv(total, pageSize));
    menu.addPane(Slot.of(0, 0), items);
    menu.addPane(Slot.of(0, rows - 1), controls.pane(offset / pageSize + 1, pages));
  }

  private void openMenu() {
    var opening = new ChestGui(plugin, rows);
    gui = opening;
    opening.setTitle(ComponentUtil.mini(prompt.promptText()));
    opening.setOnTopClick(event -> event.setCancelled(true));
    fill(opening);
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
            .map(line -> upright(ComponentUtil.mini(expand(line))))
            .toList();
    var item = new ItemStack(material);
    item.editMeta(
        meta -> {
          meta.displayName(upright(server.title()));
          meta.lore(lines);
        });
    return item;
  }

  private Material material(String name, Material fallback) {
    var material = Material.matchMaterial(name);
    if (material != null && material.isItem() && !material.isAir()) return material;
    if (!name.isEmpty()) {
      var icon = DispatchSanitizer.sanitizeDetail(name);
      plugin
          .getHeadCache()
          .warnOnce(
              "icon " + icon,
              "There is no item \""
                  + icon
                  + "\", so a server in the menu has another icon. Correct it in the proxy's"
                  + " config.yml, or in ServerUI.Default-Icon here.");
    }
    return fallback;
  }

  /** Minecraft shows names and lore in italics unless told otherwise. */
  private static Component upright(Component text) {
    return text.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
  }

  private String expand(String text) {
    return PapiTextUtil.expandForPlayer(plugin, player, text);
  }

  private ControlRow controls() {
    var ui = config.playerUi();
    var row = new ControlRow(plugin, player);
    row.add("previous", prompt.previousButton(), ui.previous(), true, event -> turn(-1));
    row.add("next", prompt.nextButton(), ui.next(), true, event -> turn(1));
    row.add("cancel", prompt.cancelButton(), ui.cancel(), false, event -> cancel());
    return row;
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

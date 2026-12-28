package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.network.PicksPlayer;
import dev.cyr1en.promptpaper.screen.BedrockFormInputScreen;
import dev.cyr1en.promptpaper.screen.BedrockFormText;
import dev.cyr1en.promptpaper.screen.PromptInputReceiver;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.AnvilInputScreen;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ItemModelUtil;
import dev.cyr1en.promptui.ScreenProvider;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.gui.ChestGui;
import dev.cyr1en.promptui.gui.Gui;
import dev.cyr1en.promptui.gui.GuiItem;
import dev.cyr1en.promptui.gui.Slot;
import dev.cyr1en.promptui.pane.StaticPane;
import dev.cyr1en.promptui.util.BedrockUtil;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Prompt screen that displays players as clickable heads in a paginated chest GUI, with search and
 * navigation controls.
 *
 * <p>The players come from a {@link PlayerSource}, one page at a time. The screen is not open until
 * the first page is there. While it waits for another page, it keeps showing the one it has.
 */
public class PlayerUIScreen implements InputScreen, PromptInputReceiver, PicksPlayer {

  /** Stands for no chat search. A lifecycle token is never negative. */
  private static final long NO_CHAT_SEARCH = -1;

  /** How long the source may take to answer. */
  static final long REPLY_TICKS = Network.REPLY.toMillis() / 50;

  private final CommandPrompter plugin;
  private final Player player;
  private final PromptTag tag;
  private final dev.cyr1en.promptpaper.preset.PlayerUiPrompt puiPrompt;
  private final List<ScreenProvider> providers;
  private Consumer<ScreenResult> callback;
  private Consumer<Throwable> openFailureCallback;
  private ChestGui gui;
  private final PlayerSource source;
  private PlayerSource.Page page;
  private int pageIndex;
  private PickedPlayer picked;
  private String searchQuery;
  private volatile InputScreen searchScreen;

  /** Changes with every question, search and close, so that whatever began before is dropped. */
  private final AtomicLong lifecycleToken = new AtomicLong();

  /** The lifecycle token of the search that waits for a chat message. */
  private final AtomicLong chatSearchToken = new AtomicLong(NO_CHAT_SEARCH);

  private boolean open;

  /** A picker for the players of this server. */
  public PlayerUIScreen(
      CommandPrompter plugin,
      Player player,
      PromptTag tag,
      dev.cyr1en.promptpaper.preset.PlayerUiPrompt puiPrompt,
      List<ScreenProvider> providers) {
    this(
        plugin,
        player,
        tag,
        puiPrompt,
        providers,
        new LocalPlayerSource(
            plugin, player, tag.filter(), puiPrompt == null || puiPrompt.inline()));
  }

  public PlayerUIScreen(
      CommandPrompter plugin,
      Player player,
      PromptTag tag,
      dev.cyr1en.promptpaper.preset.PlayerUiPrompt puiPrompt,
      List<ScreenProvider> providers,
      PlayerSource source) {
    this.plugin = plugin;
    this.player = player;
    this.tag = tag;
    this.puiPrompt = puiPrompt;
    this.providers = providers;
    this.source = source;
  }

  /**
   * Asks for the first page and opens the chest GUI with it. If the page is there at once, the GUI
   * is open when this returns, and a failure to open it is thrown. Otherwise a failure is reported
   * through the open-failure callback.
   */
  @Override
  public void open() {
    plugin
        .getPluginLogger()
        .debug("PlayerUI open for " + player.getName() + " filter=" + tag.filter());
    open = false;
    gui = null;
    showPage(0);
  }

  /** Asks for a page of the current search and shows it when it is there. */
  private void showPage(int index) {
    int size = pageSize();
    ask(
        source.page(searchQuery, index * size, size),
        answer -> show(index, answer.orElseGet(this::noAnswer)));
  }

  /** The heads that fit above the control row. */
  private int pageSize() {
    return plugin.getConfigLoader().getPromptConfig().playerUISize() - 9;
  }

  private PlayerSource.Answer noAnswer() {
    return new PlayerSource.NoPage(
        plugin.getConfigLoader().getI18n().get("player_ui.no_answer", player));
  }

  private void show(int index, PlayerSource.Answer answer) {
    switch (answer) {
      case PlayerSource.NoPage(var reason) -> {
        player.sendMessage(reason);
        if (!open) failOpen(new IllegalStateException("There is no list of players to show"));
      }
      case PlayerSource.Page found when found.rows().isEmpty() && found.total() > 0 && index > 0 ->
          // Players left, and this page with them.
          showPage(Math.min(index - 1, (found.total() - 1) / pageSize()));
      case PlayerSource.Page found -> {
        page = found;
        pageIndex = index;
        if (open) {
          gui.getGuiComponent().clearPanes();
          fillGui();
          gui.update();
        } else {
          openGui();
        }
      }
    }
  }

  /**
   * Hands the source's answer to {@code then}: at once if it is there already, otherwise on the
   * player's scheduler. It is empty if the source failed or took too long. A newer question, a
   * search and a close drop it.
   */
  private <T> void ask(CompletionStage<T> question, Consumer<Optional<T>> then) {
    var token = lifecycleToken.incrementAndGet();
    var answer = question.toCompletableFuture();
    if (answer.isDone()) {
      then.accept(resultOf(answer));
      return;
    }
    var uuid = player.getUniqueId();
    var timeout =
        player
            .getScheduler()
            .runDelayed(
                plugin,
                task -> settle(token, () -> then.accept(Optional.empty())),
                null,
                REPLY_TICKS);
    if (timeout == null) {
      discardScreenState(uuid);
      return;
    }
    answer.whenComplete(
        (value, failure) -> {
          timeout.cancel();
          PlayerExecutor.forPlayer(plugin, player)
              .execute(
                  () -> settle(token, () -> then.accept(resultOf(answer))),
                  () -> {
                    // After a quit this may already be someone else's state: the next session's.
                    if (lifecycleToken.get() == token) discardScreenState(uuid);
                  });
        });
  }

  /** Runs what follows a late answer, unless something else happened since the question. */
  private void settle(long token, Runnable then) {
    if (lifecycleToken.compareAndSet(token, token + 1)) reportingFailure(then);
  }

  private <T> Optional<T> resultOf(CompletableFuture<T> answer) {
    try {
      return Optional.ofNullable(answer.join());
    } catch (CompletionException | CancellationException failure) {
      plugin.getPluginLogger().warn("PlayerUI could not get its players: %s", failure);
      return Optional.empty();
    }
  }

  private void openGui() {
    var promptConfig = plugin.getConfigLoader().getPromptConfig();
    var openingGui = new ChestGui(plugin, promptConfig.playerUISize() / 9);
    gui = openingGui;
    gui.setTitle(ComponentUtil.mini(resolveTitle(promptConfig)));
    gui.setPlayerInventoryUsed(false);

    // Cancel top clicks to prevent item theft from empty slots.
    gui.setOnTopClick(event -> event.setCancelled(true));

    fillGui();

    gui.setOnClose(
        event -> {
          if (gui == openingGui && open) {
            // Also drops a page or a check of a click that is still on its way.
            lifecycleToken.incrementAndGet();
            open = false;
            gui = null;
            if (callback != null) {
              callback.accept(ScreenResult.guiExit());
            }
          }
        });

    gui.update();
    // When another plugin cancels the open, nothing is shown and no close event follows, so the
    // prompt would stay active but invisible. Paper returns null for a cancelled open only when no
    // menu was showing. It closes a showing menu before it asks, and then returns the player's own
    // inventory view. So the open counts only when the picker is the view's top inventory.
    // Otherwise release the GUI and fail the open, as Gui.show does. Gui.show is not used because
    // it closes the current inventory first, and that fires a close event even when no menu is
    // open.
    var pickerInventory = openingGui.getInventory();
    var opened = player.openInventory(pickerInventory);
    if (opened == null || !pickerInventory.equals(opened.getTopInventory())) {
      gui = null;
      openingGui.removeViewer(player);
      Gui.removeInventoryIfUnused(openingGui);
      throw new IllegalStateException("Inventory opening was cancelled");
    }
    open = true;
  }

  /** Puts the heads of the current page and the control row into the empty GUI. */
  private void fillGui() {
    var promptConfig = plugin.getConfigLoader().getPromptConfig();
    int headRows = gui.getRows() - 1;
    var heads = new StaticPane(9, headRows);
    int shown = 0;
    for (var row : page.rows()) {
      var head = row.head().get();
      if (head == null) continue;
      heads.addItem(new GuiItem(head, event -> pick(row.player())), shown % 9, shown / 9);
      shown++;
    }
    if (shown == 0) {
      heads.addItem(buildEmptyStateItem(promptConfig), 4, Math.max(0, (headRows - 1) / 2));
    }
    gui.addPane(Slot.of(0, 0), heads);
    gui.addPane(Slot.of(0, headRows), buildControlPane(promptConfig));
  }

  private int pageCount() {
    return Math.max(1, Math.ceilDiv(page.total(), pageSize()));
  }

  /** Goes on or back by one page. The last page is followed by the first. */
  private void turnPage(int step) {
    showPage(Math.floorMod(pageIndex + step, pageCount()));
  }

  private String resolveTitle(PromptConfig promptConfig) {
    boolean isPreset = puiPrompt != null && !puiPrompt.inline();
    if (!isPreset) {
      var customTitle = promptConfig.playerUICustomTitle();
      if (customTitle != null && !customTitle.isEmpty()) {
        var expanded = PapiTextUtil.expandForPlayer(plugin, player, customTitle);
        if (expanded != null && !expanded.isEmpty()) return expanded;
      }
    }
    return tag.displayText();
  }

  /** Searches for the text, or shows everyone if it is blank. */
  private void search(String text) {
    searchQuery = text == null || text.isBlank() ? null : text;
  }

  /**
   * Runs work that happens outside the screen manager's open, so a failure is reported through the
   * open-failure callback instead of thrown.
   */
  private void reportingFailure(Runnable work) {
    try {
      work.run();
    } catch (RuntimeException | Error failure) {
      failOpen(failure);
    }
  }

  private void failOpen(Throwable failure) {
    invalidateCallbacks();
    if (openFailureCallback != null) openFailureCallback.accept(failure);
    else discardScreenState(player.getUniqueId());
  }

  /**
   * Builds the single non-clickable empty-state item shown when the filtered player list is empty,
   * using the configured {@code PlayerUI.Empty-Message}.
   */
  private GuiItem buildEmptyStateItem(PromptConfig cfg) {
    var item = new ItemStack(Material.BARRIER);
    var meta = item.getItemMeta();
    if (meta != null) {
      meta.displayName(
          ComponentUtil.mini(
              "<!italic>" + PapiTextUtil.expandForPlayer(plugin, player, cfg.emptyMessage())));
      ItemModelUtil.apply(meta, cfg.emptyItemModel(), null, null);
      item.setItemMeta(meta);
    }
    return new GuiItem(item);
  }

  /** The heads of the first page, for the tests. */
  @SuppressWarnings({"unused", "PMD.UnusedPrivateMethod"})
  private List<ItemStack> getFilteredHeads() {
    var answer = source.page(searchQuery, 0, pageSize()).toCompletableFuture().join();
    return ((PlayerSource.Page) answer)
        .rows().stream().map(row -> row.head().get()).filter(Objects::nonNull).toList();
  }

  /** Picks the player a head belongs to, for the tests. The menu itself goes by the UUID. */
  void selectHead(ItemStack head) {
    var name = plugin.getHeadCache().getOwnerName(head);
    var target = name == null ? null : Bukkit.getPlayerExact(name);
    if (target != null) pick(new PickedPlayer(target.getUniqueId(), target.getName(), ""));
  }

  /**
   * Answers the prompt with the player if the source still agrees. If not, nothing is answered and
   * the page is fetched again, because it shows someone who can no longer be picked.
   */
  private void pick(PickedPlayer clicked) {
    ask(
        source.confirm(clicked),
        answer -> {
          var confirmed = answer.flatMap(Function.identity());
          if (confirmed.isEmpty()) {
            showPage(pageIndex);
            return;
          }
          picked = confirmed.get();
          close();
          if (callback != null) callback.accept(ScreenResult.answer(picked.name()));
        });
  }

  @Override
  public PickedPlayer picked() {
    return picked;
  }

  private int validateSlot(int slot, String buttonName) {
    if (slot < 0 || slot > 8) {
      plugin
          .getPluginLogger()
          .warn(
              "PlayerUI slot for "
                  + buttonName
                  + " out of bounds (0-8): "
                  + slot
                  + ", clamping to range");
      return Math.max(0, Math.min(8, slot));
    }
    return slot;
  }

  /** A control button already placed in a slot, and whether a preset set it explicitly. */
  private record PlacedControl(String name, boolean explicit) {}

  /**
   * Adds a control button. A pane slot holds one item, so when two buttons share a slot one of them
   * is dropped, and that is logged so a preset or config with clashing slots is visible. A button
   * set explicitly in a preset wins over one from the config defaults (including search); among
   * buttons of the same origin the later one wins.
   */
  private void addControl(
      StaticPane control,
      Map<Integer, PlacedControl> placed,
      GuiItem item,
      int slot,
      String name,
      boolean explicit) {
    var existing = placed.get(slot);
    if (existing != null) {
      boolean keepExisting = existing.explicit() && !explicit;
      plugin
          .getPluginLogger()
          .warn(
              "PlayerUI "
                  + name
                  + " uses slot "
                  + slot
                  + (keepExisting ? " already taken by " : " and replaces ")
                  + existing.name()
                  + (keepExisting ? ", so it is not shown" : "")
                  + "; give the control buttons different slots");
      if (keepExisting) {
        return;
      }
    }
    placed.put(slot, new PlacedControl(name, explicit));
    control.addItem(item, slot, 0);
  }

  private StaticPane buildControlPane(PromptConfig cfg) {
    var control = new StaticPane(9, 1);
    var placed = new HashMap<Integer, PlacedControl>();

    boolean isPreset = puiPrompt != null && !puiPrompt.inline();

    if (isPreset && puiPrompt.previousButton() != null) {
      var btn = puiPrompt.previousButton();
      if (btn.show()) {
        int slot = validateSlot(btn.slot(), "previous_button");
        addControl(
            control,
            placed,
            buildItem(
                btn.buttonIcon(),
                btn.customModelData(),
                btn.itemModel(),
                btn.buttonText(),
                btn.buttonHoverText(),
                pageLine(cfg),
                event -> turnPage(-1)),
            slot,
            "previous_button",
            true);
      }
    } else {
      int slot = validateSlot(cfg.previousColumn() - 1, "previous_column");
      addControl(
          control,
          placed,
          buildItem(
              cfg.previousItem(),
              cfg.previousCustomModelData(),
              cfg.previousItemModel(),
              PapiTextUtil.expandForPlayer(plugin, player, cfg.previousText()),
              null,
              pageLine(cfg),
              event -> turnPage(-1)),
          slot,
          "previous_column",
          false);
    }

    if (isPreset && puiPrompt.nextButton() != null) {
      var btn = puiPrompt.nextButton();
      if (btn.show()) {
        int slot = validateSlot(btn.slot(), "next_button");
        addControl(
            control,
            placed,
            buildItem(
                btn.buttonIcon(),
                btn.customModelData(),
                btn.itemModel(),
                btn.buttonText(),
                btn.buttonHoverText(),
                pageLine(cfg),
                event -> turnPage(1)),
            slot,
            "next_button",
            true);
      }
    } else {
      int slot = validateSlot(cfg.nextColumn() - 1, "next_column");
      addControl(
          control,
          placed,
          buildItem(
              cfg.nextItem(),
              cfg.nextCustomModelData(),
              cfg.nextItemModel(),
              PapiTextUtil.expandForPlayer(plugin, player, cfg.nextText()),
              null,
              pageLine(cfg),
              event -> turnPage(1)),
          slot,
          "next_column",
          false);
    }

    if (isPreset && puiPrompt.cancelButton() != null) {
      var btn = puiPrompt.cancelButton();
      if (btn.show()) {
        int slot = validateSlot(btn.slot(), "cancel_button");
        addControl(
            control,
            placed,
            buildItem(
                btn.buttonIcon(),
                btn.customModelData(),
                btn.itemModel(),
                btn.buttonText(),
                btn.buttonHoverText(),
                event -> {
                  close();
                  if (callback != null) {
                    callback.accept(ScreenResult.manualCancel());
                  }
                }),
            slot,
            "cancel_button",
            true);
      }
    } else {
      int slot = validateSlot(cfg.cancelColumn() - 1, "cancel_column");
      addControl(
          control,
          placed,
          buildItem(
              cfg.cancelItem(),
              cfg.cancelCustomModelData(),
              cfg.cancelItemModel(),
              PapiTextUtil.expandForPlayer(plugin, player, cfg.cancelText()),
              null,
              event -> {
                close();
                if (callback != null) {
                  callback.accept(ScreenResult.manualCancel());
                }
              }),
          slot,
          "cancel_column",
          false);
    }

    int searchSlot = validateSlot(cfg.searchColumn() - 1, "search_column");
    addControl(
        control,
        placed,
        buildItem(
            cfg.searchItem(),
            cfg.searchCustomModelData(),
            cfg.searchItemModel(),
            PapiTextUtil.expandForPlayer(plugin, player, cfg.searchText()),
            null,
            event -> startSearch()),
        searchSlot,
        "search_column",
        false);

    if (searchQuery != null) {
      int wanted = validateSlot(cfg.searchClearColumn() - 1, "search_clear_column");
      // A preset can put its own buttons anywhere in the row, and a search must stay removable.
      int slot =
          IntStream.range(0, 9)
              .filter(free -> !placed.containsKey(free))
              .boxed()
              .min(Comparator.comparingInt(free -> Math.abs(free - wanted)))
              .orElseThrow();
      control.addItem(
          buildItem(
              cfg.searchClearItem(),
              0,
              null,
              PapiTextUtil.expandForPlayer(plugin, player, cfg.searchClearText()),
              null,
              event -> {
                search(null);
                showPage(0);
              }),
          slot,
          0);
    }

    return control;
  }

  /** The line under Previous and Next, or null when there is none. */
  private Component pageLine(PromptConfig cfg) {
    var line = cfg.pageLine();
    if (page == null || line == null || line.isBlank()) return null;
    var numbered =
        line.replace("%page%", String.valueOf(pageIndex + 1))
            .replace("%pages%", String.valueOf(pageCount()));
    return ComponentUtil.mini("<!italic>" + PapiTextUtil.expandForPlayer(plugin, player, numbered));
  }

  /**
   * Starts a search for a player: tries each {@link ScreenProvider} to open an anvil input first,
   * and falls back to a chat message when no provider succeeds.
   */
  private void startSearch() {
    var token = lifecycleToken.incrementAndGet();
    plugin.getPluginLogger().debug("PlayerUI search started for " + player.getName());
    open = false;
    gui = null;
    player.closeInventory();
    if (tryOpenBedrockFormSearch(token, player.getUniqueId())) return;
    openSearch(0, token, player.getUniqueId());
  }

  /** Delay before the Bedrock search form opens, letting the chest close reach the client first. */
  static final long BEDROCK_FORM_SEARCH_DELAY_TICKS = 2L;

  /**
   * Builds the {@link BedrockFormProvider.TextInputForm} for the PlayerUI search: the anvil item
   * title/text become the form title/label and the current {@link #searchQuery} pre-fills the input
   * as raw plain text (never MiniMessage-parsed).
   */
  BedrockFormProvider.TextInputForm buildSearchBedrockForm(PromptConfig cfg) {
    var title =
        BedrockFormText.format(
            PapiTextUtil.expandForPlayer(plugin, player, cfg.searchAnvilItemTitle()));
    var label =
        BedrockFormText.format(
            PapiTextUtil.expandForPlayer(plugin, player, cfg.searchAnvilItemText()));
    var defaultText = searchQuery != null ? searchQuery : "";
    return new BedrockFormProvider.TextInputForm(title, label, "", defaultText);
  }

  /**
   * Attempts to substitute the search anvil with a delayed Bedrock CustomForm when {@code
   * Geyser-Anvil-Forms} is enabled and a form provider has a session for this player.
   *
   * @return true when the form screen took over the search flow; false to continue with the
   *     anvil/chat search chain
   */
  private boolean tryOpenBedrockFormSearch(long token, UUID playerUuid) {
    var loader = plugin.getConfigLoader();
    if (loader == null) return false;
    var mainConfig = loader.getConfig();
    var hooks = plugin.hooks();
    if (mainConfig == null || !mainConfig.geyserAnvilForms() || hooks == null) return false;
    var formService = hooks.bedrockForms();
    if (formService == null || !formService.hasSession(player)) return false;

    BedrockFormInputScreen formScreen;
    try {
      formScreen =
          new BedrockFormInputScreen(
              plugin,
              player,
              formService,
              buildSearchBedrockForm(loader.getPromptConfig()),
              BEDROCK_FORM_SEARCH_DELAY_TICKS);
    } catch (Throwable t) {
      if (isFatal(t)) throw (Error) t;
      plugin
          .getPluginLogger()
          .debug("PlayerUI bedrock form search could not open: " + t.getMessage());
      return false;
    }
    searchScreen = formScreen;
    formScreen.onResult(result -> handleSearchResult(result, token, formScreen));
    formScreen.onOpenFailure(
        failure -> {
          if (lifecycleToken.get() != token || searchScreen != formScreen) return;
          closeSearchScreen();
          if (isFatal(failure)) {
            // A fatal Error already unwound the form screen; tear this screen down completely
            // and report through onOpenFailure — never fall back to anvil/chat search.
            var failureCallback = openFailureCallback;
            invalidateCallbacks();
            if (failureCallback != null) failureCallback.accept(failure);
            else discardScreenState(playerUuid);
            return;
          }
          if (!player.isOnline()) {
            invalidateCallbacks();
            discardScreenState(playerUuid);
            return;
          }
          openSearch(0, token, playerUuid);
        });
    try {
      if (searchScreen == formScreen) {
        if (lifecycleToken.get() == token) formScreen.open();
        else closeSearchScreen();
      }
      return true;
    } catch (Throwable t) {
      // Only clear when this form screen is still installed; a fallback that onOpenFailure
      // already swapped in must never be clobbered.
      if (searchScreen == formScreen) {
        searchScreen = null;
        try {
          formScreen.close();
        } catch (Throwable closeFailure) {
          plugin
              .getPluginLogger()
              .debug("PlayerUI bedrock form cleanup failed: " + closeFailure.getMessage());
        }
      }
      if (isFatal(t)) throw (Error) t;
      plugin.getPluginLogger().debug("PlayerUI bedrock form search failed: " + t.getMessage());
      // A replacement search screen or a retired lifecycle means the failure is already handled.
      return searchScreen != null || lifecycleToken.get() != token;
    }
  }

  private static boolean isFatal(Throwable t) {
    return t instanceof Error
        && !(t instanceof LinkageError)
        && !(t instanceof ServiceConfigurationError);
  }

  private void openSearch(int firstProvider, long token, UUID playerUuid) {
    if (lifecycleToken.get() != token) return;
    for (int i = firstProvider; i < providers.size(); i++) {
      if (tryOpenAnvilSearch(i, token, playerUuid)) return;
    }
    startChatSearch(token);
  }

  /**
   * Attempts to open an anvil search screen through the given provider.
   *
   * @return true if the provider produced an {@link AnvilInputScreen} that was configured and
   *     opened; false otherwise
   */
  private boolean tryOpenAnvilSearch(int providerIndex, long token, UUID playerUuid) {
    var provider = providers.get(providerIndex);
    AnvilInputScreen attempted = null;
    try {
      var cfg = plugin.getConfigLoader().getPromptConfig();
      var title = PapiTextUtil.expandForPlayer(plugin, player, cfg.searchAnvilItemTitle());
      var candidate = provider.createAnvil(plugin, player, title);
      if (candidate instanceof AnvilInputScreen anvilScreen) {
        attempted = anvilScreen;
        searchScreen = anvilScreen;
        boolean bedrock = BedrockUtil.isBedrockPlayer(player);
        var config = new HashMap<String, String>();
        config.put("enableTitle", "true");
        config.put("customTitle", title);
        var itemText = PapiTextUtil.expandForPlayer(plugin, player, cfg.searchAnvilItemText());
        config.put("promptMessage", itemText);
        config.put("anvilItem", resolveAnvilMaterial(cfg.searchAnvilItem()));
        config.put("itemCustomModelData", String.valueOf(cfg.searchAnvilItemCustomModelData()));
        config.put("itemItemModel", validItemModelOrEmpty(cfg.searchAnvilItemModel()));
        config.put("displayText", itemText);

        var resultMaterial = resolveAnvilMaterial(cfg.searchResultItem());
        var resultModelData = String.valueOf(cfg.searchResultItemCustomModelData());
        var resultItemModel = validItemModelOrEmpty(cfg.searchResultItemModel());
        var resultHideTooltips = String.valueOf(cfg.searchResultItemHideTooltips());
        var resultEnchanted = String.valueOf(cfg.searchResultItemEnchanted());
        config.put("anvilResultItem", resultMaterial);
        config.put("resultItemCustomModelData", resultModelData);
        config.put("resultItemItemModel", resultItemModel);
        config.put("resultItemHideTooltips", resultHideTooltips);
        config.put("resultItemAnvilEnchanted", resultEnchanted);

        config.put("enableCancelItem", String.valueOf(!bedrock));
        config.put("anvilCancelItem", resolveAnvilMaterial(cfg.searchCancelItem()));
        config.put(
            "cancelItemMessage",
            Objects.requireNonNullElse(
                PapiTextUtil.expandForPlayer(plugin, player, cfg.searchCancelItemText()), ""));
        config.put(
            "cancelItemHoverText",
            Objects.requireNonNullElse(
                PapiTextUtil.expandForPlayer(plugin, player, cfg.searchCancelItemHoverText()), ""));
        config.put("cancelItemHideTooltips", String.valueOf(cfg.searchCancelItemHideTooltips()));
        config.put(
            "cancelItemCustomModelData", String.valueOf(cfg.searchCancelItemCustomModelData()));
        config.put("cancelItemItemModel", validItemModelOrEmpty(cfg.searchCancelItemModel()));
        config.put("cancelItemAnvilEnchanted", String.valueOf(cfg.searchCancelItemEnchanted()));

        if (bedrock) {
          // Bedrock predicts a rename recipe with matching input and result items.
          config.put("enableFirstItem", "true");
          config.put("anvilItem", resultMaterial);
          config.put("itemCustomModelData", resultModelData);
          config.put("itemItemModel", resultItemModel);
          config.put("itemHideTooltips", resultHideTooltips);
          config.put("itemAnvilEnchanted", resultEnchanted);
        }
        anvilScreen.configure(config);
        anvilScreen.onResult(result -> handleSearchResult(result, token, anvilScreen));
        anvilScreen.onOpenFailure(
            failure -> {
              if (lifecycleToken.get() != token || searchScreen != anvilScreen) return;
              closeSearchScreen();
              openSearch(providerIndex + 1, token, playerUuid);
            });
        if (searchScreen == anvilScreen) {
          if (lifecycleToken.get() == token) anvilScreen.open();
          else closeSearchScreen();
        }
        plugin
            .getPluginLogger()
            .debug(
                "PlayerUI anvil search provider succeeded: " + provider.getClass().getSimpleName());
        return true;
      }
    } catch (Throwable t) {
      if (attempted != null) {
        if (searchScreen != attempted) return true;
        closeSearchScreen();
      }
      plugin
          .getPluginLogger()
          .debug(
              "PlayerUI anvil search provider "
                  + provider.getClass().getSimpleName()
                  + " failed: "
                  + t.getMessage());
    }
    return false;
  }

  private void handleSearchResult(ScreenResult result, long token, InputScreen source) {
    if (lifecycleToken.get() != token || searchScreen != source) return;
    closeSearchScreen();
    plugin
        .getPluginLogger()
        .debug(
            "PlayerUI anvil search result for "
                + player.getName()
                + " cancelled="
                + result.cancelled()
                + " source="
                + source.getClass().getSimpleName());
    try {
      var task =
          player
              .getScheduler()
              .run(
                  plugin,
                  st -> {
                    if (lifecycleToken.get() != token) return;
                    if (!result.cancelled()) search(result.answer());
                    reportingFailure(() -> showPage(0));
                  },
                  () -> {});
      if (task == null) discardScreenState(player.getUniqueId());
    } catch (Exception e) {
      discardScreenState(player.getUniqueId());
    }
  }

  /**
   * Falls back to the chat-based search: instructs the player to type the search term and waits for
   * the next chat message to use as the search term.
   */
  private void startChatSearch(long token) {
    player.sendMessage(
        plugin.getConfigLoader().getI18n().get("player_ui.search_instruction", player));
    chatSearchToken.set(token);
  }

  /**
   * Takes the first message sent since a chat search started, and searches for it on the player's
   * scheduler. A search whose token is no longer current has ended.
   */
  @Override
  public boolean onChat(Component message) {
    var token = lifecycleToken.get();
    if (!chatSearchToken.compareAndSet(token, NO_CHAT_SEARCH)) return false;
    var term = PlainTextComponentSerializer.plainText().serialize(message);
    var playerUuid = player.getUniqueId();
    try {
      var task =
          player
              .getScheduler()
              .run(
                  plugin,
                  st -> {
                    if (lifecycleToken.get() != token) return;
                    search(term);
                    reportingFailure(() -> showPage(0));
                  },
                  () -> {});
      if (task == null) discardScreenState(playerUuid);
    } catch (Exception e) {
      discardScreenState(playerUuid);
    }
    return true;
  }

  private void closeSearchScreen() {
    var screen = searchScreen;
    searchScreen = null;
    if (screen == null) return;
    try {
      screen.close();
    } catch (Throwable failure) {
      plugin
          .getPluginLogger()
          .debug("PlayerUI search screen cleanup failed: " + failure.getMessage());
    }
  }

  @SuppressWarnings("deprecation")
  private void applyCustomModelData(ItemMeta meta, int cmd) {
    try {
      var comp = meta.getCustomModelDataComponent();
      comp.setFloats(List.of((float) cmd));
      meta.setCustomModelDataComponent(comp);
    } catch (NoSuchMethodError e) {
      meta.setCustomModelData(cmd);
    }
  }

  private GuiItem buildItem(
      String materialName,
      int cmd,
      String itemModel,
      String displayName,
      String hoverText,
      Consumer<InventoryClickEvent> action) {
    return buildItem(materialName, cmd, itemModel, displayName, hoverText, null, action);
  }

  /**
   * @param lastLine a line below the hover text, or null
   */
  private GuiItem buildItem(
      String materialName,
      int cmd,
      String itemModel,
      String displayName,
      String hoverText,
      Component lastLine,
      Consumer<InventoryClickEvent> action) {
    var mat = Material.matchMaterial(materialName);
    if (mat == null) mat = Material.PAPER;
    var item = new ItemStack(mat);
    var meta = item.getItemMeta();
    if (meta != null) {
      meta.displayName(ComponentUtil.mini("<!italic>" + displayName));
      var lore = new ArrayList<Component>();
      if (hoverText != null && !hoverText.isBlank()) {
        for (var line : hoverText.split("\\{br\\}|\\r?\\n|\\\\n")) {
          lore.add(ComponentUtil.mini("<!italic>" + line));
        }
      }
      if (lastLine != null) lore.add(lastLine);
      if (!lore.isEmpty()) meta.lore(lore);
      if (cmd != 0) applyCustomModelData(meta, cmd);
      ItemModelUtil.apply(meta, itemModel, null, null);
      item.setItemMeta(meta);
    }
    return new GuiItem(item, action);
  }

  private static String validItemModelOrEmpty(String raw) {
    return raw != null && ItemModelUtil.isValid(raw) ? raw : "";
  }

  private static String resolveAnvilMaterial(String raw) {
    if (raw == null || raw.isBlank()) return "PAPER";
    var trimmed = raw.trim();
    var mat = Material.matchMaterial(trimmed);
    if (mat == null || mat.isAir() || !mat.isItem()) return "PAPER";
    return trimmed;
  }

  @Override
  public void close() {
    lifecycleToken.incrementAndGet();
    open = false;
    plugin
        .getPluginLogger()
        .debug(
            "PlayerUI closing for "
                + player.getName()
                + " searchActive="
                + (chatSearchToken.get() != NO_CHAT_SEARCH));
    closeSearchScreen();
    if (gui != null) {
      player.closeInventory();
      gui = null;
    }
  }

  public void invalidateCallbacks() {
    lifecycleToken.incrementAndGet();
    open = false;
  }

  private void discardScreenState(java.util.UUID uuid) {
    var manager = plugin.getScreenManager();
    if (manager != null) manager.discardState(uuid);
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

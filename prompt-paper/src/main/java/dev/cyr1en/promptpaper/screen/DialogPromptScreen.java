package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptcore.session.PromptSession;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import dev.cyr1en.promptpaper.config.sub.ServerUiConfig;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.factory.MaterialMapper;
import dev.cyr1en.promptpaper.preset.ActionButtonConfig;
import dev.cyr1en.promptpaper.preset.ActionsSource;
import dev.cyr1en.promptpaper.preset.DialogBodyConfig;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.DialogRow;
import dev.cyr1en.promptpaper.preset.DialogType;
import dev.cyr1en.promptpaper.preset.DialogTypeConfig;
import dev.cyr1en.promptpaper.preset.InputType;
import dev.cyr1en.promptpaper.screen.dialog.ActionButtonAnswers;
import dev.cyr1en.promptpaper.screen.dialog.DialogBodyItems;
import dev.cyr1en.promptpaper.screen.dialog.DialogCompletionContext;
import dev.cyr1en.promptpaper.screen.dialog.DialogConstraints;
import dev.cyr1en.promptpaper.screen.dialog.DialogInputBuilder;
import dev.cyr1en.promptpaper.screen.dialog.DialogInputKind;
import dev.cyr1en.promptpaper.screen.dialog.DialogLifecycle;
import dev.cyr1en.promptpaper.screen.dialog.TabCompletionService;
import dev.cyr1en.promptpaper.screen.server.ServerList;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.DialogScreen;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenResult;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.DialogBase.DialogAfterAction;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.action.DialogActionCallback;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Paper-native dialog screen for inline {@link PromptTag} and preset {@link DialogPrompt}
 * definitions. It supports compound inputs and tab completion as buttons with a text-input
 * fallback.
 */
public class DialogPromptScreen
    implements InputScreen, DialogScreen, PromptInputReceiver, AwaitsProxy {

  private static final int DEFAULT_BUTTON_WIDTH = 200;

  /**
   * Package-private transport seam so MockBukkit tests can exercise dialog open/close lifecycle.
   */
  interface DialogDisplay {
    DialogDisplay NATIVE = (player, showNative) -> showNative.run();

    void show(Player player, Runnable showNative);

    default void close(Player player) {
      player.closeDialog();
    }
  }

  private final CommandPrompter plugin;
  private final Player player;
  private final DialogDisplay display;

  private final PromptTag tag;
  private final List<PromptTag> rows; // 1 row for single, N rows for compound

  private final DialogPrompt dialogPrompt;
  private final List<DialogRow> inputRows;
  private final List<ActionButtonConfig> staticActions;
  private final MaterialMapper materialMapper;

  private final ClickCallback.Options clickOptions;
  private final DialogConfig dialogConfig;
  private final Presentation presentation;
  private final DialogCompletionContext context;
  private final TabCompletionService tabCompletionService;
  private final DialogLifecycle lifecycle;
  private final DialogInputKind kind;
  private final String customTitle;
  private final ServerList serverList;
  private final ServerUiConfig serverUi;

  /** What a server field offers, fetched before the dialog opens. */
  private List<ServerList.Server> servers = List.of();

  private Consumer<Throwable> openFailureCallback;

  /**
   * The number of answers this dialog submits when confirmed, decided and cached at {@link #open()}
   * time (the concrete flow is only known then — e.g. a tab-completion fallback injects an extra
   * input). Used by {@link dev.cyr1en.promptpaper.screen.ScreenManager} to decode the result
   * payload with the correct arity. {@code -1} until the dialog is shown.
   */
  private int effectiveAnswerCount = -1;

  private TabFlowState tabFlowState;
  private TabPageActions<DialogResponseView, DialogAction> tabActions;
  private boolean manualTabEntry;
  private ScheduledTask pendingOpenTask;

  /**
   * Builds a dialog screen from a parsed inline {@link PromptTag}. A server field offers only the
   * server the player is on.
   */
  public DialogPromptScreen(
      CommandPrompter plugin,
      Player player,
      PromptTag tag,
      PromptConfig promptConfig,
      DialogCompletionContext context) {
    this(plugin, player, tag, promptConfig, context, false, DialogDisplay.NATIVE);
  }

  /**
   * Builds a dialog screen from a parsed inline {@link PromptTag}.
   *
   * @param wholeNetwork whether a server field may offer more than the server the player is on
   */
  public DialogPromptScreen(
      CommandPrompter plugin,
      Player player,
      PromptTag tag,
      PromptConfig promptConfig,
      DialogCompletionContext context,
      boolean wholeNetwork) {
    this(plugin, player, tag, promptConfig, context, wholeNetwork, DialogDisplay.NATIVE);
  }

  DialogPromptScreen(
      CommandPrompter plugin,
      Player player,
      PromptTag tag,
      PromptConfig promptConfig,
      DialogCompletionContext context,
      DialogDisplay display) {
    this(plugin, player, tag, promptConfig, context, false, display);
  }

  DialogPromptScreen(
      CommandPrompter plugin,
      Player player,
      PromptTag tag,
      PromptConfig promptConfig,
      DialogCompletionContext context,
      boolean wholeNetwork,
      DialogDisplay display) {
    this.plugin = plugin;
    this.player = player;
    this.display = display != null ? display : DialogDisplay.NATIVE;
    this.tag = tag;
    this.dialogPrompt = null;
    this.inputRows = List.of();
    this.staticActions = List.of();
    this.materialMapper = new MaterialMapper(plugin.getPluginLogger());
    // Keep all rows to align indices with subTags in ScreenManager.
    this.rows = tag.isCompound() ? tag.subTags() : List.of(tag);
    String foundTitle = null;
    for (var row : this.rows) {
      if (DialogInputKind.parse(row.filter()) == DialogInputKind.TITLE) {
        foundTitle = row.displayText();
        break;
      }
    }
    this.customTitle = foundTitle;
    this.clickOptions = clickOptions(tag.timeout());
    this.dialogConfig = promptConfig.dialogConfig();
    this.presentation = new Presentation(plugin, player, dialogConfig);
    this.context = context;
    this.tabCompletionService = new TabCompletionService();
    this.lifecycle = new DialogLifecycle();
    this.kind = computeKind();
    this.serverList = new ServerList(plugin, player, wholeNetwork);
    this.serverUi = promptConfig.serverUi();
  }

  /** Backward-compatible constructor for non-TAB dialogs. Delegates with a null context. */
  public DialogPromptScreen(
      CommandPrompter plugin, Player player, PromptTag tag, PromptConfig promptConfig) {
    this(plugin, player, tag, promptConfig, null);
  }

  /**
   * Builds a dialog screen from a preset {@link DialogPrompt}. The prompt's {@code base} block
   * provides the body elements and, for a confirmation layout, the input rows; the {@code
   * dialog_type} block describes the action layout (confirmation or multi-action). A multi-action
   * layout renders no input rows: it submits exactly one answer (see {@link
   * DialogPrompt#renderedInputs()}).
   *
   * <p>When the dialog type is {@code multi_action} with an {@code actions_source} of {@link
   * ActionsSource#TAB_COMPLETION}, the screen looks up completions via {@link TabCompletionService}
   * and offers searchable pages above the configured {@code MaxButtons} threshold. Without any
   * suggestions it falls back to a single text input.
   */
  public DialogPromptScreen(
      CommandPrompter plugin,
      Player player,
      DialogPrompt dialogPrompt,
      PromptConfig promptConfig,
      DialogCompletionContext context) {
    this(plugin, player, dialogPrompt, promptConfig, context, DialogDisplay.NATIVE);
  }

  DialogPromptScreen(
      CommandPrompter plugin,
      Player player,
      DialogPrompt dialogPrompt,
      PromptConfig promptConfig,
      DialogCompletionContext context,
      DialogDisplay display) {
    this.plugin = plugin;
    this.player = player;
    this.display = display != null ? display : DialogDisplay.NATIVE;
    this.tag = null;
    this.rows = List.of();
    this.dialogPrompt = dialogPrompt;
    var presetTimeout = dialogPrompt.behavior() != null ? dialogPrompt.behavior().timeout() : null;
    var engine = plugin.getEngine();
    this.clickOptions =
        clickOptions(
            engine == null
                ? presetTimeout
                : engine
                    .getSession(player)
                    .flatMap(PromptSession::currentPrompt)
                    .map(PromptTag::timeout)
                    .orElse(presetTimeout));
    this.dialogConfig = promptConfig.dialogConfig();
    this.presentation = new Presentation(plugin, player, dialogConfig);
    this.context = context;
    this.tabCompletionService = new TabCompletionService();
    this.lifecycle = new DialogLifecycle();
    this.materialMapper = new MaterialMapper(plugin.getPluginLogger());
    this.customTitle = dialogPrompt.title();

    this.inputRows = dialogPrompt.renderedInputs();
    var dt = dialogPrompt.dialogType();
    this.staticActions = dt.actions() != null ? dt.actions() : List.of();

    this.kind = computePresetKind();
    this.serverList = new ServerList(plugin, player, true);
    this.serverUi = promptConfig.serverUi();
  }

  /** Convenience overload that defaults the completion context to {@code null}. */
  public DialogPromptScreen(
      CommandPrompter plugin, Player player, DialogPrompt dialogPrompt, PromptConfig promptConfig) {
    this(plugin, player, dialogPrompt, promptConfig, null);
  }

  private DialogInputKind computeKind() {
    if (rows.size() == 1) {
      return DialogInputKind.parse(rows.get(0).filter());
    }
    return DialogInputKind.TEXT;
  }

  private DialogInputKind computePresetKind() {
    if (dialogPrompt.dialogType().type() == DialogType.MULTI_ACTION
        && dialogPrompt.dialogType().actionsSource() == ActionsSource.TAB_COMPLETION) {
      return DialogInputKind.TAB;
    }
    if (!inputRows.isEmpty()) {
      return switch (inputRows.get(0).inputType()) {
        case NUMBER -> DialogInputKind.NUMBER;
        case CHOICE -> DialogInputKind.CHOICE;
        case TEXT -> DialogInputKind.TEXT;
        case SERVER -> DialogInputKind.SERVER;
      };
    }
    return DialogInputKind.TEXT;
  }

  /**
   * Shows the dialog. One that offers servers, or completions in a command that belongs to the
   * proxy, waits for them first, and {@link #isOpen()} is false until then.
   */
  @Override
  public void open() {
    cancelPendingOpen();
    if (!offersServers()) {
      show();
      return;
    }
    serverList.all(
        found -> {
          servers = found;
          show();
        },
        failure -> {
          if (openFailureCallback != null) openFailureCallback.accept(failure);
        });
  }

  private boolean offersServers() {
    return inputRows.stream().anyMatch(row -> row.inputType() == InputType.SERVER)
        || rows.stream()
            .anyMatch(row -> DialogInputKind.parse(row.filter()) == DialogInputKind.SERVER);
  }

  private void show() {
    lifecycle.beginRender();
    clearTabActions();
    manualTabEntry = false;
    if (kind != DialogInputKind.TAB) {
      show(List.of());
      return;
    }
    lifecycle.showWhenReady(
        tabCompletions(),
        task -> PlayerExecutor.forPlayer(plugin, player).execute(task),
        this::show,
        error -> {
          if (openFailureCallback != null) openFailureCallback.accept(error);
        });
  }

  private void show(List<String> completions) {
    if (dialogPrompt != null) {
      // Decide the concrete fallback/completion flow once, from a single
      // completion lookup, before anything is rendered or counted. All
      // downstream preset methods read this snapshot.
      tabFlowState =
          TabFlowState.resolveOnce(
              dialogPrompt.dialogType(),
              dialogPrompt.dialogType().maxButtons() != null
                  ? dialogPrompt.dialogType().maxButtons()
                  : dialogConfig.tab().maxButtons(),
              () -> completions);
      effectiveAnswerCount = computePresetAnswerCount();
      if (tabFlowState.searchable()) {
        showTabPage(tabFlowState.search(""), true);
      } else {
        openFromDialogPrompt();
      }
    } else if (kind == DialogInputKind.TAB) {
      effectiveAnswerCount = 1;
      openTab(completions);
    } else {
      effectiveAnswerCount = computeInlineAnswerCount();
      openStandard();
    }
  }

  /**
   * The number of answers this dialog will submit when confirmed, decided when the concrete flow
   * was built at {@link #open()} time. Returns {@code -1} if the screen has not been opened.
   */
  @Override
  public int effectiveAnswerCount() {
    return effectiveAnswerCount;
  }

  /** Only the explicit manual submit and the empty-list fallback are typed answers. */
  @Override
  public boolean[] typedAnswers() {
    return tabFlowState != null ? tabFlowState.typedAnswers(manualTabEntry) : null;
  }

  /** One answer per answer-bearing inline row; TITLE/BODY layout rows never submit. */
  private int computeInlineAnswerCount() {
    int count = 0;
    for (var row : rows) {
      if (DialogInputKind.parse(row.filter()).isAnswerBearing()) count++;
    }
    return count;
  }

  /**
   * Effective arity of the preset flow actually built, derived from the single open-time {@link
   * TabFlowState} snapshot.
   *
   * <ul>
   *   <li>confirmation → one answer per configured input row (zero allowed)
   *   <li>multi_action (static buttons, completion buttons or the tab-completion fallback's text
   *       input) → exactly one answer
   * </ul>
   */
  private int computePresetAnswerCount() {
    var dt = dialogPrompt.dialogType();
    if (dt.type() == DialogType.MULTI_ACTION) {
      return tabFlowState.multiActionArity();
    }
    return inputRows.size();
  }

  private void openStandard() {
    plugin
        .getPluginLogger()
        .debug(
            "Opening dialog prompt for "
                + player.getName()
                + " key="
                + tag.key()
                + " rows="
                + rows.size()
                + (tag.isCompound() ? " (compound)" : "")
                + " kind="
                + kind);

    present(
        () -> {
          var title = ComponentUtil.mini(effectiveTitle());
          List<DialogBody> bodies = buildInlineBodies();
          List<DialogInput> inputs = buildInputs();
          var dialog = buildDialogWithButtons(title, bodies, inputs);
          player.showDialog(dialog);
        },
        true);
  }

  private void openTab(List<String> completions) {
    int maxButtons = DialogConstraints.from(rows.get(0).filter(), dialogConfig).maxButtons();
    tabFlowState = TabFlowState.resolveOnce(maxButtons, () -> completions);
    if (tabFlowState.searchable()) {
      showTabPage(tabFlowState.search(""), true);
      return;
    }
    present(
        () ->
            player.showDialog(
                tabFlowState.fallback()
                    ? buildTabFallbackDialog()
                    : buildTabMultiActionDialog(tabFlowState.completions())),
        true);
  }

  private Component tabTitle() {
    return tag != null && !tag.displayText().isBlank()
        ? ComponentUtil.mini(tag.displayText())
        : ComponentUtil.mini(effectiveTitle());
  }

  private Dialog buildTabMultiActionDialog(List<String> completions) {
    var buttons = completions.stream().map(this::buildCompletionActionButton).toList();
    return Dialog.create(
        factory ->
            factory
                .empty()
                .base(promptBase(tabTitle()).build())
                .type(
                    io.papermc.paper.registry.data.dialog.type.DialogType.multiAction(
                        buttons, buildExitButton(), 1)));
  }

  /** Inline and preset searches replace only the displayed page, retaining the prompt deadline. */
  private void showTabPage(TabFlowState.Page page, boolean allowDefer) {
    present(
        () -> {
          if (tabActions == null) tabActions = new TabPageActions<>(DialogResponseView::getText);
          tabActions.beginPage();
          var i18n = plugin.getConfigLoader().getI18n();
          var dt = dialogPrompt != null ? dialogPrompt.dialogType() : null;
          var bodies = new ArrayList<DialogBody>();
          if (dt != null) bodies.addAll(buildBodyFromDialogPrompt());
          var visible = page.visible();
          var notice =
              visible.isEmpty()
                  ? i18n.get("dialog.search.empty", player)
                  : i18n.get(
                      "dialog.search.results",
                      player,
                      Placeholder.of("first", String.valueOf(page.offset() + 1)),
                      Placeholder.of("last", String.valueOf(page.offset() + visible.size())),
                      Placeholder.of("count", String.valueOf(page.matches().size())));
          bodies.add(DialogBody.plainMessage(notice));
          var input =
              DialogInputBuilder.buildText(
                  DialogConstraints.from(null, dialogConfig),
                  i18n.get("dialog.search.input", player),
                  tabActions.inputKey(),
                  page.query());

          var buttons = new ArrayList<ActionButton>();
          buttons.add(searchButton("dialog.search.filter", this::filterTab));
          buttons.add(searchButton("dialog.search.submit", this::submitManualTab));
          for (var completion : visible) buttons.add(buildCompletionActionButton(completion));
          if (page.hasPrevious()) {
            buttons.add(
                searchButton("dialog.search.previous", view -> replaceTabPage(page.previous())));
          }
          if (page.hasNext()) {
            buttons.add(searchButton("dialog.search.next", view -> replaceTabPage(page.next())));
          }
          var exit = dt == null ? buildExitButton() : buildExitButton(dt);
          int columns = dt != null && dt.columns() != null && dt.columns() > 0 ? dt.columns() : 1;
          player.showDialog(
              Dialog.create(
                  factory ->
                      factory
                          .empty()
                          .base(promptBase(tabTitle()).body(bodies).inputs(List.of(input)).build())
                          .type(
                              io.papermc.paper.registry.data.dialog.type.DialogType.multiAction(
                                  List.copyOf(buttons), exit, columns))));
        },
        allowDefer);
  }

  private ActionButton searchButton(String key, Consumer<DialogResponseView> action) {
    return ActionButton.builder(plugin.getConfigLoader().getI18n().get(key, player))
        .width(DEFAULT_BUTTON_WIDTH)
        .action(playerAction(action))
        .build();
  }

  private void filterTab(DialogResponseView view) {
    var query = view.getText(tabActions.inputKey());
    if (!DialogConstraints.from(null, dialogConfig).acceptsText(query)) {
      rejectResponse();
      return;
    }
    replaceTabPage(tabFlowState.search(query));
  }

  private void replaceTabPage(TabFlowState.Page page) {
    lifecycle.beginRender();
    try {
      showTabPage(page, false);
    } catch (RuntimeException e) {
      warn("Unable to update completion dialog for " + player.getUniqueId());
      finish(ScreenResult.error());
    }
  }

  private void submitManualTab(DialogResponseView view) {
    var answer =
        readOneAnswer(view, DialogConstraints.from(null, dialogConfig), tabActions.inputKey());
    if (answer == null) {
      rejectResponse();
      return;
    }
    manualTabEntry = true;
    finish(ScreenResult.answer(answer));
  }

  private void onTabClick(String completion) {
    plugin.getPluginLogger().debug("Tab button clicked for " + player.getName());
    finish(ScreenResult.answer(completion));
  }

  private ActionButton buildExitButton() {
    var cancel = presentation.cancel(null);
    return ActionButton.builder(ComponentUtil.mini(cancel.label()))
        .tooltip(ComponentUtil.mini(cancel.tooltip()))
        .action(playerAction(view -> onCancel()))
        .build();
  }

  private Dialog buildTabFallbackDialog() {
    var title = ComponentUtil.mini(effectiveTitle());
    var notice = tabFallbackNotice();
    var label = Component.text(tag.displayText());
    var input = DialogInputBuilder.buildText(DialogConstraints.from(null, dialogConfig), label);
    return buildDialogWithButtons(title, List.of(DialogBody.plainMessage(notice)), List.of(input));
  }

  /** Returns the explicit inline or preset title, or the configured default. */
  private String effectiveTitle() {
    return presentation.title(customTitle);
  }

  private ClickCallback.Options clickOptions(Integer timeoutOverride) {
    int timeout =
        timeoutOverride != null
            ? timeoutOverride
            : plugin.getConfigLoader().getConfig().promptTimeout();
    return DialogLifecycle.clickOptions(DialogLifecycle.responseLifetime(timeout));
  }

  private DialogAction playerAction(Consumer<DialogResponseView> action) {
    if (tabActions != null) return tabActions.bind(action, this::registerPlayerAction);
    long render = lifecycle.render();
    return registerPlayerAction(
        view -> {
          if (lifecycle.isCurrent(render)) action.accept(view);
        });
  }

  private DialogAction registerPlayerAction(Consumer<DialogResponseView> action) {
    return DialogAction.customClick(
        onPlayerThread(plugin, player, lifecycle, action), clickOptions);
  }

  // A cleared search slot can outlive its screen in Paper. Don't capture the completion snapshot.
  private static DialogActionCallback onPlayerThread(
      CommandPrompter plugin,
      Player player,
      DialogLifecycle lifecycle,
      Consumer<DialogResponseView> action) {
    return (view, audience) -> {
      if (!DialogLifecycle.isOwner(player, audience)) return;
      player
          .getScheduler()
          .run(
              plugin,
              task -> {
                if (lifecycle.isOpen()) action.accept(view);
              },
              null);
    };
  }

  private Dialog buildDialogWithButtons(
      Component title, List<DialogBody> bodies, List<DialogInput> inputs) {
    var confirm = presentation.confirm(null);
    var confirmBtn =
        ActionButton.builder(ComponentUtil.mini(confirm.label()))
            .tooltip(ComponentUtil.mini(confirm.tooltip()))
            .action(playerAction(this::onConfirm))
            .build();

    var cancel = presentation.cancel(null);
    var cancelBtn =
        ActionButton.builder(ComponentUtil.mini(cancel.label()))
            .tooltip(ComponentUtil.mini(cancel.tooltip()))
            .action(playerAction(view -> onCancel()))
            .build();

    return Dialog.create(
        factory ->
            factory
                .empty()
                .base(promptBase(title).body(bodies).inputs(inputs).build())
                .type(
                    io.papermc.paper.registry.data.dialog.type.DialogType.confirmation(
                        confirmBtn, cancelBtn)));
  }

  private List<DialogBody> buildInlineBodies() {
    var bodies = new ArrayList<DialogBody>();
    for (var row : rows) {
      var constraints = DialogConstraints.from(row.filter(), dialogConfig);
      if (constraints.kind() == DialogInputKind.BODY) {
        for (var warning : constraints.warnings()) {
          warn("[Dialog] " + warning);
        }
        var bracket = constraints.rawFilter();
        var text = ComponentUtil.mini(row.displayText());
        if ("item".equalsIgnoreCase(bracket)) {
          var mat = materialMapper.resolveOrDefault(row.displayText(), "inline body item");
          var stack =
              DialogBodyItems.build(
                  mat, 1, constraints.bodyItemModel(), "inline body item", this::warn);
          bodies.add(DialogBody.item(stack).build());
        } else {
          if (constraints.width() > 0) {
            bodies.add(DialogBody.plainMessage(text, constraints.width()));
          } else {
            bodies.add(DialogBody.plainMessage(text));
          }
        }
      }
    }
    return bodies;
  }

  private List<DialogInput> buildInputs() {
    var inputs = new ArrayList<DialogInput>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      var row = rows.get(i);
      var constraints = constraintsForInlineRow(row);
      // Skip layout rows; keep indices aligned with subTags.
      if (constraints.kind() == DialogInputKind.TITLE || constraints.kind() == DialogInputKind.BODY)
        continue;
      var label = ComponentUtil.mini(row.displayText());
      var key = keyFor(i);
      inputs.add(buildInput(constraints, label, key));
    }
    return inputs;
  }

  private DialogConstraints constraintsForInlineRow(PromptTag row) {
    var constraints = DialogConstraints.from(row.filter(), dialogConfig);
    return constraints.kind() == DialogInputKind.TAB
        ? DialogConstraints.from(null, dialogConfig)
        : constraints;
  }

  /**
   * {@code "answer"} for the first row, {@code "answer_1"}, {@code "answer_2"}, ... for the rest.
   */
  private static String keyFor(int rowIndex) {
    return rowIndex == 0
        ? DialogInputBuilder.DEFAULT_INPUT_KEY
        : DialogInputBuilder.DEFAULT_INPUT_KEY + "_" + rowIndex;
  }

  private void onConfirm(DialogResponseView view) {
    var answers = new ArrayList<String>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      var constraints = constraintsForInlineRow(rows.get(i));
      if (!constraints.kind().isAnswerBearing()) continue;
      var answer = readOneAnswer(view, constraints, keyFor(i));
      if (answer == null) {
        rejectResponse();
        return;
      }
      answers.add(answer);
    }
    finish(ScreenResult.answer(encodeAnswers(answers)));
  }

  private void onCancel() {
    plugin.getPluginLogger().debug("Dialog cancelled for " + player.getName());
    finish(ScreenResult.manualCancel());
  }

  private void rejectResponse() {
    plugin.getPluginLogger().debug("Rejected invalid dialog response for " + player.getName());
    finish(ScreenResult.error());
  }

  private String readOneAnswer(DialogResponseView view, DialogConstraints constraints, String key) {
    return switch (constraints.kind()) {
      case TEXT -> {
        var value = view.getText(key);
        if (!constraints.acceptsText(value)) yield null;
        var sanitize = tag != null ? tag.sanitize() : dialogPrompt.sanitize();
        yield sanitize ? value : ComponentUtil.miniToLegacy(value);
      }
      case CHOICE -> {
        var value = view.getText(key);
        yield constraints.acceptsChoice(value) ? value : null;
      }
      case SERVER -> {
        var value = view.getText(key);
        yield servers.stream().anyMatch(server -> server.name().equals(value)) ? value : null;
      }
      case NUMBER -> {
        var value = view.getFloat(key);
        if (!constraints.acceptsNumber(value)) yield null;
        yield constraints.formatNumber(Math.clamp(value, constraints.min(), constraints.max()));
      }
      case TAB, TITLE, BODY -> throw new IllegalArgumentException("Expected an input row");
    };
  }

  private void openFromDialogPrompt() {
    plugin
        .getPluginLogger()
        .debug(
            "Opening JSON dialog prompt for "
                + player.getName()
                + " id="
                + dialogPrompt.id()
                + " type="
                + dialogPrompt.dialogType().type()
                + " inputs="
                + inputRows.size());

    present(
        () -> {
          var title = ComponentUtil.mini(effectiveTitle());
          var body = buildBodyFromDialogPrompt();
          var inputs = buildInputsFromDialogPrompt();
          var dialogType = buildDialogTypeFromDialogPrompt();

          player.showDialog(
              Dialog.create(
                  factory ->
                      factory
                          .empty()
                          .base(promptBase(title).body(body).inputs(inputs).build())
                          .type(dialogType)));
        },
        true);
  }

  /**
   * Maps {@link DialogBodyConfig} entries from {@link DialogBaseConfig#body()} into Paper's {@link
   * DialogBody} elements. A {@code plain_message} entry maps to {@link
   * DialogBody#plainMessage(Component)}; an {@code item} entry resolves its material via {@link
   * MaterialMapper} and maps to {@link DialogBody#item(ItemStack)}.
   *
   * <p>When the new path is in a tab-completion fallback state, a body notice is prepended
   * explaining the fallback.
   */
  private List<DialogBody> buildBodyFromDialogPrompt() {
    var bodies = new ArrayList<DialogBody>();
    if (needsTabFallbackNotice()) {
      bodies.add(DialogBody.plainMessage(tabFallbackNotice()));
    }
    var base = dialogPrompt.base();
    if (base != null) {
      for (var entry : base.body()) {
        var mapped = mapBodyEntry(entry);
        if (mapped != null) bodies.add(mapped);
      }
    }
    return List.copyOf(bodies);
  }

  /**
   * Maps a single {@link DialogBodyConfig} to a {@link DialogBody} or null if it can't be mapped.
   */
  private DialogBody mapBodyEntry(DialogBodyConfig config) {
    return switch (config.type()) {
      case PLAIN_MESSAGE -> {
        if (config.content() == null) yield null;
        var text = ComponentUtil.mini(config.content());
        if (config.width() != null && config.width() > 0) {
          yield DialogBody.plainMessage(text, config.width());
        } else {
          yield DialogBody.plainMessage(text);
        }
      }
      case ITEM -> {
        var ctx = "dialog prompt '" + dialogPrompt.id() + "' body item";
        var mat = materialMapper.resolveOrDefault(config.material(), ctx);
        // Paper's item body rejects a stack larger than the item's max stack size.
        int amount = Math.min(config.amount(), Math.max(1, mat.getMaxStackSize()));
        if (amount < config.amount()) {
          plugin
              .getPluginLogger()
              .warn(
                  "Dialog prompt '"
                      + dialogPrompt.id()
                      + "' body item amount "
                      + config.amount()
                      + " exceeds the max stack size of "
                      + mat
                      + "; showing "
                      + amount);
        }
        var stack = DialogBodyItems.build(mat, amount, config.itemModel(), ctx, this::warn);
        yield DialogBody.item(stack).build();
      }
    };
  }

  private void warn(String message) {
    if (plugin != null && plugin.getPluginLogger() != null) {
      plugin.getPluginLogger().warn(message);
    }
  }

  /**
   * Builds the {@link DialogInput} list for the new path. Each rendered {@link DialogRow} is
   * converted to a {@link DialogConstraints} record and handed to the existing {@link
   * DialogInputBuilder}; a multi-action dialog renders none. For {@code tab_completion} dialogs
   * that fall back to a confirmation layout, the single text input (under the reserved key {@code
   * answer}) is the only input, so the user can type the value manually.
   */
  private List<DialogInput> buildInputsFromDialogPrompt() {
    var inputs = new ArrayList<DialogInput>(inputRows.size() + 1);
    for (int i = 0; i < inputRows.size(); i++) {
      var row = inputRows.get(i);
      var label = ComponentUtil.mini(row.label());
      var key = keyFor(i);
      inputs.add(buildInput(constraintsForPresetRow(row), label, key));
    }
    if (needsTabFallbackNotice()) {
      var fallbackLabel = ComponentUtil.mini(effectiveTitle());
      var textConstraints = DialogConstraints.from(null, dialogConfig);
      inputs.add(
          DialogInputBuilder.buildText(
              textConstraints, fallbackLabel, DialogInputBuilder.FALLBACK_INPUT_KEY));
    }
    return List.copyOf(inputs);
  }

  private DialogConstraints constraintsForPresetRow(DialogRow row) {
    return switch (row.inputType()) {
      case TEXT -> constraintsForTextRow(row);
      case NUMBER -> constraintsForNumberRow(row);
      case CHOICE -> constraintsForChoiceRow(row);
      case SERVER -> DialogConstraints.from("server", dialogConfig);
    };
  }

  private DialogInput buildInput(DialogConstraints constraints, Component label, String key) {
    return switch (constraints.kind()) {
      case TEXT -> DialogInputBuilder.buildText(constraints, label, key);
      case NUMBER -> DialogInputBuilder.buildNumber(constraints, label, key);
      case CHOICE -> DialogInputBuilder.buildChoice(constraints, label, key);
      case SERVER -> DialogInputBuilder.buildLabelledChoice(serverOptions(), label, key);
      case TAB, TITLE, BODY -> throw new IllegalArgumentException("Expected an input row");
    };
  }

  /** Marks the servers as the menu does, so that both read the same. */
  private Map<String, Component> serverOptions() {
    var options = new LinkedHashMap<String, Component>();
    for (var server : servers) {
      var mark = !server.up() ? serverUi.offlineLine() : server.here() ? serverUi.hereLine() : "";
      options.put(
          server.name(),
          mark.isBlank()
              ? server.title()
              : Component.textOfChildren(
                  server.title(),
                  Component.space(),
                  ComponentUtil.mini(presentation.expand(mark))));
    }
    return options;
  }

  private DialogConstraints constraintsForTextRow(DialogRow row) {
    var dText = dialogConfig.text();
    int maxLength = row.maxLength() != null ? row.maxLength() : dText.maxLength();
    int maxLines =
        row.maxLines() != null
            ? row.maxLines()
            : (dText.multiline() ? dText.multilineMaxLines() : 1);
    int width = row.width() != null ? row.width() : dText.width();

    // Clamp bounds to prevent client crash
    maxLength = Math.max(1, Math.min(8192, maxLength));
    maxLines = Math.max(1, Math.min(8192, maxLines));
    width = Math.max(1, Math.min(1024, width));

    return new DialogConstraints(
        DialogInputKind.TEXT,
        "",
        maxLength,
        maxLines > 1,
        maxLines,
        width,
        List.of(),
        0f,
        0f,
        0f,
        0f,
        null);
  }

  /**
   * Translates the {@link DialogRow#constraints()} array for a {@code number} row into a {@link
   * DialogConstraints} record. Missing bounds fall back to the configured defaults; the resulting
   * {@code initial} is re-clamped against the effective range so Paper's {@code
   * NumberRangeDialogInput} builder doesn't reject it.
   */
  private DialogConstraints constraintsForNumberRow(DialogRow row) {
    return DialogConstraints.number(row.constraintsAsStrings(), "", dialogConfig);
  }

  /**
   * Translates the {@link DialogRow#constraints()} array for a {@code choice} row into a {@link
   * DialogConstraints} record. The option ids are trimmed by the input builder.
   */
  private DialogConstraints constraintsForChoiceRow(DialogRow row) {
    return new DialogConstraints(
        DialogInputKind.CHOICE,
        "",
        0,
        false,
        0,
        200,
        row.constraintsAsStrings(),
        0f,
        0f,
        0f,
        0f,
        null);
  }

  /**
   * Dispatches on the dialog's type to build a Paper {@link
   * io.papermc.paper.registry.data.dialog.type.DialogType}.
   *
   * <p>For {@code confirmation}, the {@code confirm_action} and {@code cancel_action} buttons are
   * mapped to {@link ActionButton}s (falling back to the configured default labels when a button is
   * absent or label-only).
   *
   * <p>For {@code multi_action}:
   *
   * <ul>
   *   <li>If {@code actions_source} is {@code tab_completion}, completions are looked up and
   *       appended after any static {@code actions}. If completions are empty, a confirmation
   *       fallback layout is returned. Searchable pages are handled separately.
   *   <li>Otherwise, the static {@code actions} list is used as-is.
   * </ul>
   */
  private io.papermc.paper.registry.data.dialog.type.DialogType buildDialogTypeFromDialogPrompt() {
    var dt = dialogPrompt.dialogType();
    return switch (dt.type()) {
      case CONFIRMATION -> buildConfirmationType(dt);
      case MULTI_ACTION -> buildMultiActionType(dt);
    };
  }

  private io.papermc.paper.registry.data.dialog.type.DialogType buildConfirmationType(
      DialogTypeConfig dt) {
    return io.papermc.paper.registry.data.dialog.type.DialogType.confirmation(
        buildConfirmButton(dt), buildCancelButton(dt));
  }

  private ActionButton buildConfirmButton(DialogTypeConfig dt) {
    var text = presentation.confirm(dt.confirmAction());
    return buildViewConsumingButton(text.label(), text.tooltip(), this::onMultiActionConfirm);
  }

  private ActionButton buildCancelButton(DialogTypeConfig dt) {
    var text = presentation.cancel(dt.cancelAction());
    return buildViewConsumingButton(text.label(), text.tooltip(), view -> onCancel());
  }

  private ActionButton buildExitButton(DialogTypeConfig dt) {
    var text = presentation.exit(dt.exitAction());
    return buildViewConsumingButton(text.label(), text.tooltip(), view -> onCancel());
  }

  record Presentation(CommandPrompter plugin, Player player, DialogConfig config) {
    String title(String customTitle) {
      return customTitle != null ? customTitle : expand(config.title());
    }

    ButtonText confirm(ActionButtonConfig button) {
      return button(button, config.confirm().label(), config.confirm().tooltip());
    }

    ButtonText cancel(ActionButtonConfig button) {
      return button(button, config.cancel().label(), config.cancel().tooltip());
    }

    ButtonText exit(ActionButtonConfig button) {
      return button != null ? new ButtonText(button.label(), button.tooltip()) : cancel(null);
    }

    private ButtonText button(
        ActionButtonConfig preset, String defaultLabel, String defaultTooltip) {
      var label = preset != null ? preset.label() : null;
      var tooltip = preset != null ? preset.tooltip() : null;
      return new ButtonText(
          label != null && !label.isEmpty() ? label : expand(defaultLabel),
          tooltip != null && !tooltip.isEmpty() ? tooltip : expand(defaultTooltip));
    }

    private String expand(String text) {
      return PapiTextUtil.expandForPlayer(plugin, player, text);
    }
  }

  record ButtonText(String label, String tooltip) {}

  /**
   * Multi-action dialog assembly. Static actions come first, then (when the {@code actions_source}
   * is {@code tab_completion}) the completion buttons are appended. The exit button is the third
   * argument to Paper's {@code DialogType.multiAction}.
   */
  private io.papermc.paper.registry.data.dialog.type.DialogType buildMultiActionType(
      DialogTypeConfig dt) {
    int columns = dt.columns() != null && dt.columns() > 0 ? dt.columns() : 1;
    var exitButton = buildExitButton(dt);

    if (dt.actionsSource() == ActionsSource.TAB_COMPLETION) {
      var completions = tabFlowState.completions();
      if (tabFlowState.fallback()) {
        return buildTabFallbackConfirmation(dt);
      }
      var buttons = new ArrayList<ActionButton>(staticActions.size() + completions.size());
      for (var staticAction : staticActions) {
        buttons.add(buildStaticActionAnswerButton(staticAction));
      }
      for (var completion : completions) {
        buttons.add(buildCompletionActionButton(completion));
      }
      return io.papermc.paper.registry.data.dialog.type.DialogType.multiAction(
          List.copyOf(buttons), exitButton, columns);
    }

    var buttons = new ArrayList<ActionButton>(staticActions.size());
    for (var staticAction : staticActions) {
      buttons.add(buildStaticActionAnswerButton(staticAction));
    }
    return io.papermc.paper.registry.data.dialog.type.DialogType.multiAction(
        List.copyOf(buttons), exitButton, columns);
  }

  /**
   * Tab-completion fallback. Renders the dialog as a confirmation layout with a single injected
   * text input (under the reserved key {@code answer}) and an explanatory body notice. The injected
   * input is added in {@link #buildInputsFromDialogPrompt()} via {@link #needsTabFallbackNotice()}.
   */
  private io.papermc.paper.registry.data.dialog.type.DialogType buildTabFallbackConfirmation(
      DialogTypeConfig dt) {
    return buildConfirmationType(dt);
  }

  /**
   * Builds a static action button for the multi-action layout. The button's {@code return} value is
   * the answer the dialog submits when the button is clicked (falling back to the label when no
   * return value is configured, as the label's plain text).
   */
  private ActionButton buildStaticActionAnswerButton(ActionButtonConfig config) {
    return buildAnswerButton(config, ActionButtonAnswers.answerFor(config));
  }

  /**
   * Generic action-button builder for buttons whose answer is a pre-resolved string. The click
   * handler dispatches {@link ScreenResult#answer(String)} on the player scheduler so it fires on
   * the main thread.
   */
  private ActionButton buildAnswerButton(ActionButtonConfig config, String answerValue) {
    return buildViewConsumingButton(
        config.label(), config.tooltip(), view -> finish(ScreenResult.answer(answerValue)));
  }

  /**
   * Generic action-button builder for buttons that need to read the response view. Used by the
   * confirm and cancel buttons of the confirmation layout. The {@code onClick} callback is
   * dispatched on the player scheduler.
   */
  private ActionButton buildViewConsumingButton(
      String label, String tooltip, Consumer<DialogResponseView> onClick) {
    var builder = ActionButton.builder(ComponentUtil.mini(label));
    if (tooltip != null) {
      builder = builder.tooltip(ComponentUtil.mini(tooltip));
    }
    return builder.width(DEFAULT_BUTTON_WIDTH).action(playerAction(onClick)).build();
  }

  /**
   * Builds an {@link ActionButton} for a tab-completion entry. The label and tooltip are both the
   * completion string, and the answer on click is the completion verbatim.
   */
  private ActionButton buildCompletionActionButton(String completion) {
    var label = Component.text(completion);
    return ActionButton.builder(label)
        .tooltip(label)
        .width(DEFAULT_BUTTON_WIDTH)
        .action(playerAction(view -> onTabClick(completion)))
        .build();
  }

  /**
   * Looks up tab completions for the {@code actions_source} source. Returns an empty list when the
   * dialog has no completion context, when the partial command is empty, or when the {@link
   * TabCompletionService} itself reports zero matches.
   *
   * <p>Invoked exactly once per open: the result is frozen into {@link #tabFlowState} at {@link
   * #open()} time and every downstream preset method reads that snapshot instead of calling back
   * here.
   */
  private CompletableFuture<List<String>> tabCompletions() {
    if (context == null
        || !context.hasCompletions()
        || !DialogLifecycle.isOwner(player, context.player())) {
      return CompletableFuture.completedFuture(List.of());
    }
    return tabCompletionService.complete(plugin.network(), context);
  }

  /**
   * True when the new path is in a tab-completion fallback state — i.e. the completion count at
   * open time was zero. The fallback injects a text input and a body notice; the dialog type is
   * built as confirmation. Reads the open-time snapshot; never consults the completion service.
   */
  private boolean needsTabFallbackNotice() {
    return tabFlowState != null && tabFlowState.fallback();
  }

  private Component tabFallbackNotice() {
    return plugin.getConfigLoader().getI18n().get("dialog.no_options", player);
  }

  /**
   * Reads the rendered preset rows of a confirmation layout, or the injected fallback input of a
   * multi-action tab-completion fallback, which renders no rows and so submits exactly one answer.
   */
  private void onMultiActionConfirm(DialogResponseView view) {
    var answers = new ArrayList<String>(inputRows.size() + 1);
    for (int i = 0; i < inputRows.size(); i++) {
      var answer = readOneAnswer(view, constraintsForPresetRow(inputRows.get(i)), keyFor(i));
      if (answer == null) {
        rejectResponse();
        return;
      }
      answers.add(answer);
    }
    if (needsTabFallbackNotice()) {
      var answer =
          readOneAnswer(
              view,
              DialogConstraints.from(null, dialogConfig),
              DialogInputBuilder.FALLBACK_INPUT_KEY);
      if (answer == null) {
        rejectResponse();
        return;
      }
      answers.add(answer);
    }
    finish(ScreenResult.answer(encodeAnswers(answers)));
  }

  /**
   * Encodes N answer strings into a single {@link ScreenResult} payload. Delegates to {@link
   * AnswerEncoding#encode} for unit-testability.
   */
  static String encodeAnswers(List<String> answers) {
    return dev.cyr1en.promptpaper.screen.dialog.AnswerEncoding.encode(answers);
  }

  /**
   * Configures prompt dialogs so client-side component actions, such as {@code open_url}, do not
   * dismiss the screen. CommandPrompter's own terminal actions close the dialog explicitly in
   * {@link #finish(ScreenResult)}.
   *
   * <p>{@link DialogAfterAction#NONE} requires a non-pausing dialog.
   */
  private static DialogBase.Builder promptBase(Component title) {
    return DialogBase.builder(title)
        .canCloseWithEscape(false)
        .pause(false)
        .afterAction(DialogAfterAction.NONE);
  }

  /**
   * Presents a dialog immediately when no container inventory needs closing, or defers one tick on
   * the player's entity scheduler to close an open menu first so closing the dialog does not return
   * to the previous menu and calling {@link Player#closeInventory()} stays outside any active
   * {@code InventoryClickEvent}.
   */
  private void present(Runnable showNative, boolean allowDefer) {
    if (allowDefer
        && dialogConfig.closeInventoryOnOpen()
        && DialogLifecycle.hasOpenContainerInventory(player)) {
      schedulePresentAfterInventoryClose(lifecycle.render(), showNative);
      return;
    }
    display.show(player, showNative);
    lifecycle.opened();
  }

  private void schedulePresentAfterInventoryClose(long expectedRender, Runnable showNative) {
    lifecycle.beginPendingOpen();
    ScheduledTask task;
    try {
      task =
          player
              .getScheduler()
              .runDelayed(
                  plugin,
                  scheduled -> {
                    pendingOpenTask = null;
                    if (!lifecycle.isCurrent(expectedRender)) return;
                    if (DialogLifecycle.hasOpenContainerInventory(player)) {
                      try {
                        player.closeInventory();
                      } catch (RuntimeException e) {
                        plugin
                            .getPluginLogger()
                            .debug(
                                "Unable to close inventory before dialog for "
                                    + player.getUniqueId()
                                    + ": "
                                    + e.getMessage());
                      }
                    }
                    if (!lifecycle.isCurrent(expectedRender)) return;
                    try {
                      display.show(player, showNative);
                      lifecycle.markShown();
                    } catch (Throwable t) {
                      failPendingOpen(expectedRender, t);
                    }
                  },
                  () ->
                      failPendingOpen(
                          expectedRender,
                          new IllegalStateException(
                              "Entity scheduler retired before dialog could be opened")),
                  1L);
    } catch (Throwable t) {
      failPendingOpen(expectedRender, t);
      return;
    }
    if (task == null) {
      failPendingOpen(
          expectedRender,
          new IllegalStateException("Failed to schedule dialog open on player scheduler"));
    } else if (lifecycle.isOpen() && !lifecycle.isShown() && lifecycle.isCurrent(expectedRender)) {
      pendingOpenTask = task;
    }
  }

  private void failPendingOpen(long expectedRender, Throwable error) {
    cancelPendingOpen();
    clearTabActions();
    if (!lifecycle.failPendingOpen(expectedRender)) return;
    var cb = openFailureCallback;
    openFailureCallback = null;
    if (cb != null) {
      cb.accept(error);
    } else if (error instanceof RuntimeException re) {
      throw re;
    } else if (error instanceof Error err) {
      throw err;
    } else {
      throw new RuntimeException(error);
    }
  }

  private void cancelPendingOpen() {
    var task = pendingOpenTask;
    pendingOpenTask = null;
    if (task != null) {
      try {
        task.cancel();
      } catch (Throwable ignored) {
      }
    }
  }

  /**
   * Cancels any deferred open and drops pending callbacks without closing an already-shown client
   * dialog, so teardown can still close it on the client when appropriate.
   */
  void invalidateCallbacks() {
    serverList.cancel();
    cancelPendingOpen();
    openFailureCallback = null;
    clearTabActions();
    lifecycle.invalidate();
  }

  @Override
  public void onDialogDismissed(CancelReason reason, boolean cancelPending) {
    if (!lifecycle.isOpen() || (!cancelPending && !lifecycle.isShown())) return;
    plugin
        .getPluginLogger()
        .debug(
            "Dialog prompt dismissed externally for "
                + player.getName()
                + " (reason="
                + reason
                + ", cancelPending="
                + cancelPending
                + ")");
    cancelPendingOpen();
    openFailureCallback = null;
    if (lifecycle.dismiss(
        ScreenResult.cancel(reason != null ? reason : CancelReason.GUI_EXIT),
        this::closeClientDialog,
        cancelPending)) {
      clearTabActions();
    }
  }

  /**
   * Completes this screen exactly once. With {@link DialogAfterAction#NONE}, the client no longer
   * closes the dialog automatically after a submit action, so terminal actions must send an
   * explicit close before handing the result back to the session manager.
   */
  private void finish(ScreenResult result) {
    cancelPendingOpen();
    openFailureCallback = null;
    lifecycle.finish(result, this::closeClientDialog);
  }

  private void clearTabActions() {
    if (tabActions != null) tabActions.clear();
    tabActions = null;
  }

  private void closeClientDialog() {
    clearTabActions();
    try {
      display.close(player);
    } catch (RuntimeException e) {
      plugin
          .getPluginLogger()
          .debug("Unable to close dialog for " + player.getUniqueId() + ": " + e.getMessage());
    }
  }

  @Override
  public void stopWaiting() {
    serverList.cancel();
    cancelPendingOpen();
    lifecycle.beginRender();
  }

  @Override
  public void close() {
    stopWaiting();
    openFailureCallback = null;
    boolean closed = lifecycle.close(this::closeClientDialog);
    clearTabActions();
    if (!closed) return;
    plugin.getPluginLogger().debug("Dialog prompt closed for " + player.getName());
  }

  @Override
  public boolean isOpen() {
    return lifecycle.isOpen();
  }

  @Override
  public void onResult(Consumer<ScreenResult> callback) {
    lifecycle.onResult(callback);
  }

  @Override
  public void onOpenFailure(Consumer<Throwable> callback) {
    this.openFailureCallback = callback;
  }
}

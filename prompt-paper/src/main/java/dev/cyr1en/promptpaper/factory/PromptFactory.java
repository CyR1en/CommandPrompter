package dev.cyr1en.promptpaper.factory;

import dev.cyr1en.promptcore.ItemSource;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.TitleConfig;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.item.catalog.CatalogSnapshot;
import dev.cyr1en.promptpaper.preset.AnvilPrompt;
import dev.cyr1en.promptpaper.preset.ChatPrompt;
import dev.cyr1en.promptpaper.preset.ConfirmationPrompt;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.ItemPrompt;
import dev.cyr1en.promptpaper.preset.PlayerUiPrompt;
import dev.cyr1en.promptpaper.preset.PromptDefinition;
import dev.cyr1en.promptpaper.preset.ServerUiPrompt;
import dev.cyr1en.promptpaper.preset.SignPrompt;
import dev.cyr1en.promptpaper.preset.UIButton;
import dev.cyr1en.promptpaper.screen.AnvilPromptScreen;
import dev.cyr1en.promptpaper.screen.ChatPromptScreen;
import dev.cyr1en.promptpaper.screen.DialogPromptScreen;
import dev.cyr1en.promptpaper.screen.SignPromptScreen;
import dev.cyr1en.promptpaper.screen.TitleWrapperScreen;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationPromptScreen;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationScreenFactory;
import dev.cyr1en.promptpaper.screen.dialog.DialogCompletionContext;
import dev.cyr1en.promptpaper.screen.dialog.DialogInputKind;
import dev.cyr1en.promptpaper.screen.item.ItemPromptScreen;
import dev.cyr1en.promptpaper.screen.playerui.PlayerUIScreen;
import dev.cyr1en.promptpaper.screen.playerui.PromptPlayerSource;
import dev.cyr1en.promptpaper.screen.server.ServerPickerScreen;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ItemModelUtil;
import dev.cyr1en.promptui.ScreenProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Builds runtime screens from preset definitions and inline tags. Presentation placeholders are
 * expanded once before construction. Inline dialogs retain their tag structure so the screen can
 * interpret compound rows and filter syntax.
 *
 * <p>GUI providers are discovered with {@link ServiceLoader} and selected for the current server
 * version. The material mapper validates configured button icons.
 */
public class PromptFactory {

  /** Lets a tag that a player typed list more than the server they are on. */
  static final String INLINE_NETWORK_PERMISSION = "promptpaper.inline.network";

  private final CommandPrompter plugin;
  private final List<ScreenProvider> providers;
  private String selectedTarget;
  private final MaterialMapper materialMapper;
  private final PromptPresentationExpander presentationExpander;

  /** Loads the GUI providers available to this plugin. */
  public PromptFactory(CommandPrompter plugin) {
    this(plugin, null);
  }

  /**
   * Package-private constructor that also accepts a {@link PromptPresentationExpander} so tests can
   * inject a deterministic (non-idempotent) expansion function. {@code null} wires the production
   * PlaceholderAPI-backed expander.
   */
  PromptFactory(CommandPrompter plugin, PromptPresentationExpander presentationExpander) {
    this.plugin = plugin;
    this.providers = new ArrayList<>();
    this.presentationExpander =
        presentationExpander != null
            ? presentationExpander
            : PromptPresentationExpander.forPlugin(plugin);

    List<ScreenProvider> loaded = new ArrayList<>();
    try {
      var loader = ServiceLoader.load(ScreenProvider.class, plugin.getClass().getClassLoader());
      for (var provider : loader) {
        loaded.add(provider);
      }
    } catch (ServiceConfigurationError | LinkageError | RuntimeException e) {
      plugin.getPluginLogger().warn("Failed to load screen providers: " + e.getMessage());
    }

    String serverVersion = Bukkit.getMinecraftVersion();
    // ServiceLoader keeps the order of the service file, so the same provider wins on every start.
    for (var provider : loaded) {
      var target = supportedTarget(provider, serverVersion);
      if (target.isPresent()) {
        providers.add(provider);
        selectedTarget = target.get();
        break;
      }
    }

    if (!providers.isEmpty()) {
      plugin
          .getPluginLogger()
          .info(
              "Loaded screen provider for Minecraft "
                  + serverVersion
                  + ": "
                  + providers.getFirst().getClass().getName());
    } else if (loaded.isEmpty()) {
      plugin
          .getPluginLogger()
          .warn("No GUI screen providers found — anvil prompts will fall back to chat.");
    } else {
      plugin.getPluginLogger().warn("No screen provider matches Minecraft " + serverVersion + ".");
      plugin
          .getPluginLogger()
          .warn(
              "Supported screen targets: "
                  + loaded.stream().flatMap(p -> p.getSupportedVersions().stream()).toList()
                  + "; current server version: "
                  + serverVersion
                  + ". Anvil prompts will fall back to chat.");
    }

    this.materialMapper = new MaterialMapper(plugin.getPluginLogger());
  }

  /**
   * The provider's version that covers the server's, empty when the provider does not support it.
   */
  static Optional<String> supportedTarget(ScreenProvider provider, String serverVersion) {
    return provider.getSupportedVersions().stream()
        .filter(target -> serverVersion.equals(target) || serverVersion.startsWith(target + "."))
        .findFirst();
  }

  /** The material mapper owned by this factory. Exposed for screens and tests. */
  public MaterialMapper getMaterialMapper() {
    return materialMapper;
  }

  /** Number of loaded providers (exposed for tests and diagnostics). */
  public int providerCount() {
    return providers.size();
  }

  /** Version the provider selected at startup covers this server with, empty without a provider. */
  public Optional<String> selectedProviderTarget() {
    return Optional.ofNullable(selectedTarget);
  }

  /** Convenience overload that defaults the completion context to {@code null}. */
  public InputScreen create(Player player, PromptDefinition def) {
    return create(player, def, null);
  }

  /**
   * Instantiates the appropriate {@link InputScreen} for the given {@link PromptDefinition}.
   *
   * <p>This is the single presentation-materialization boundary: the raw definition is expanded
   * exactly once via {@link PromptPresentationExpander} and the expanded copy is handed to the
   * private {@link #createExpanded} builder. Registry/session models stay raw; every render gets a
   * fresh expanded immutable copy.
   *
   * @param player the player who will see the prompt
   * @param def the JSON-backed prompt definition (preset or transient inline)
   * @param context the dialog completion context for {@code d:tab} dialogs; {@code null} for
   *     non-dialog prompts
   * @return a non-null, unopened screen — call {@code .open()} on the result
   */
  public InputScreen create(Player player, PromptDefinition def, DialogCompletionContext context) {
    if (def == null) throw new IllegalArgumentException("PromptDefinition must not be null");
    plugin
        .getPluginLogger()
        .debug(
            "PromptFactory.create: player="
                + player.getName()
                + " type="
                + def.type()
                + " id="
                + def.id());
    return createExpanded(player, presentationExpander.expand(player, def), context, false);
  }

  /**
   * Builds the screen for a definition mapped from an inline tag. Inline text is player-authored,
   * so it goes through {@link PromptPresentationExpander#expandInline} instead of the preset path.
   */
  private InputScreen createInline(
      Player player, PromptDefinition def, DialogCompletionContext context, boolean trustedOrigin) {
    plugin
        .getPluginLogger()
        .debug("PromptFactory.createInline: player=" + player.getName() + " type=" + def.type());
    return createExpanded(
        player,
        presentationExpander.expandInline(player, def, trustedOrigin),
        context,
        !trustedOrigin);
  }

  /** Whether a prompt may list more than the server the player is on. */
  private static boolean listsNetwork(Player player, boolean typed) {
    return !typed || player.hasPermission(INLINE_NETWORK_PERMISSION);
  }

  /**
   * Builds the screen from an already-expanded definition. Never expands again — the public {@link
   * #create(Player, PromptDefinition, DialogCompletionContext)} is the only entry point allowed to
   * materialize placeholders.
   *
   * @param typed whether a player typed the tag that the definition comes from
   */
  private InputScreen createExpanded(
      Player player, PromptDefinition def, DialogCompletionContext context, boolean typed) {
    var screen =
        switch (def) {
          case ChatPrompt chat -> createChat(player, chat);
          case AnvilPrompt anvil -> createAnvil(player, anvil);
          case SignPrompt sign -> createSign(player, sign);
          case PlayerUiPrompt pui -> createPlayerUi(player, pui, typed);
          case DialogPrompt dialog -> createDialog(player, dialog, context);
          case ConfirmationPrompt confirmation -> createConfirmation(player, confirmation);
          case ItemPrompt item -> createItem(player, item);
          case ServerUiPrompt server -> createServerUi(player, server, listsNetwork(player, typed));
        };
    return wrapWithTitle(player, def, screen);
  }

  /** Convenience overload that defaults the completion context to {@code null}. */
  public InputScreen createFromTag(Player player, PromptTag tag) {
    return createFromTag(player, tag, null);
  }

  /**
   * Convenience entry point for legacy callers that still hold a {@link PromptTag}. Maps the tag to
   * a transient {@link PromptDefinition} and delegates to {@link #create(Player, PromptDefinition,
   * DialogCompletionContext)}.
   *
   * <p>Dialogs (key {@code "d"} or compound tags) bypass the JSON mapping: the original {@link
   * PromptTag} is passed straight to the dialog screen so its filter syntax and sub-tag structure
   * are preserved.
   *
   * <p>Expansion is applied exactly once, here:
   *
   * <ul>
   *   <li><b>Presets</b> look up the registry with the <b>raw</b> {@code displayText} (the id is a
   *       semantic key, never expanded) and delegate to {@link #create}, which expands the resolved
   *       definition once.
   *   <li><b>Inline dialogs / compound tags</b> materialize a presentation-only copy of the tag via
   *       {@link PromptPresentationExpander#expandInlineDialog} and build the dialog screen
   *       directly from that copy.
   *   <li><b>Other inline tags</b> map the raw tag and materialize it once via {@link
   *       PromptPresentationExpander#expandInline}.
   * </ul>
   *
   * <p>Inline text is typed by the player, so placeholders in it are only resolved for players
   * holding {@code promptpaper.inline.placeholders} or for a trusted origin (see the four-argument
   * overload); preset text is always resolved.
   */
  public InputScreen createFromTag(Player player, PromptTag tag, DialogCompletionContext context) {
    return createFromTag(player, tag, context, false);
  }

  /**
   * As {@link #createFromTag(Player, PromptTag, DialogCompletionContext)}.
   *
   * @param trustedOrigin {@code true} when the command line holding the tag was written by the
   *     console ({@code /consoledelegate}, {@code /playerdelegate}) rather than typed by a player;
   *     placeholders in its inline text are then resolved.
   */
  public InputScreen createFromTag(
      Player player, PromptTag tag, DialogCompletionContext context, boolean trustedOrigin) {
    if (tag == null) throw new IllegalArgumentException("PromptTag must not be null");
    if (tag.isPreset()) {
      // Lookup uses the raw displayText — a PAPI-looking preset id must never be expanded.
      var captured =
          plugin.getEngine() != null
              ? plugin.getEngine().getInceptionArtifacts(player.getUniqueId())
              : null;
      var definition =
          captured != null && captured.isPresent()
              ? captured.get().presetSnapshot().getPrompt(tag.displayText())
              : plugin.getPresetRegistry().getPrompt(tag.displayText());
      var def =
          definition.orElseThrow(
              () -> new IllegalStateException("Preset prompt not found: " + tag.displayText()));
      return create(player, def, context);
    }
    var promptConfig = plugin.getConfigLoader().getPromptConfig();
    var mappings =
        promptConfig != null && promptConfig.getScreenMappings() != null
            ? promptConfig.getScreenMappings()
            : Map.<String, ScreenType>of();
    var rawKey = tag.key();
    var normalizedKey = rawKey == null ? "" : rawKey.trim().toLowerCase(Locale.ROOT);
    var screenType = mappings.get(normalizedKey);
    boolean isDialog =
        screenType == ScreenType.DIALOG
            || (screenType == null
                && (ScreenType.fromBuiltInKey(normalizedKey) == ScreenType.DIALOG
                    || tag.isCompound()));
    if (isDialog) {
      // Expand the presentation-only copy of the tag, then build the dialog screen directly so
      // the expanded fields are materialized exactly once.
      var expandedTag = presentationExpander.expandInlineDialog(player, tag, trustedOrigin);
      var dialogScreen =
          new DialogPromptScreen(
              plugin,
              player,
              expandedTag,
              promptConfig,
              context,
              listsNetwork(player, !trustedOrigin));
      return wrapWithTagTitle(player, expandedTag, dialogScreen, promptConfig);
    }
    var def = InlineTagMapper.toPromptDefinition(tag, mappings);
    return createInline(player, def, context, trustedOrigin);
  }

  private ChatPromptScreen createChat(Player player, ChatPrompt chat) {
    return new ChatPromptScreen(plugin, player, chat);
  }

  /** Materializes the display text and title of an inline custom-screen tag. */
  public static PromptTag expandInlineTag(
      CommandPrompter plugin, Player player, PromptTag tag, boolean trustedOrigin) {
    return PromptPresentationExpander.forPlugin(plugin).expandInlineTag(player, tag, trustedOrigin);
  }

  private AnvilPromptScreen createAnvil(Player player, AnvilPrompt anvil) {
    // Resolve icons through material mapper to warn about invalid names.
    var leftCtx = "anvil prompt '" + anvil.id() + "' left_button";
    var rightCtx = "anvil prompt '" + anvil.id() + "' right_button";
    materialMapper.resolveOrDefault(anvil.leftButton().buttonIcon(), leftCtx);
    materialMapper.resolveOrDefault(anvil.rightButton().buttonIcon(), rightCtx);
    ItemModelUtil.resolve(anvil.leftButton().itemModel(), leftCtx, this::warn);
    ItemModelUtil.resolve(anvil.rightButton().itemModel(), rightCtx, this::warn);
    return new AnvilPromptScreen(plugin, player, anvil, providers);
  }

  private SignPromptScreen createSign(Player player, SignPrompt sign) {
    return new SignPromptScreen(plugin, player, sign);
  }

  private PlayerUIScreen createPlayerUi(Player player, PlayerUiPrompt pui, boolean typed) {
    var tag =
        new PromptTag(
            "<p:" + pui.promptText() + ">",
            "p",
            pui.filter(),
            pui.promptText(),
            pui.sanitize(),
            null);
    // Resolve navigation button icons to warn about invalid names.
    resolveUiButton(pui.cancelButton(), pui, "cancel_button");
    resolveUiButton(pui.previousButton(), pui, "previous_button");
    resolveUiButton(pui.nextButton(), pui, "next_button");
    var engine = plugin.getEngine();
    var origin = engine == null ? CommandOrigin.SERVER : engine.originOf(player);
    return new PlayerUIScreen(
        plugin,
        player,
        tag,
        pui,
        providers,
        new PromptPlayerSource(plugin, player, pui, origin, typed, listsNetwork(player, typed)));
  }

  private ServerPickerScreen createServerUi(
      Player player, ServerUiPrompt server, boolean wholeNetwork) {
    resolveUiButton(server.cancelButton(), server, "cancel_button");
    resolveUiButton(server.previousButton(), server, "previous_button");
    resolveUiButton(server.nextButton(), server, "next_button");
    return new ServerPickerScreen(plugin, player, server, wholeNetwork);
  }

  /**
   * Builds a {@link DialogPromptScreen} for a JSON-sourced {@code DialogPrompt}. The screen reads
   * the {@code base} and {@code dialog_type} blocks directly from the JSON model — no {@link
   * PromptTag} is involved. The {@link DialogCompletionContext} is forwarded so tab-completion
   * dialogs can look up completions at build time.
   */
  private DialogPromptScreen createDialog(
      Player player, DialogPrompt dialog, DialogCompletionContext context) {
    var promptConfig = plugin.getConfigLoader().getPromptConfig();
    return new DialogPromptScreen(plugin, player, dialog, promptConfig, context);
  }

  private void resolveUiButton(UIButton button, PromptDefinition prompt, String which) {
    if (button == null) return;
    var ctx = prompt.type() + " prompt '" + prompt.id() + "' " + which;
    materialMapper.resolveOrDefault(button.buttonIcon(), ctx);
    ItemModelUtil.resolve(button.itemModel(), ctx, this::warn);
  }

  private void warn(String message) {
    if (plugin != null && plugin.getPluginLogger() != null) {
      plugin.getPluginLogger().warn(message);
    }
  }

  /**
   * Wraps the given screen in a {@link TitleWrapperScreen} if the {@link PromptDefinition} carries
   * a non-null {@code titleDisplay} config. If the config's {@code main} is empty, the definition's
   * prompt/display text is injected as the main title.
   *
   * @param player the target player
   * @param def the prompt definition that produced the screen
   * @param screen the freshly built screen (not yet opened)
   * @return the original screen, or a {@link TitleWrapperScreen} wrapping it
   */
  private InputScreen wrapWithTitle(Player player, PromptDefinition def, InputScreen screen) {
    var raw = def.titleDisplay();
    if (raw == null) return screen;
    var resolved = resolveTitleMain(raw, displayTextFor(def));
    return new TitleWrapperScreen(screen, resolved, player, plugin.getScheduler(), plugin);
  }

  /**
   * Wraps the given screen in a {@link TitleWrapperScreen} if the inline {@link PromptTag} carries
   * a non-null {@code title} config. Used for the dialog path in {@link #createFromTag} which
   * bypasses {@link #create}.
   */
  private InputScreen wrapWithTagTitle(
      Player player, PromptTag tag, InputScreen screen, PromptConfig promptConfig) {
    var raw = tag.title();
    if (raw == null) return screen;
    var resolved = resolveTitleMain(raw, dialogTitleFor(tag, promptConfig));
    return new TitleWrapperScreen(screen, resolved, player, plugin.getScheduler(), plugin);
  }

  /**
   * The title-wrapper fallback for an inline dialog. A compound tag has no display text of its own,
   * so it falls back to the title the dialog shows: its {@code d:title} row, or the configured
   * default title.
   */
  static String dialogTitleFor(PromptTag tag, PromptConfig promptConfig) {
    if (!tag.isCompound()) return tag.displayText();
    for (var row : tag.subTags()) {
      if (DialogInputKind.parse(row.filter()) == DialogInputKind.TITLE) return row.displayText();
    }
    return promptConfig != null ? promptConfig.dialogConfig().title() : "";
  }

  /**
   * If {@code raw.main()} is empty, returns a new {@link TitleConfig} with {@code main} set to
   * {@code fallbackText}; otherwise returns {@code raw} unchanged.
   */
  private static TitleConfig resolveTitleMain(TitleConfig raw, String fallbackText) {
    if (raw.main() == null || raw.main().isEmpty()) {
      var text = fallbackText == null ? "" : fallbackText;
      return new TitleConfig(text, raw.sub(), raw.ticks());
    }
    return raw;
  }

  private ConfirmationPromptScreen createConfirmation(
      Player player, ConfirmationPrompt confirmation) {
    return ConfirmationScreenFactory.create(plugin, materialMapper, player, confirmation);
  }

  private ItemPromptScreen createItem(Player player, ItemPrompt item) {
    if (item.source() == ItemSource.CATALOG) {
      var registry = plugin.getItemCatalogRegistry();
      var snapshot = registry != null ? registry.snapshot() : CatalogSnapshot.empty();
      var category =
          item.category() != null && !item.category().isBlank() ? item.category() : "all";
      if (!snapshot.hasCategory(category)) {
        throw new IllegalStateException(
            "Unknown catalog category: '" + category + "' for prompt '" + item.id() + "'");
      }
      return new ItemPromptScreen(plugin, player, item, snapshot);
    }
    return new ItemPromptScreen(plugin, player, item);
  }

  /**
   * Extracts the display/prompt text from a {@link PromptDefinition} for use as the title main
   * fallback when the title config's main is empty.
   */
  private static String displayTextFor(PromptDefinition def) {
    return switch (def) {
      case ChatPrompt chat -> chat.promptText();
      case AnvilPrompt anvil -> anvil.promptText();
      case SignPrompt sign -> sign.promptText();
      case PlayerUiPrompt pui -> pui.promptText();
      case DialogPrompt dialog -> dialog.title();
      case ConfirmationPrompt confirmation -> confirmation.promptText();
      case ItemPrompt item -> item.promptText();
      case ServerUiPrompt server -> server.promptText();
    };
  }
}

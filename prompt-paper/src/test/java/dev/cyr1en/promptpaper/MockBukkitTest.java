package dev.cyr1en.promptpaper;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.config.CommandPrompterConfig;
import dev.cyr1en.promptpaper.config.ConfigSnapshot;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import dev.cyr1en.promptpaper.hook.HookManager;
import dev.cyr1en.promptpaper.hook.capability.PlaceholderProvider;
import dev.cyr1en.promptpaper.hook.hooks.BuiltInHooks;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import dev.cyr1en.promptpaper.listener.PromptInputListener;
import dev.cyr1en.promptpaper.network.FakeNetwork;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.testutil.MockScheduler;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptpaper.testutil.TestServerMock;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptpaper.validation.ValidatorSet;
import java.util.function.BiConsumer;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

public abstract class MockBukkitTest {

  protected ServerMock server;
  protected CommandPrompter plugin;
  protected MockScheduler scheduler;
  protected PluginLogger pluginLogger;
  protected PaperConfigLoader configLoader;
  protected CommandPrompterConfig config;
  protected PromptConfig promptConfig;
  protected ValidatorSet validators;
  protected PaperI18n i18n;
  protected HookManager.TestHookManager hooks;

  /** A server on its own, until a test links a player. */
  protected FakeNetwork network;

  private PromptInputListener promptInputListener;

  protected PlaceholderProvider mockPlaceholders() {
    var provider = mock(PlaceholderProvider.class);
    hooks.replace(PlaceholderProvider.class, provider);
    return provider;
  }

  /** The server of the next test. */
  protected TestServerMock newServer() {
    return new TestServerMock();
  }

  @BeforeEach
  void setUp() {
    server = MockBukkit.mock(newServer());

    plugin = mock(CommandPrompter.class);
    when(plugin.getServer()).thenReturn(server);
    when(plugin.getName()).thenReturn("CommandPrompterPaper");
    when(plugin.namespace()).thenReturn("commandprompterpaper");
    when(plugin.getLogger()).thenReturn(Logger.getLogger("CommandPrompterPaper"));
    when(plugin.getComponentLogger()).thenReturn(ComponentLogger.logger("CommandPrompterPaper"));
    when(plugin.isEnabled()).thenReturn(true);
    when(plugin.isPluginActive()).thenReturn(true);
    when(plugin.getPluginLoader())
        .thenReturn(new org.mockbukkit.mockbukkit.plugin.MockBukkitPluginLoader());

    config = mock(CommandPrompterConfig.class);
    when(config.fancyLogger()).thenReturn(false);
    when(config.debugMode()).thenReturn(false);
    when(config.promptPrefix()).thenReturn("[Prompter] ");
    when(config.promptTimeout()).thenReturn(300);
    when(config.cancelKeyword()).thenReturn("cancel");
    when(config.maxAnswerLength()).thenReturn(256);
    when(config.ignoredCommands()).thenReturn(java.util.List.of());
    when(config.locale()).thenReturn("en_US");
    when(config.argumentRegex()).thenReturn("<.*?>");
    when(config.syntaxPromptOpen()).thenReturn("<");
    when(config.syntaxPromptClose()).thenReturn(">");
    when(config.syntaxTemplateOpen()).thenReturn("{");
    when(config.syntaxTemplateClose()).thenReturn("}");
    when(config.syntaxTransformSeparator()).thenReturn(":");
    when(config.syntaxTemplateEscape()).thenReturn("\\");
    when(config.parserConfig()).thenReturn(dev.cyr1en.promptcore.ParserConfig.ANGLE_BRACKETS);
    when(config.templateSyntax())
        .thenReturn(dev.cyr1en.promptcore.logic.transform.TemplateSyntax.DEFAULT);
    when(config.ignoreMiniMessage()).thenReturn(false);
    when(config.geyserAnvilForms()).thenReturn(false);
    when(config.networkEnabled()).thenReturn(true);
    when(config.networkFollowDelay()).thenReturn(10);

    configLoader = mock(PaperConfigLoader.class);
    when(configLoader.getConfig()).thenReturn(config);

    promptConfig = mock(PromptConfig.class);
    when(promptConfig.dialogConfig())
        .thenReturn(
            DialogConfig.legacy(
                "Prompt",
                "<green>Confirm</green>",
                "Confirm this action",
                "<red>Cancel</red>",
                "Cancel this action"));

    when(promptConfig.searchClearItem()).thenReturn("Barrier");
    when(promptConfig.searchClearColumn()).thenReturn(8);
    when(promptConfig.searchClearText()).thenReturn("&7Clear search");

    when(configLoader.getPromptConfig()).thenReturn(promptConfig);
    validators = mock(ValidatorSet.class);
    // Follows whatever a test makes the single getters return.
    when(configLoader.snapshot())
        .thenAnswer(
            call ->
                new ConfigSnapshot(
                    configLoader.getConfig(),
                    configLoader.getPromptConfig(),
                    configLoader.getI18n(),
                    validators));
    when(plugin.getConfigLoader()).thenReturn(configLoader);

    i18n = mock(PaperI18n.class);

    // Default: any key without context returns empty component
    when(i18n.get(anyString())).thenReturn(Component.empty());
    when(i18n.get(anyString(), any(Placeholder[].class))).thenReturn(Component.empty());

    for (var command : java.util.List.of("migrate", "preset")) {
      when(i18n.get(eq("command." + command + ".help"), nullable(Player.class)))
          .thenReturn(Component.empty());
    }

    // Key-specific stubs (no-context overload)
    when(i18n.get("prompt.cancelled")).thenReturn(Component.text("Prompt cancelled."));
    when(i18n.get("prompt.timed_out")).thenReturn(Component.text("Prompt timed out."));
    when(i18n.get("validation.invalid_integer"))
        .thenReturn(Component.text("Please enter a valid integer."));
    when(i18n.get("validation.invalid_string"))
        .thenReturn(Component.text("Input cannot be empty."));
    when(i18n.get("validation.answer_too_long"))
        .thenReturn(Component.text("Input exceeds maximum length."));
    when(i18n.get("prompt.error.invalid_title_filter"))
        .thenReturn(
            Component.text(
                "Invalid prompt configuration: TITLE filter cannot be used on a non-compound tag."));
    when(i18n.get("command.error.players_only"))
        .thenReturn(Component.text("Only players can cancel prompts."));
    when(i18n.get("command.cancel.no_active_prompt"))
        .thenReturn(Component.text("You have no active prompt."));
    when(i18n.get("command.reload.success")).thenReturn(Component.text("Configuration reloaded."));
    when(i18n.get("player_ui.search_instruction"))
        .thenReturn(Component.text("Type your search term in chat."));
    when(i18n.get("dialog.no_options"))
        .thenReturn(Component.text("No options available, enter argument manually."));

    // Key-specific stubs with placeholder (no-context overload, varargs)
    when(i18n.get(eq("prompt.error.command_failed"), any(Placeholder[].class)))
        .thenReturn(Component.text("Command failed."));
    when(i18n.get(eq("command.delegate.unknown_permission"), any(Placeholder[].class)))
        .thenReturn(Component.text("Unknown permission key."));
    when(i18n.get(eq("command.reload.failed"), any(Placeholder[].class)))
        .thenReturn(Component.text("Failed to reload."));
    when(i18n.get(eq("command.version"), any(Placeholder[].class)))
        .thenReturn(Component.text("CommandPrompterPaper v3.4.0-test"));
    when(i18n.get(eq("dialog.too_many_options"), any(Placeholder[].class)))
        .thenReturn(Component.text("Too many options, enter argument manually."));
    when(i18n.get(eq("validation.answer_too_long"), any(Placeholder[].class)))
        .thenReturn(Component.text("Input exceeds maximum length."));

    // Key-specific stubs with player context
    when(i18n.get(eq("prompt.error.command_failed"), any(Player.class), any(Placeholder[].class)))
        .thenReturn(Component.text("Command failed."));
    when(i18n.get(
            eq("command.delegate.unknown_permission"), any(Player.class), any(Placeholder[].class)))
        .thenReturn(Component.text("Unknown permission key."));
    when(i18n.get(eq("command.delegate.unknown_permission"), isNull(), any(Placeholder[].class)))
        .thenReturn(Component.text("Unknown permission key."));
    when(i18n.get(eq("command.version"), any(Player.class), any(Placeholder[].class)))
        .thenReturn(Component.text("CommandPrompterPaper v3.4.0-test"));
    when(i18n.get(eq("command.version"), isNull(), any(Placeholder[].class)))
        .thenReturn(Component.text("CommandPrompterPaper v3.4.0-test"));
    when(i18n.get(eq("dialog.no_options"), any(Player.class)))
        .thenReturn(Component.text("No options available, enter argument manually."));
    when(i18n.get(eq("dialog.too_many_options"), any(Player.class), any(Placeholder[].class)))
        .thenReturn(Component.text("Too many options, enter argument manually."));
    when(i18n.get(eq("validation.answer_too_long"), any(Player.class), any(Placeholder[].class)))
        .thenReturn(Component.text("Input exceeds maximum length."));
    when(i18n.get(eq("validation.answer_too_long"), any(Player.class)))
        .thenReturn(Component.text("Input exceeds maximum length."));

    // Key-specific stubs with player context (context-aware overloads used by
    // call sites that send a message directly to a Player)
    when(i18n.get(eq("validation.invalid_integer"), any(Player.class)))
        .thenReturn(Component.text("Please enter a valid integer."));
    when(i18n.get(eq("validation.dialog_field"), any(Player.class), any(Placeholder[].class)))
        .thenReturn(Component.text("Check field."));
    when(i18n.get(eq("validation.invalid_string"), any(Player.class)))
        .thenReturn(Component.text("Input cannot be empty."));
    when(i18n.get(eq("prompt.error.session_active"), any(Player.class)))
        .thenReturn(Component.text("You already have an active prompt."));
    when(i18n.get(eq("command.error.missing_preset"), any(Player.class)))
        .thenReturn(Component.text("Unknown preset."));
    when(i18n.get(eq("command.error.missing_validator"), any(Player.class)))
        .thenReturn(Component.text("Unknown validator."));
    when(i18n.get(eq("prompt.cancelled"), any(Player.class)))
        .thenReturn(Component.text("Prompt cancelled."));
    when(i18n.get(eq("prompt.timed_out"), any(Player.class)))
        .thenReturn(Component.text("Prompt timed out."));
    when(i18n.get(eq("prompt.error.invalid_title_filter"), any(Player.class)))
        .thenReturn(
            Component.text(
                "Invalid prompt configuration: TITLE filter cannot be used on a non-compound tag."));
    when(i18n.get(eq("command.cancel.no_active_prompt"), any(Player.class)))
        .thenReturn(Component.text("You have no active prompt."));
    when(i18n.get(eq("command.reload.success"), any(Player.class)))
        .thenReturn(Component.text("Configuration reloaded."));
    when(i18n.get(eq("player_ui.search_instruction"), any(Player.class)))
        .thenReturn(Component.text("Type your search term in chat."));
    when(i18n.get(eq("player_ui.no_answer"), any(Player.class)))
        .thenReturn(Component.text("The list of players did not load."));
    when(i18n.get(eq("player_ui.permission_filter"), any(Player.class)))
        .thenReturn(Component.text("A typed filter cannot use perm."));
    when(i18n.get(eq("command.reload.failed"), any(Player.class), any(Placeholder[].class)))
        .thenReturn(Component.text("Failed to reload."));

    // Null-context full-signature overloads: console/block senders keep
    // context-free formatting (no PAPI context).
    when(i18n.get(eq("command.reload.success"), isNull(), any(Placeholder[].class)))
        .thenReturn(Component.text("Configuration reloaded."));
    when(i18n.get(eq("command.reload.failed"), isNull(), any(Placeholder[].class)))
        .thenReturn(Component.text("Failed to reload."));

    when(configLoader.getI18n()).thenReturn(i18n);

    pluginLogger = new PluginLogger(plugin);
    when(plugin.getPluginLogger()).thenReturn(pluginLogger);

    hooks = HookManager.forTesting(plugin);
    for (var descriptor : BuiltInHooks.all()) {
      for (var key : descriptor.reservedFilters()) {
        hooks.withReservedFilters(key);
      }
    }
    when(plugin.hooks()).thenReturn(hooks);

    scheduler = new MockScheduler(plugin);
    when(plugin.getScheduler()).thenReturn(scheduler);

    network = new FakeNetwork();
    when(plugin.network()).thenReturn(network);

    var nonceRegistry = new dev.cyr1en.promptpaper.screen.confirmation.NonceResponseRegistry();
    when(plugin.getNonceRegistry()).thenReturn(nonceRegistry);

    var rateLimiter = new dev.cyr1en.promptpaper.screen.confirmation.ConfirmationRateLimiter();
    when(plugin.getRateLimiter()).thenReturn(rateLimiter);
  }

  @AfterEach
  void tearDown() {
    dev.cyr1en.promptui.ItemModelUtil.reset();
    unregisterPromptHandlers();
    HandlerList.unregisterAll((Plugin) plugin);
    MockBukkit.unmock();
  }

  /**
   * Registers the handlers through which enable passes a player's events to their prompt: {@link
   * PromptInputListener} and the plugin's own quit handler.
   */
  protected void registerPromptHandlers(ScreenManager screenManager) {
    unregisterPromptHandlers();
    when(plugin.getScreenManager()).thenReturn(screenManager);
    doCallRealMethod().when(plugin).onPlayerQuit(any(PlayerQuitEvent.class));
    promptInputListener = new PromptInputListener(screenManager);
    server.getPluginManager().registerEvents(promptInputListener, plugin);
    server
        .getPluginManager()
        .registerEvent(
            PlayerQuitEvent.class,
            plugin,
            EventPriority.NORMAL,
            (listener, event) -> plugin.onPlayerQuit((PlayerQuitEvent) event),
            plugin);
  }

  /** MockBukkit does not know the mocked plugin, so its handlers would run in the next test. */
  private void unregisterPromptHandlers() {
    if (promptInputListener == null) return;
    HandlerList.unregisterAll(promptInputListener);
    HandlerList.unregisterAll((Listener) plugin);
  }

  /** Registers a command that hands who ran it, and the line as they ran it, to the test. */
  protected void registerCommand(String name, BiConsumer<CommandSender, String> ran) {
    server
        .getCommandMap()
        .register(
            "test",
            new Command(name) {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                ran.accept(sender, label + " " + String.join(" ", args));
                return true;
              }
            });
  }

  /** How many handlers the plugin has on the server's events. */
  protected int registeredHandlers() {
    return HandlerList.getRegisteredListeners(plugin).size();
  }

  protected static final org.bukkit.NamespacedKey TEST_ITEM_MODEL_KEY =
      new org.bukkit.NamespacedKey("test", "captured_item_model");

  /**
   * Routes {@link dev.cyr1en.promptui.ItemModelUtil} writes into the target {@code ItemMeta}'s PDC
   * so tests on MockBukkit 1.21 observe exact applied keys and catch missing {@code setItemMeta}
   * calls.
   */
  protected void installItemModelCapture() {
    dev.cyr1en.promptui.ItemModelUtil.setApplier(
        (meta, key) -> {
          meta.getPersistentDataContainer()
              .set(
                  TEST_ITEM_MODEL_KEY,
                  org.bukkit.persistence.PersistentDataType.STRING,
                  key.toString());
          return true;
        });
  }

  protected String capturedItemModel(org.bukkit.inventory.ItemStack item) {
    if (item == null || !item.hasItemMeta()) return null;
    return item.getItemMeta()
        .getPersistentDataContainer()
        .get(TEST_ITEM_MODEL_KEY, org.bukkit.persistence.PersistentDataType.STRING);
  }

  protected PlayerMock createPlayer() {
    return createPlayer("Player");
  }

  protected PlayerMock createPlayer(String name) {
    var player = new TestPlayerMock(server, name);
    server.addPlayer(player);
    return player;
  }

  protected void performTicks(long ticks) {
    server.getScheduler().performTicks(ticks);
  }

  protected void performOneTick() {
    server.getScheduler().performOneTick();
  }
}

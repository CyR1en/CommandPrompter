package dev.cyr1en.promptpaper;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.approval.ApprovalCoordinator;
import dev.cyr1en.promptpaper.approval.PlayerInteractionLeaseRegistry;
import dev.cyr1en.promptpaper.command.CommandRegistrar;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.custom.CommandPrompterAPIFacade;
import dev.cyr1en.promptpaper.custom.CustomScreenAuditEvent;
import dev.cyr1en.promptpaper.custom.CustomScreenAuditLogger;
import dev.cyr1en.promptpaper.custom.CustomScreenRegistry;
import dev.cyr1en.promptpaper.custom.ScreenKeyResolver;
import dev.cyr1en.promptpaper.engine.CancellationMode;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.dispatch.Following;
import dev.cyr1en.promptpaper.execution.dispatch.ImmediateActionDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PaperImmediateActionDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PaperPrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.execution.postaction.OrdersFromNetwork;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.hook.ChatInputRouter;
import dev.cyr1en.promptpaper.hook.HookManager;
import dev.cyr1en.promptpaper.hook.hooks.BuiltInHooks;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import dev.cyr1en.promptpaper.item.catalog.ItemCatalogRegistry;
import dev.cyr1en.promptpaper.listener.CommandSendListener;
import dev.cyr1en.promptpaper.listener.PlayerCommandListener;
import dev.cyr1en.promptpaper.listener.PluginDisableListener;
import dev.cyr1en.promptpaper.listener.PromptInputListener;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.ProxyLink;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.SharedPresetsDownload;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationRateLimiter;
import dev.cyr1en.promptpaper.screen.confirmation.NonceResponseRegistry;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptpaper.screen.playerui.PlayerAnswers;
import dev.cyr1en.promptpaper.screen.playerui.PlayerLookup;
import dev.cyr1en.promptpaper.studio.StudioBridge;
import dev.cyr1en.promptpaper.util.PaperScheduler;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptpaper.util.Scheduler;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import dev.cyr1en.promptui.api.CommandPrompterAPI;
import dev.cyr1en.promptui.gui.Gui;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.util.Map;
import org.bstats.bukkit.Metrics;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Main Paper plugin entry point for CommandPrompter v3. Wires together the prompt engine, screen
 * manager, hooks, and listeners. Command registration is handled at the end of {@link #onEnable()}
 * via {@link CommandRegistrar} and {@code LifecycleEvents.COMMANDS} — this class is intentionally
 * unaware of the concrete command classes.
 *
 * <p>Registration deliberately happens in {@code onEnable()} rather than in {@link
 * CommandPrompterBootstrap#bootstrap} because Paper can fire the COMMANDS event before {@code
 * createPlugin()} populates the bootstrap's plugin reference, producing a null at registration time
 * and an NPE on the first command invocation.
 */
public class CommandPrompter extends JavaPlugin implements Listener {

  private final JsRuntime js;
  private PaperConfigLoader configLoader;
  private PluginLogger pluginLogger;
  private PromptEngine engine;
  private ScreenManager screenManager;
  private HeadCache headCache;
  private volatile HookManager hookManager;
  private ChatInputRouter chatInputRouter;
  private PresetRegistry presetRegistry;
  private StudioBridge studio;
  private ItemCatalogRegistry itemCatalogRegistry;
  private PromptFactory promptFactory;
  private Scheduler scheduler;
  private NonceResponseRegistry nonceResponseRegistry;
  private ConfirmationRateLimiter confirmationRateLimiter;
  private CustomScreenAuditLogger customScreenAuditLogger;
  private CustomScreenRegistry customScreenRegistry;
  private ScreenKeyResolver screenKeyResolver;
  private ExecutionRegistry executionRegistry;
  private ProxyLink proxyLink;
  private PlayerLookup playerLookup;
  private Following primaryCommandDispatcher;
  private PaperImmediateActionDispatcher immediateActionDispatcher;
  private ApprovalCoordinator approvalCoordinator;
  private ExecutionCoordinator executionCoordinator;
  private volatile boolean activeLifecycle;

  public CommandPrompter() {
    this(new JsRuntime());
  }

  /** Creates the plugin with the runtime that compiles its JS validators. */
  protected CommandPrompter(JsRuntime js) {
    this.js = js;
  }

  /**
   * Initializes all plugin subsystems: config, scheduler, engine, screen manager, listeners, hooks,
   * and the head cache. Finally registers a {@code LifecycleEvents.COMMANDS} handler that builds
   * and registers all top-level commands via {@link CommandRegistrar}. Disables the plugin on
   * failure.
   */
  @Override
  public void onEnable() {
    try {
      new Metrics(this, 5359);

      this.hookManager = new HookManager(this, BuiltInHooks.all());
      initLoggerAndConfig();
      // Before everything that registers a handler for messages from the proxy.
      this.proxyLink = new ProxyLink(this);
      initPresets();
      initItemCatalogs();
      initCustomScreenRegistryAndResolver();
      initCoreSubsystems();
      initListeners();
      initHooks();
      initNetworkHandlers();
      proxyLink.start();
      initCommands();

      // Providers can register synchronously when the service becomes available.
      activeLifecycle = true;
      registerServices();

      pluginLogger.info("CommandPrompterPaper v" + getPluginMeta().getVersion() + " enabled.");
    } catch (Exception e) {
      getLogger().severe("Failed to enable CommandPrompterPaper: " + e.getMessage());
      cleanupEnableFailure();
      getServer().getPluginManager().disablePlugin(this);
    }
  }

  private void initLoggerAndConfig() {
    this.pluginLogger = new PluginLogger(this);
    this.configLoader = new PaperConfigLoader(this, js);
    pluginLogger.reload(configLoader.getConfig());
    pluginLogger.debug(
        "Config loaded, debugMode="
            + configLoader.getConfig().debugMode()
            + " locale="
            + configLoader.getConfig().locale());
    pluginLogger.debug("I18n initialized for locale=" + configLoader.getConfig().locale());
  }

  private void initPresets() {
    this.presetRegistry = new PresetRegistry(this);
    this.presetRegistry.reload();
    var presetMsg = "Loaded presets: <green>%s prompts</green>, <gold>%s post commands</gold>";
    pluginLogger.info(presetMsg, presetRegistry.promptCount(), presetRegistry.postCommandCount());
    pluginLogger.debug("Loaded prompt IDs: " + String.join(", ", presetRegistry.getPromptIds()));
    pluginLogger.debug(
        "Loaded post-command IDs: " + String.join(", ", presetRegistry.getPostCommandIds()));
  }

  private void initItemCatalogs() {
    this.itemCatalogRegistry = new ItemCatalogRegistry(this);
    this.itemCatalogRegistry.reload();
    var snapshot = itemCatalogRegistry.getSnapshot();
    var catalogMsg = "Loaded item catalogs: <green>%s categories</green>, <gold>%s items</gold>";
    pluginLogger.info(catalogMsg, snapshot.categoryCount(), snapshot.totalEntryCount());
    pluginLogger.debug("Loaded catalog categories: " + String.join(", ", snapshot.categories()));
  }

  private void initCustomScreenRegistryAndResolver() {
    this.customScreenAuditLogger =
        event -> {
          if (pluginLogger == null) return;
          if (event.type() == CustomScreenAuditEvent.Type.REJECTED) {
            pluginLogger.warn(
                "Custom screen '%s' of the plugin %s was not registered: %s",
                event.key(), event.ownerName(), event.detail());
          } else {
            pluginLogger.info(
                "[CustomScreenAudit] "
                    + event.type()
                    + ": key='"
                    + event.key()
                    + "', owner='"
                    + event.ownerName()
                    + "', providerId="
                    + event.providerId()
                    + " ("
                    + event.detail()
                    + ")");
          }
        };

    this.customScreenRegistry =
        new CustomScreenRegistry(
            this::isPluginActive,
            () ->
                configLoader != null && configLoader.getPromptConfig() != null
                    ? configLoader.getPromptConfig().getScreenMappings()
                    : Map.of(),
            PromptConfig.RESERVED_SCREEN_KEYS,
            this.customScreenAuditLogger);
    this.screenKeyResolver =
        new ScreenKeyResolver(
            customScreenRegistry,
            () ->
                configLoader != null && configLoader.getPromptConfig() != null
                    ? configLoader.getPromptConfig().getScreenMappings()
                    : Map.of());
    pluginLogger.debug("CustomScreenRegistry and ScreenKeyResolver initialized");
  }

  private void initCoreSubsystems() {
    this.scheduler = new PaperScheduler(this);
    pluginLogger.debug("Scheduler: PaperScheduler (Folia-safe)");
    var leaseRegistry = new PlayerInteractionLeaseRegistry();
    this.engine = new PromptEngine(this, scheduler, screenKeyResolver, null, leaseRegistry);
    pluginLogger.debug("PromptEngine initialized");

    this.executionRegistry = new ExecutionRegistry();
    this.engine.setExecutionRegistry(executionRegistry);
    this.primaryCommandDispatcher =
        new Following(this, new PaperPrimaryCommandDispatcher(this, scheduler));
    this.immediateActionDispatcher = new PaperImmediateActionDispatcher(this, scheduler);

    this.nonceResponseRegistry = new NonceResponseRegistry();
    this.confirmationRateLimiter = new ConfirmationRateLimiter();
    pluginLogger.debug("Confirmation services initialized (nonce registry & rate limiter)");

    this.promptFactory = new PromptFactory(this);
    this.screenManager =
        new ScreenManager(this, engine, promptFactory, scheduler, null, null, null, null);
    this.approvalCoordinator =
        new ApprovalCoordinator(
            this,
            scheduler,
            executionRegistry,
            screenManager,
            engine,
            null,
            leaseRegistry,
            null,
            null,
            null,
            null);
    proxyLink.on(Message.AskTarget.class, approvalCoordinator::onAskedFromElsewhere);
    proxyLink.on(Message.AskCancel.class, approvalCoordinator::onQuestionCancelled);
    proxyLink.onUnlinked(approvalCoordinator::onUnlinked);
    this.executionCoordinator =
        new ExecutionCoordinator(
            this,
            engine,
            executionRegistry,
            primaryCommandDispatcher,
            immediateActionDispatcher,
            approvalCoordinator);
    this.screenManager.setExecutionCoordinator(executionCoordinator);
    this.engine.setExecutionCoordinator(executionCoordinator);
    pluginLogger.debug("ApprovalCoordinator and ExecutionCoordinator initialized");
    pluginLogger.debug(
        "ScreenManager initialized (factory: providers=" + promptFactory.providerCount() + ")");
  }

  private void initListeners() {
    this.headCache = new HeadCache(this, scheduler);
    this.headCache.registerBuiltInFilters();
    registerEvents(headCache);
    new PlayerAnswers(this).listen(proxyLink);
    pluginLogger.debug("HeadCache registered");

    var commandListener = new PlayerCommandListener(this, screenManager);
    registerEvents(commandListener);
    proxyLink.on(Message.Prompt.class, commandListener::onProxyPrompt);
    registerEvents(new CommandSendListener(this));
    registerEvents(new PluginDisableListener(this, screenManager));
    registerEvents(new PromptInputListener(screenManager));
    registerEvents(this);
    pluginLogger.debug("Listeners registered");
  }

  private void registerServices() {
    playerLookup = new PlayerLookup(this);
    var apiFacade =
        new CommandPrompterAPIFacade(
            customScreenRegistry, screenManager.getProviderLifecycleCoordinator(), playerLookup);
    getServer()
        .getServicesManager()
        .register(CommandPrompterAPI.class, apiFacade, this, ServicePriority.Normal);
    pluginLogger.debug("CommandPrompterAPI registered with Bukkit ServicesManager");
  }

  private void cleanupEnableFailure() {
    activeLifecycle = false;
    if (chatInputRouter != null) {
      chatInputRouter.detach();
    }
    var hooks = hooks();
    if (hooks != null) {
      hooks.disableAll();
    }
    if (customScreenRegistry != null) {
      customScreenRegistry.freeze();
    }
    try {
      if (getServer() != null && getServer().getServicesManager() != null) {
        getServer().getServicesManager().unregisterAll(this);
      }
    } catch (Throwable ignored) {
    }
    if (customScreenRegistry != null) {
      customScreenRegistry.unregisterAll();
    }
  }

  private void initHooks() {
    hookManager.enableAll();
    this.chatInputRouter = new ChatInputRouter(this, screenManager);
    this.chatInputRouter.attach(hookManager);
  }

  private void initNetworkHandlers() {
    new SharedPresetsDownload(this).register();
    new OrdersFromNetwork(this).register();
    primaryCommandDispatcher.register();
  }

  private void initCommands() {
    studio =
        new StudioBridge(
            presetRegistry,
            getServer().getName() + " " + getServer().getMinecraftVersion(),
            () -> !activeLifecycle || engine.isReloadInProgress(),
            message -> getLogger().info("[Studio] " + message));
    getLifecycleManager()
        .registerEventHandler(
            LifecycleEvents.COMMANDS,
            event -> new CommandRegistrar(this).registerAll(event.registrar()));
    pluginLogger.debug("Command registrar registered");
  }

  /** Applies the chat event priority when Bukkit is handling chat responses. */
  public void refreshChatListenerPriority() {
    if (chatInputRouter != null) chatInputRouter.refreshPriority();
  }

  /**
   * Registers the default chat listener's legacy chat handler if another plugin has started
   * listening on the legacy chat events. Called each time a chat prompt opens; does nothing when
   * CarbonChat or another hook handles chat input.
   */
  public void refreshLegacyChatHandler() {
    if (chatInputRouter != null) chatInputRouter.refreshLegacyHandler();
  }

  /**
   * Cancels all active screens and sessions for a disconnecting player. This closes the player's
   * prompt screen without a result, so no screen handles the quit itself.
   */
  @EventHandler
  public void onPlayerQuit(PlayerQuitEvent event) {
    var player = event.getPlayer();
    var uuid = player.getUniqueId();
    var eng = getEngine();
    var hasSession = eng != null && eng.hasActiveSession(player);
    var logger = getPluginLogger();
    if (logger != null) {
      logger.debug("Player quit: name=" + player.getName() + " hasSession=" + hasSession);
    }
    var appCoord = getApprovalCoordinator();
    if (appCoord != null) {
      appCoord.onInitiatorQuit(uuid);
      appCoord.onTargetQuit(uuid);
    }
    var screens = getScreenManager();
    if (screens != null) {
      screens.cancelAll(player, CancellationMode.DISCARD_ONLY, false);
    } else if (eng != null) {
      eng.discard(uuid);
    }
    var execCoord = getExecutionCoordinator();
    if (execCoord != null) {
      execCoord.cancel(uuid);
    }
  }

  /** Tears down hooks, cancels all active sessions, and logs shutdown. */
  @Override
  public void onDisable() {
    activeLifecycle = false;
    if (studio != null) studio.close();
    if (chatInputRouter != null) {
      chatInputRouter.detach();
      chatInputRouter = null;
    }
    var registry = getCustomScreenRegistry();
    if (registry != null) {
      registry.freeze();
    }
    try {
      if (getServer() != null && getServer().getServicesManager() != null) {
        getServer().getServicesManager().unregisterAll(this);
      }
    } catch (Throwable ignored) {
    }

    var logger = getPluginLogger();
    if (logger != null) {
      logger.debug("Disabling plugin");
    }

    var screens = getScreenManager();
    if (screens != null) {
      screens.bulkTeardownCustomScreens();
    }

    var hooks = hooks();
    if (hooks != null) hooks.disableAll();

    var eng = getEngine();
    if (eng != null) eng.cancelAll(CancellationMode.DISCARD_ONLY);
    var appCoord = getApprovalCoordinator();
    if (appCoord != null) {
      appCoord.shutdown();
    }
    var execCoord = getExecutionCoordinator();
    if (execCoord != null) execCoord.cancelAll();

    var nonces = getNonceRegistry();
    if (nonces != null) nonces.clear();
    var rateLimiter = getRateLimiter();
    if (rateLimiter != null) rateLimiter.clear();

    if (screens != null) {
      screens.teardownBuiltInScreens();
    }
    if (proxyLink != null) proxyLink.stop();
    if (playerLookup != null) playerLookup.stop();
    // Backstop for framework GUIs no screen tracks any more: Bukkit unregisters the GUI listener
    // after this method returns, and an open GUI without it lets players take its items.
    try {
      Gui.closeAllGuis();
    } catch (Throwable t) {
      if (logger != null) logger.debug("Unable to close GUIs on disable: " + t.getMessage());
    }

    if (logger != null) {
      logger.info("CommandPrompterPaper disabled.");
    }
  }

  /** Registers an event listener with the server. */
  private void registerEvents(Listener listener) {
    getServer().getPluginManager().registerEvents(listener, this);
  }

  public boolean isPluginActive() {
    return activeLifecycle && isEnabled();
  }

  public CustomScreenAuditLogger getCustomScreenAuditLogger() {
    return customScreenAuditLogger;
  }

  public CustomScreenRegistry getCustomScreenRegistry() {
    return customScreenRegistry;
  }

  public ScreenKeyResolver getScreenKeyResolver() {
    return screenKeyResolver;
  }

  public PaperConfigLoader getConfigLoader() {
    return configLoader;
  }

  public PluginLogger getPluginLogger() {
    return pluginLogger;
  }

  public PromptEngine getEngine() {
    return engine;
  }

  public ScreenManager getScreenManager() {
    return screenManager;
  }

  public ExecutionRegistry getExecutionRegistry() {
    return executionRegistry;
  }

  /**
   * The link to the proxy, never null. Without a proxy it does what {@link Network#ABSENT} does.
   */
  public Network network() {
    return proxyLink != null ? proxyLink : Network.ABSENT;
  }

  /** The same link, for those who reload or inspect it. */
  public ProxyLink getProxyLink() {
    return proxyLink;
  }

  public PrimaryCommandDispatcher getPrimaryCommandDispatcher() {
    return primaryCommandDispatcher;
  }

  public ImmediateActionDispatcher getImmediateActionDispatcher() {
    return immediateActionDispatcher;
  }

  public ApprovalCoordinator getApprovalCoordinator() {
    return approvalCoordinator;
  }

  public ExecutionCoordinator getExecutionCoordinator() {
    return executionCoordinator;
  }

  public HeadCache getHeadCache() {
    return headCache;
  }

  public HookManager hooks() {
    return hookManager;
  }

  public ChatInputRouter getChatInputRouter() {
    return chatInputRouter;
  }

  public PresetRegistry getPresetRegistry() {
    return presetRegistry;
  }

  public StudioBridge getStudio() {
    return studio;
  }

  public ItemCatalogRegistry getItemCatalogRegistry() {
    return itemCatalogRegistry;
  }

  public ItemCatalogRegistry getCatalogRegistry() {
    return itemCatalogRegistry;
  }

  public PromptFactory getPromptFactory() {
    return promptFactory;
  }

  public Scheduler getScheduler() {
    return scheduler;
  }

  public NonceResponseRegistry getNonceRegistry() {
    return nonceResponseRegistry;
  }

  public ConfirmationRateLimiter getRateLimiter() {
    return confirmationRateLimiter;
  }

  public PaperI18n getI18n() {
    return configLoader.getI18n();
  }
}

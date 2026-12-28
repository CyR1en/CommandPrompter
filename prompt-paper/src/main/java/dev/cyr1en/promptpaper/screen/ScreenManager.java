package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptcore.session.PromptSession;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.custom.ActiveScreenHandle;
import dev.cyr1en.promptpaper.custom.CustomScreenAdapter;
import dev.cyr1en.promptpaper.custom.CustomScreenHandle;
import dev.cyr1en.promptpaper.custom.CustomScreenRegistry;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.custom.ProviderLifecycleCoordinator;
import dev.cyr1en.promptpaper.custom.ScreenResolution;
import dev.cyr1en.promptpaper.custom.SessionVerificationSnapshot;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.engine.InterceptResult;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.dispatch.PaperImmediateActionDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PaperPrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.item.snapshot.ItemSnapshot;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.network.PicksPlayer;
import dev.cyr1en.promptpaper.preset.ActionsSource;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.PromptDefinition;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationPromptScreen;
import dev.cyr1en.promptpaper.screen.dialog.AnswerEncoding;
import dev.cyr1en.promptpaper.screen.dialog.DialogCompletionContext;
import dev.cyr1en.promptpaper.screen.dialog.DialogInputKind;
import dev.cyr1en.promptpaper.screen.dialog.DialogLifecycle;
import dev.cyr1en.promptpaper.util.Scheduler;
import dev.cyr1en.promptui.DialogScreen;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongPredicate;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Orchestrates prompt sessions by routing tags to the appropriate screen type, collecting answers,
 * and dispatching the assembled command.
 */
public class ScreenManager {

  @FunctionalInterface
  public interface ScreenCreator {
    InputScreen create(Player player, PromptTag tag, DialogCompletionContext context);

    /**
     * @param trustedOrigin whether the command line was written by the console ({@code
     *     /consoledelegate}, {@code /playerdelegate}) instead of typed by a player
     */
    default InputScreen create(
        Player player, PromptTag tag, DialogCompletionContext context, boolean trustedOrigin) {
      return create(player, tag, context);
    }
  }

  private static ScreenCreator factoryCreator(PromptFactory factory) {
    return new ScreenCreator() {
      @Override
      public InputScreen create(Player player, PromptTag tag, DialogCompletionContext context) {
        return factory.createFromTag(player, tag, context);
      }

      @Override
      public InputScreen create(
          Player player, PromptTag tag, DialogCompletionContext context, boolean trustedOrigin) {
        return factory.createFromTag(player, tag, context, trustedOrigin);
      }
    };
  }

  public enum DispatchMode {
    NORMAL,
    CONSOLE,
    ATTACHMENT
  }

  private final CommandPrompter plugin;
  private final PromptEngine engine;
  private final PromptFactory factory;
  private final Scheduler scheduler;
  private final ScreenCreator screenCreator;
  private final ScreenAnswerValidator validator;
  private final ScreenResultRouter resultRouter;
  private final Function<Player, PlayerExecutor> playerExecutorFactory;
  private final ScreenLifecycle lifecycle;
  private final ScreenTimeouts timeouts;
  private final Map<UUID, DispatchMode> dispatchModes;
  private final Map<UUID, String> attachmentKeys;
  private final Set<UUID> teardownInProgress;

  /** Maximum retries for a screen that supplies invalid answers from open(). */
  public static final int MAX_CONSECUTIVE_REJECTED_ANSWERS = 20;

  /** Verified item snapshots of a session's slot-format item answers, by answer index. */
  private record ItemSelections(long incarnation, Map<Integer, ItemSnapshot> byAnswerIndex) {}

  private final Map<UUID, ItemSelections> itemSelections = new ConcurrentHashMap<>();

  /** Who a session's player picked in PlayerUI, by answer index. */
  private record PlayerPicks(
      long incarnation, Map<Integer, PickedPlayer> byAnswerIndex, PickedPlayer followed) {}

  private final Map<UUID, PlayerPicks> playerPicks = new ConcurrentHashMap<>();

  /** A session that waits to hear which players named in an answer are on other servers. */
  private record NameCheck(PromptSession session, boolean inChat) {}

  private final Map<UUID, NameCheck> nameChecks = new ConcurrentHashMap<>();
  private final PromptTimeoutWarnings timeoutWarnings = new PromptTimeoutWarnings();

  private final ProviderLifecycleCoordinator providerLifecycleCoordinator;
  private volatile ExecutionCoordinator executionCoordinator;
  private static final java.util.regex.Pattern C0_CONTROLS =
      java.util.regex.Pattern.compile("[\\u0000-\\u001F\\u007F]");

  public ScreenManager(
      CommandPrompter plugin, PromptEngine engine, PromptFactory factory, Scheduler scheduler) {
    this(
        plugin, engine, factory, scheduler, factory != null ? factoryCreator(factory) : null, null);
  }

  public ScreenManager(
      CommandPrompter plugin,
      PromptEngine engine,
      PromptFactory factory,
      Scheduler scheduler,
      ScreenCreator screenCreator) {
    this(plugin, engine, factory, scheduler, screenCreator, null);
  }

  public ScreenManager(
      CommandPrompter plugin,
      PromptEngine engine,
      PromptFactory factory,
      Scheduler scheduler,
      ScreenCreator screenCreator,
      Function<Player, PlayerExecutor> playerExecutorFactory) {
    this(plugin, engine, factory, scheduler, screenCreator, playerExecutorFactory, null);
  }

  public ScreenManager(
      CommandPrompter plugin,
      PromptEngine engine,
      PromptFactory factory,
      Scheduler scheduler,
      ScreenCreator screenCreator,
      Function<Player, PlayerExecutor> playerExecutorFactory,
      dev.cyr1en.promptpaper.custom.CustomScreenAuditLogger auditLogger) {
    this(
        plugin,
        engine,
        factory,
        scheduler,
        screenCreator,
        playerExecutorFactory,
        auditLogger,
        null);
  }

  public ScreenManager(
      CommandPrompter plugin,
      PromptEngine engine,
      PromptFactory factory,
      Scheduler scheduler,
      ScreenCreator screenCreator,
      Function<Player, PlayerExecutor> playerExecutorFactory,
      dev.cyr1en.promptpaper.custom.CustomScreenAuditLogger auditLogger,
      ExecutionCoordinator executionCoordinator) {
    this.plugin = plugin;
    this.engine = engine;
    this.factory = factory;
    this.scheduler = scheduler;
    this.validator = new ScreenAnswerValidator(plugin, engine);
    this.resultRouter = new ScreenResultRouter(plugin, this::presetDefinition);
    this.screenCreator =
        screenCreator != null ? screenCreator : (factory != null ? factoryCreator(factory) : null);
    this.playerExecutorFactory =
        playerExecutorFactory != null
            ? playerExecutorFactory
            : p -> PlayerExecutor.forPlayer(plugin, p);
    this.lifecycle = new ScreenLifecycle(plugin, engine);
    this.timeouts = new ScreenTimeouts(plugin);
    this.dispatchModes = new ConcurrentHashMap<>();
    this.attachmentKeys = new ConcurrentHashMap<>();
    this.teardownInProgress = ConcurrentHashMap.newKeySet();
    dev.cyr1en.promptpaper.custom.CustomScreenAuditLogger effectiveAuditLogger =
        auditLogger != null
            ? auditLogger
            : (plugin != null && plugin.getCustomScreenAuditLogger() != null
                ? plugin.getCustomScreenAuditLogger()
                : dev.cyr1en.promptpaper.custom.CustomScreenAuditLogger.noop());
    this.providerLifecycleCoordinator =
        new ProviderLifecycleCoordinator(
            engine != null && engine.getScreenKeyResolver() != null
                ? engine.getScreenKeyResolver().customRegistry()
                : new CustomScreenRegistry(),
            this,
            effectiveAuditLogger,
            this.playerExecutorFactory);
    if (executionCoordinator != null) {
      this.executionCoordinator = executionCoordinator;
    } else {
      var reg = new ExecutionRegistry();
      var primaryDisp = new PaperPrimaryCommandDispatcher(plugin, scheduler);
      var actionDisp = new PaperImmediateActionDispatcher(plugin, scheduler);
      this.executionCoordinator =
          new ExecutionCoordinator(
              plugin, engine, reg, primaryDisp, actionDisp, this.playerExecutorFactory);
    }
    if (this.engine != null) {
      this.engine.setExecutionCoordinator(this.executionCoordinator);
    }
  }

  public ExecutionCoordinator getExecutionCoordinator() {
    return executionCoordinator;
  }

  public void setExecutionCoordinator(ExecutionCoordinator executionCoordinator) {
    if (executionCoordinator != null) {
      this.executionCoordinator = executionCoordinator;
      if (this.engine != null) {
        this.engine.setExecutionCoordinator(executionCoordinator);
      }
    }
  }

  public ProviderLifecycleCoordinator getProviderLifecycleCoordinator() {
    return providerLifecycleCoordinator;
  }

  public ActiveScreenHandle getActiveScreenHandle(UUID uuid) {
    return lifecycle.active(uuid);
  }

  public Set<UUID> getActivePlayersForProvider(long providerId) {
    return lifecycle.playersForProvider(providerId);
  }

  public boolean verifyAttempt(SessionVerificationSnapshot snapshot) {
    if (snapshot == null) return false;
    var player = Bukkit.getPlayer(snapshot.playerUuid());
    return player != null && verifyAttempt(player, snapshot);
  }

  private boolean verifyAttempt(Player player, SessionVerificationSnapshot snapshot) {
    return lifecycle.currentSession(player, snapshot) != null;
  }

  /**
   * Intercepts the command line for prompt tags and begins showing the first prompt to the player.
   *
   * @return how the engine classified this command. A screen that fails to start tears the session
   *     down and erases the engine's per-player record, but the command was still claimed and must
   *     not run.
   */
  public InterceptResult startSession(Player player, String commandLine) {
    return startSession(player, commandLine, CommandOrigin.SERVER);
  }

  /** Like {@link #startSession(Player, String)}, for a line from the given origin. */
  public InterceptResult startSession(Player player, String commandLine, CommandOrigin origin) {
    var result = engine.interceptResult(player, commandLine, origin);
    var parsed = result.toOptional();
    if (parsed.isEmpty()) {
      plugin.getPluginLogger().debug("No prompts to show for " + player.getName());
      return result;
    }
    plugin
        .getPluginLogger()
        .debug(
            "Starting session for "
                + player.getName()
                + " with "
                + parsed.get().promptTags().size()
                + " prompts");
    var started = engine.runIfReloadNotInProgress(() -> showNextPrompt(player));
    if (!started) {
      engine.discard(player.getUniqueId());
      engine.rejectIfReloading(player);
    }
    return result;
  }

  /**
   * Like {@link #startSession} but with a dispatch mode and optional permission key for
   * post-session command execution.
   */
  public void startDelegatedSession(
      Player target, String commandLine, DispatchMode mode, String permissionKey) {
    var uuid = target.getUniqueId();
    try {
      var task =
          target
              .getScheduler()
              .run(
                  plugin,
                  scheduledTask ->
                      startDelegatedSessionOnPlayer(target, commandLine, mode, permissionKey),
                  () -> discardState(uuid));
      if (task == null) discardState(uuid);
    } catch (Throwable t) {
      plugin
          .getPluginLogger()
          .err("Unable to schedule delegated session for " + uuid + ": " + t.getMessage());
      discardState(uuid);
    }
  }

  private void startDelegatedSessionOnPlayer(
      Player target, String commandLine, DispatchMode mode, String permissionKey) {
    var uuid = target.getUniqueId();
    // The target may already be answering a prompt or waiting on an execution of their own. A
    // failure below must not take those with it.
    boolean hadSession = engine.hasActiveSession(target);
    boolean hadExecution = hasActiveExecution(uuid);
    try {
      plugin
          .getPluginLogger()
          .debug(
              "Delegated session: target="
                  + target.getName()
                  + " mode="
                  + mode
                  + " permKey="
                  + permissionKey);
      // The delegate command already removed the typed slash; any slash left is the label's own.
      var normalized = commandLine.replace("%target_player%", target.getName());
      var parsed = engine.intercept(target, normalized, true);
      if (parsed.isEmpty()) {
        if (!engine.commandHasTagForm(normalized)) {
          plugin.getPluginLogger().debug("No prompts, dispatching directly");
          dispatchDirect(target, normalized, mode, permissionKey);
        } else {
          reportDelegatedRejection(target);
        }
        return;
      }
      var started =
          engine.runIfReloadNotInProgress(
              () -> {
                if (mode != DispatchMode.NORMAL) {
                  dispatchModes.put(uuid, mode);
                  if (permissionKey != null) attachmentKeys.put(uuid, permissionKey);
                }
                showNextPrompt(target);
              });
      if (!started) {
        engine.discard(uuid);
        engine.rejectIfReloading(target);
      }
    } catch (Throwable t) {
      plugin.getPluginLogger().err("Delegated session failed for " + uuid + ": " + t.getMessage());
      if (hadSession) return;
      if (!hadExecution) {
        discardState(uuid);
        return;
      }
      // Drop only the session this attempt started; the earlier execution keeps running.
      unlinkAndInvalidateScreen(uuid, true);
      takeDispatchContext(uuid);
      if (plugin.getNonceRegistry() != null) plugin.getNonceRegistry().invalidatePlayer(uuid);
      engine.discard(uuid);
    }
  }

  private boolean hasActiveExecution(UUID uuid) {
    try {
      var registry = plugin.getExecutionRegistry();
      return registry != null && registry.hasActiveExecution(uuid);
    } catch (RuntimeException e) {
      return false;
    }
  }

  /**
   * Tells the console, which ran the console-only delegate command, why no prompt started for the
   * target. Without this a rejected delegated prompt did nothing visible at all.
   */
  private void reportDelegatedRejection(Player target) {
    var result = engine.lastInterceptResult(target).orElse(null);
    String reason;
    if (result instanceof dev.cyr1en.promptpaper.engine.InterceptResult.RejectedActiveSession) {
      reason = "the target already has an active prompt";
    } else if (result
        instanceof dev.cyr1en.promptpaper.engine.InterceptResult.RejectedFailClosed failClosed) {
      reason = failClosed.reason();
    } else {
      reason = "the command has prompt syntax but no prompts";
    }
    plugin
        .getPluginLogger()
        .warn(
            "Delegated prompt for %s was not started; nothing was dispatched: %s",
            target.getName(), reason);
  }

  private void dispatchDirect(
      Player target, String commandLine, DispatchMode mode, String permissionKey) {
    var uuid = target.getUniqueId();
    var permissionSnapshot =
        mode == DispatchMode.ATTACHMENT
            ? capturePermissionSnapshot(permissionKey)
            : List.<String>of();
    var dispatchSnapshot =
        switch (mode) {
          case CONSOLE -> DispatchContextSnapshot.console();
          case ATTACHMENT ->
              new DispatchContextSnapshot(
                  dev.cyr1en.promptpaper.preset.ExecuteAs.PLAYER,
                  permissionKey,
                  true,
                  permissionSnapshot);
          default -> DispatchContextSnapshot.player();
        };
    var snapshot =
        plugin != null
                && plugin.getPresetRegistry() != null
                && plugin.getPresetRegistry().getSnapshot() != null
            ? plugin.getPresetRegistry().getSnapshot()
            : dev.cyr1en.promptpaper.preset.PresetSnapshot.empty();
    var parsed =
        new dev.cyr1en.promptcore.ParsedCommand(
            commandLine, List.of(), List.of(), dev.cyr1en.promptcore.ParserConfig.ANGLE_BRACKETS);
    var templateSyntax =
        plugin != null
                && plugin.getConfigLoader() != null
                && plugin.getConfigLoader().getConfig() != null
            ? plugin.getConfigLoader().getConfig().templateSyntax()
            : dev.cyr1en.promptcore.logic.transform.TemplateSyntax.DEFAULT;
    var plan =
        dev.cyr1en.promptcore.plan.ExecutionPlanAdapter.fromParsedCommand(parsed, templateSyntax);
    var sessionResult =
        new dev.cyr1en.promptcore.SessionResult(commandLine, List.of(), List.of(), List.of());
    var completion =
        InputCompletion.of(uuid, 1L, 0L, sessionResult, plan, snapshot, dispatchSnapshot)
            .withOrigin(CommandOrigin.DELEGATE);
    executionCoordinator.coordinate(target, completion, sessionResult);
  }

  /**
   * Advances the session to the next prompt tag and displays it, or completes the session if all
   * prompts have been answered.
   */
  public void showNextPrompt(Player player) {
    var session = engine.getSession(player);
    if (session.isEmpty() || !session.get().isActive()) return;
    var current = session.get().currentPrompt();
    if (current.isEmpty()) return;
    var tag = current.get();
    var kind = DialogInputKind.parse(tag.filter());
    if (!tag.isCompound() && (kind == DialogInputKind.TITLE || kind == DialogInputKind.BODY)) {
      plugin
          .getPluginLogger()
          .warn(
              "Player "
                  + player.getName()
                  + " initiated a prompt containing a non-compound tag with a layout filter: "
                  + tag.rawTag());
      player.sendMessage(
          plugin.getConfigLoader().getI18n().get("prompt.error.invalid_title_filter", player));
      cancelAll(player);
      return;
    }
    showPrompt(player, tag);
  }

  /**
   * Builds the completion context, creates the screen via the factory (the single
   * presentation-materialization boundary), and opens it for the player.
   */
  private void showPrompt(Player player, PromptTag tag) {
    InputScreen screen = null;
    var uuid = player.getUniqueId();
    var sessionOpt = engine.getSession(player);
    if (sessionOpt.isEmpty() || !sessionOpt.get().isActive()) return;
    var session = sessionOpt.get();
    var snapshot = lifecycle.nextAttempt(uuid, session);
    boolean linked = false;

    // Re-resolve the screen key immediately before creation
    var resolution = engine.getScreenKeyResolver().resolve(tag.key());
    if (resolution instanceof ScreenResolution.Unresolved) {
      plugin
          .getPluginLogger()
          .warn(
              "Failed to resolve screen key '"
                  + tag.key()
                  + "' for player "
                  + player.getName()
                  + "; failing closed");
      teardown(player, CancelReason.ERROR, false, false);
      return;
    }

    // Both delegate commands are console-only, so the console wrote this command line.
    var mode = dispatchModes.get(uuid);
    var trustedOrigin = mode == DispatchMode.CONSOLE || mode == DispatchMode.ATTACHMENT;
    CustomScreenHandle customHandle = null;
    try {
      if (resolution instanceof ScreenResolution.Custom customRes) {
        customHandle = customRes.handle();
        if (!customHandle.isActive()) {
          plugin
              .getPluginLogger()
              .warn(
                  "Custom screen provider '"
                      + customHandle.key()
                      + "' is no longer active for player "
                      + player.getName()
                      + "; failing closed");
          teardown(player, CancelReason.ERROR, false, false);
          return;
        }

        var expandedTag = PromptFactory.expandInlineTag(plugin, player, tag, trustedOrigin);
        var screenContext =
            new dev.cyr1en.promptui.api.ScreenContext(
                customHandle.key(),
                expandedTag.displayText(),
                expandedTag.flags(),
                expandedTag.sanitize(),
                expandedTag.filter());

        var playerExecutor = playerExecutorFactory.apply(player);
        var customHandleRef = customHandle;
        var adapter =
            CustomScreenAdapter.lazy(
                customHandleRef,
                () ->
                    customHandleRef
                        .invokeFactory(
                            promptFactory -> promptFactory.createScreen(player, screenContext))
                        .orElse(null),
                playerExecutor,
                snapshot,
                this::verifyAttempt,
                () -> discardAttempt(snapshot));

        if (expandedTag.title() != null) {
          screen = new TitleWrapperScreen(adapter, expandedTag.title(), player, scheduler, plugin);
        } else {
          screen = adapter;
        }
      } else {
        var context = buildCompletionContext(player, tag, resolution);
        screen =
            screenCreator != null
                ? screenCreator.create(player, tag, context, trustedOrigin)
                : factory.createFromTag(player, tag, context, trustedOrigin);
      }

      if (screen == null) {
        throw new IllegalStateException("Screen creation returned null");
      }

      plugin
          .getPluginLogger()
          .debug(
              "Showing prompt for "
                  + player.getName()
                  + " key="
                  + tag.key()
                  + " screen="
                  + screen.getClass().getSimpleName()
                  + " inc="
                  + snapshot.expectedIncarnation()
                  + " gen="
                  + snapshot.expectedGeneration()
                  + " attempt="
                  + snapshot.attemptToken());

      linked = lifecycle.link(snapshot, screen, customHandle);
      if (!linked) {
        plugin
            .getPluginLogger()
            .warn(
                "Custom screen provider '"
                    + (customHandle != null ? customHandle.key() : tag.key())
                    + "' became inactive during screen linking for player "
                    + player.getName()
                    + "; failing closed");
        ScreenLifecycle.invalidate(screen, true);
        cancelTimeout(uuid);
        lifecycle.unlink(uuid);
        var dispatchContext = takeDispatchContext(uuid);
        var picks = currentPicks(player);
        // As in teardown: release before the cancel, which starts the on-cancel actions that a
        // later executionCoordinator.cancel would stop again.
        releaseDerivedResources(uuid);
        try {
          player.closeInventory();
        } catch (Throwable ignored) {
        }
        engine.cancel(
            player,
            CancelReason.MANUAL,
            dispatchContext,
            dev.cyr1en.promptpaper.engine.CancellationMode.USER_ACTIONS,
            picks);
        return;
      }

      screen.onResult(
          result ->
              onPlayer(
                  player, snapshot, current -> handleResult(player, current, snapshot, result)));
      screen.onOpenFailure(
          error ->
              onPlayer(player, snapshot, current -> handleOpenFailure(player, snapshot, error)));

      var confirmation = unwrapConfirmationScreen(screen);
      int configuredTimeout =
          confirmation != null && confirmation.timeoutSeconds() != null
              ? confirmation.timeoutSeconds()
              : tag.timeout() != null
                  ? tag.timeout()
                  : plugin.getConfigLoader().getConfig().promptTimeout();
      // Without a timeout a dialog's click callbacks still expire, and then the player can neither
      // answer nor close it. End the session when they do.
      var shownScreen = screen;
      boolean untilCallbacksExpire = configuredTimeout <= 0 && showsBuiltInDialog(shownScreen);
      int timeoutSecs =
          untilCallbacksExpire ? DialogLifecycle.callbackLifetimeSeconds() : configuredTimeout;
      java.util.function.BooleanSupplier stillApplies =
          untilCallbacksExpire ? () -> showsBuiltInDialog(shownScreen) : () -> true;
      Runnable startTimeout =
          () -> {
            scheduleTimeout(player, timeoutSecs, snapshot, stillApplies);
            // Callback expiry alone is not a configured prompt timeout.
            timeoutWarnings.start(
                plugin,
                player,
                configuredTimeout,
                () -> verifyAttempt(player, snapshot),
                engine::isReloadInProgress);
          };
      if (screen instanceof TitleWrapperScreen titleWrapper) {
        titleWrapper.setOnDelegateOpen(startTimeout);
      } else {
        startTimeout.run();
      }
      // Scheduling can fail synchronously if the player has just retired.
      if (verifyAttempt(player, snapshot)) screen.open();
    } catch (Throwable e) {
      // A screen can synchronously answer in open() and then throw. Its successor owns the
      // timeout and the session in that case.
      if (!linked || verifyAttempt(player, snapshot)) {
        ScreenLifecycle.invalidate(screen, true);
        teardown(player, CancelReason.ERROR, true, false);
      }
      plugin
          .getPluginLogger()
          .err("Unable to open prompt screen for " + uuid + ": " + safeMessage(e));
      // The failure is fully handled here. Rethrowing it would make the callers discard the
      // player's state again, which cancels the on-cancel actions just started.
      if (e instanceof Error error) throw error;
    }
  }

  /**
   * Builds a {@link DialogCompletionContext} for TAB prompts (both inline {@code d:tab} and preset
   * dialogs with {@code actions_source: "tab_completion"}) by reconstructing the partial command
   * from the session's parsed command and current answers. Returns null for non-TAB prompts.
   */
  private DialogCompletionContext buildCompletionContext(
      Player player, PromptTag tag, ScreenResolution resolution) {
    if (tag.isPreset()) {
      var registry = plugin.getPresetRegistry();
      if (registry != null) {
        var captured = engine.getInceptionArtifacts(player.getUniqueId());
        var snapshot =
            captured.isPresent() ? captured.get().presetSnapshot() : registry.getSnapshot();
        var optDef = snapshot.getPrompt(tag.displayText());
        if (optDef.isPresent() && optDef.get() instanceof DialogPrompt dialogPrompt) {
          var dt = dialogPrompt.dialogType();
          if (dt != null && dt.actionsSource() == ActionsSource.TAB_COMPLETION) {
            var session = engine.getSession(player).orElse(null);
            if (session == null) return null;
            var partial = session.buildPartialCommand();
            return new DialogCompletionContext(player, partial, engine.originOf(player));
          }
        }
      }
      return null;
    }
    if (!(resolution instanceof ScreenResolution.BuiltIn builtIn)
        || builtIn.screenType() != ScreenType.DIALOG
        || DialogInputKind.parse(tag.filter()) != DialogInputKind.TAB) {
      return null;
    }
    var session = engine.getSession(player).orElse(null);
    if (session == null) return null;
    var partial = session.buildPartialCommand();
    return new DialogCompletionContext(player, partial, engine.originOf(player));
  }

  /** Routes chat on the player's executor, retaining the attempt that received the message. */
  public void handleChatInput(Player player, String input) {
    var handle = getActiveScreenHandle(player.getUniqueId());
    if (handle == null) return;
    var chatScreen = chatScreen(handle.screen());
    if (chatScreen == null) return;
    playerExecutorFactory
        .apply(player)
        .execute(
            () -> {
              if (lifecycle.active(handle.playerUuid()) != handle || !chatScreen.isOpen()) return;
              cancelTimeout(player);
              chatScreen.handleInput(input);
            },
            () -> discardAttempt(handle));
  }

  /** Both success and open failure may originate off-region. Check the attempt after the hop. */
  private void onPlayer(
      Player player, SessionVerificationSnapshot snapshot, Consumer<PromptSession> callback) {
    try {
      playerExecutorFactory
          .apply(player)
          .execute(
              () -> {
                var current = lifecycle.currentSession(player, snapshot);
                if (current != null) runInSession(player, current, callback);
              },
              () -> discardAttempt(snapshot));
    } catch (Exception e) {
      plugin
          .getPluginLogger()
          .debug(
              "Unable to schedule screen callback for "
                  + snapshot.playerUuid()
                  + ": "
                  + safeMessage(e));
      discardAttempt(snapshot);
    }
  }

  /** Runs on the player's scheduler. A failure ends the session. */
  private void runInSession(
      Player player, PromptSession session, Consumer<PromptSession> callback) {
    if (isDisconnecting(player)) {
      discardDisconnecting(player);
      return;
    }
    try {
      callback.accept(session);
    } catch (RuntimeException failure) {
      // Validation may have already consumed the handle. Drop only the failed session.
      discardIfCurrent(player, session);
      plugin
          .getPluginLogger()
          .debug(
              "Unable to process screen callback for "
                  + player.getUniqueId()
                  + ": "
                  + safeMessage(failure));
    }
  }

  private void discardIfCurrent(Player player, PromptSession session) {
    if (isCurrent(player, session)) discardState(player.getUniqueId());
  }

  private boolean isCurrent(Player player, PromptSession session) {
    return engine.getSession(player).orElse(null) == session;
  }

  private static String safeMessage(Throwable error) {
    return error.getMessage() != null
        ? C0_CONTROLS.matcher(error.getMessage()).replaceAll("")
        : error.getClass().getSimpleName();
  }

  private void handleOpenFailure(
      Player player, SessionVerificationSnapshot snapshot, Throwable error) {
    plugin
        .getPluginLogger()
        .debug(
            "Screen open failure for "
                + player.getName()
                + " inc="
                + snapshot.expectedIncarnation()
                + " gen="
                + snapshot.expectedGeneration()
                + " attempt="
                + snapshot.attemptToken()
                + (error != null ? ": " + safeMessage(error) : ""));
    teardown(player, CancelReason.ERROR, true, false);
  }

  private void handleResult(
      Player player,
      PromptSession session,
      SessionVerificationSnapshot snapshot,
      ScreenResult result) {
    var screen = lifecycle.take(snapshot);
    if (screen == null) return;
    cancelTimeout(player);
    long expectedIncarnation = snapshot.expectedIncarnation();
    long expectedGeneration = snapshot.expectedGeneration();
    plugin
        .getPluginLogger()
        .debug(
            "Screen result for "
                + player.getName()
                + " cancelled="
                + result.cancelled()
                + " reason="
                + result.cancelReason()
                + " inc="
                + expectedIncarnation
                + " gen="
                + expectedGeneration
                + " attempt="
                + snapshot.attemptToken());
    var tag = session.currentPrompt().orElseThrow();
    switch (resultRouter.route(player, tag, screen, result)) {
      case ScreenResultRouter.Cancel(var reason) -> teardown(player, reason, false, true);
      case ScreenResultRouter.Confirmation(var answers) -> {
        if (checkBreakIf(player, tag, answers)) return;
        var submitted = engine.submitAnswers(player, answers, answers.size());
        handleSubmitted(player, submitted, expectedIncarnation, expectedGeneration);
      }
      case ScreenResultRouter.Batch(var expected) ->
          handleBatchResult(
              player,
              session,
              tag,
              result.answer(),
              expected,
              expectedIncarnation,
              expectedGeneration);
      case ScreenResultRouter.Single ignored ->
          handleSingleResult(
              player, session, tag, screen, result, expectedIncarnation, expectedGeneration);
    }
  }

  /**
   * Finds out which players named in a prompt's answers are on other servers, then goes on. That is
   * at once when there is nobody to ask about.
   *
   * <p>While the proxy is asked, the player has no screen and no timeout, because both ended with
   * the answer, so another answer or a late timeout finds nothing to act on. They still count as
   * being in a prompt. A session that was cancelled or replaced meanwhile is left alone.
   *
   * @param inChat whether the answer was typed in chat
   */
  private void lookUpNames(
      Player player,
      PromptSession session,
      PromptTag tag,
      boolean inChat,
      Set<String> names,
      Consumer<NetworkNames> next) {
    var origin = engine.originOf(player);
    Consumer<Optional<Set<String>>> goOn =
        elsewhere -> {
          if (elsewhere.isPresent()) {
            next.accept(new NetworkNames(origin, elsewhere.get()));
            return;
          }
          player.sendMessage(
              plugin.getConfigLoader().getI18n().get("network.check.no_answer", player));
          reshowAfterRejectedAnswer(player, tag);
        };
    var lookup = validator.findElsewhere(player, names);
    if (lookup.isDone()) {
      goOn.accept(lookup.join());
      return;
    }
    var uuid = player.getUniqueId();
    var check = new NameCheck(session, inChat);
    nameChecks.put(uuid, check);
    lookup.thenAccept(
        elsewhere ->
            playerExecutorFactory
                .apply(player)
                .execute(
                    () -> {
                      nameChecks.remove(uuid, check);
                      if (!isCurrent(player, session)) return;
                      runInSession(player, session, current -> goOn.accept(elsewhere));
                    },
                    () -> {
                      nameChecks.remove(uuid, check);
                      discardIfCurrent(player, session);
                    }));
  }

  private void handleSingleResult(
      Player player,
      PromptSession session,
      PromptTag tag,
      InputScreen screen,
      ScreenResult result,
      long expectedIncarnation,
      long expectedGeneration) {
    Consumer<NetworkNames> submit =
        names ->
            submitSingleAnswer(
                player, tag, screen, result, names, expectedIncarnation, expectedGeneration);
    var origin = engine.originOf(player);
    var name = validator.nameToLookUp(player, result.answer(), tag, null, origin);
    var picked = pickedIn(screen);
    if (picked != null && name.isPresent() && name.get().equals(picked.name())) {
      // The proxy confirmed the pick a moment ago.
      submit.accept(new NetworkNames(origin, Set.of(picked.name())));
      return;
    }
    var inChat = withoutWrappers(screen) instanceof ChatPromptScreen;
    lookUpNames(player, session, tag, inChat, name.map(Set::of).orElseGet(Set::of), submit);
  }

  private void submitSingleAnswer(
      Player player,
      PromptTag tag,
      InputScreen screen,
      ScreenResult result,
      NetworkNames names,
      long expectedIncarnation,
      long expectedGeneration) {
    int answerIndex = nextAnswerIndex(player);
    var picked = pickedIn(screen);
    var cleanAnswer = validateAnswer(player, result.answer(), tag, answerIndex, names);
    if (cleanAnswer == null
        || (picked != null
            && !validator.acceptsPick(
                player,
                picked,
                tag,
                answerIndex,
                dispatchModes.containsKey(player.getUniqueId())))) {
      plugin.getPluginLogger().debug("Validation failed for " + player.getName());
      reshowAfterRejectedAnswer(player, tag);
      return;
    }

    // Before the break condition, which may ask about the player just picked.
    recordPick(player, tag, picked, answerIndex);
    if (checkBreakIf(player, tag, List.of(cleanAnswer))) {
      return;
    }

    recordItemSelection(player, screen, answerIndex);
    var submitted = engine.submit(player, cleanAnswer);
    handleSubmitted(player, submitted, expectedIncarnation, expectedGeneration);
  }

  /**
   * Whether the player is leaving the server. Paper marks the player disconnected, then closes
   * their open inventory (which inventory-backed screens report as a cancel), and only then fires
   * {@link org.bukkit.event.player.PlayerQuitEvent}.
   */
  private static boolean isDisconnecting(Player player) {
    try {
      return player.isOnline() && !player.isConnected();
    } catch (RuntimeException e) {
      // Implementations without isConnected() keep treating the result as a normal one.
      return false;
    }
  }

  /** Discards a leaving player's session the way the quit handler does: no on-cancel actions. */
  private void discardDisconnecting(Player player) {
    plugin
        .getPluginLogger()
        .debug("Discarding the prompt of disconnecting player " + player.getName());
    teardown(
        player,
        CancelReason.MANUAL,
        false,
        false,
        dev.cyr1en.promptpaper.engine.CancellationMode.DISCARD_ONLY);
  }

  public static ConfirmationPromptScreen unwrapConfirmationScreen(InputScreen screen) {
    return ScreenResultRouter.unwrap(screen) instanceof ConfirmationPromptScreen confirmation
        ? confirmation
        : null;
  }

  private void handleSubmitted(
      Player player,
      java.util.Optional<dev.cyr1en.promptcore.SessionResult> submitted,
      long expectedIncarnation,
      long expectedGeneration) {
    var uuid = player.getUniqueId();
    lifecycle.clearRetries(uuid);
    if (submitted.isPresent()) {
      var sessionResult = submitted.get();
      if (plugin.getNonceRegistry() != null) {
        plugin.getNonceRegistry().invalidatePlayer(uuid);
      }
      if (plugin.getRateLimiter() != null) {
        plugin.getRateLimiter().reset(uuid);
      }

      plugin.getPluginLogger().debug("Session complete for " + player.getName());
      var dispatchSnapshot = takeDispatchContextSnapshot(uuid);
      var artifactsOpt =
          engine.takeInceptionArtifacts(uuid, expectedIncarnation, expectedGeneration);
      if (artifactsOpt.isEmpty()) {
        var safeName =
            player.getName() != null
                ? C0_CONTROLS.matcher(player.getName()).replaceAll("")
                : "unknown";
        if (safeName.length() > 64) safeName = safeName.substring(0, 64);
        plugin
            .getPluginLogger()
            .err(
                "Missing or mismatched inception artifacts for session completion of "
                    + safeName
                    + " (expected inc="
                    + expectedIncarnation
                    + ", gen="
                    + expectedGeneration
                    + "); failing closed");
        if (plugin.getConfigLoader() != null && plugin.getConfigLoader().getI18n() != null) {
          try {
            player.sendMessage(
                plugin
                    .getConfigLoader()
                    .getI18n()
                    .get(
                        "prompt.error.command_failed",
                        player,
                        Placeholder.of("message", "the prompt session state was lost")));
          } catch (Throwable ignored) {
          }
        }
        itemSelections.remove(uuid);
        playerPicks.remove(uuid);
        return;
      }

      var artifacts = artifactsOpt.get();
      var picks = takePicks(uuid, artifacts.incarnation());
      var completion =
          InputCompletion.of(
                  uuid,
                  artifacts.incarnation(),
                  artifacts.generation(),
                  sessionResult,
                  artifacts.planDefinition(),
                  artifacts.presetSnapshot(),
                  dispatchSnapshot,
                  artifacts.originalPostCommands())
              .withItemSelections(takeItemSelections(uuid, artifacts.incarnation()))
              .withPickedPlayers(picks.byAnswerIndex())
              .withFollowed(picks.followed())
              .withOrigin(artifacts.origin());

      executionCoordinator.coordinate(player, completion, sessionResult);
    } else {
      if (plugin.getNonceRegistry() != null) {
        var session = engine.getSession(player).orElse(null);
        if (session != null) {
          int prevIndex = session.currentIndex() - 1;
          if (prevIndex >= 0) {
            plugin.getNonceRegistry().invalidatePrompt(uuid, session.incarnation(), prevIndex);
          }
        }
      }
      plugin.getPluginLogger().debug("Answers accepted, showing next prompt");
      showNextPrompt(player);
    }
  }

  /**
   * Whether the screen is one of CommandPrompter's own dialogs: the dialog prompt screen, or a
   * confirmation whose dialog view is shown (or, before it opens, comes first in its fallback
   * chain). A custom provider's screen never counts: its callbacks are not ours.
   */
  private static boolean showsBuiltInDialog(InputScreen screen) {
    if (screen instanceof TitleWrapperScreen wrapper) {
      screen = wrapper.delegate();
    }
    if (screen instanceof DialogScreen) return true;
    if (screen instanceof ConfirmationPromptScreen confirmation) {
      var view =
          confirmation
              .activeView()
              .orElseGet(
                  () ->
                      confirmation.fallbackChain().isEmpty()
                          ? null
                          : confirmation.fallbackChain().getFirst());
      return view instanceof dev.cyr1en.promptpaper.screen.confirmation.ConfirmationDialogView;
    }
    return false;
  }

  private void reshowAfterRejectedAnswer(Player player, PromptTag tag) {
    var uuid = player.getUniqueId();
    if (lifecycle.retry(player, () -> showPrompt(player, tag), () -> discardState(uuid))) return;
    plugin
        .getPluginLogger()
        .warn(
            "Cancelling the prompt for "
                + player.getName()
                + ": its screen returned "
                + MAX_CONSECUTIVE_REJECTED_ANSWERS
                + " rejected answers in a row");
    teardown(player, CancelReason.ERROR, true, true);
  }

  /** The session's captured preset definition, or the live one when the capture lacks it. */
  private PromptDefinition presetDefinition(Player player, PromptTag tag) {
    var id = tag.displayText();
    var captured =
        engine
            .getInceptionArtifacts(player.getUniqueId())
            .flatMap(artifacts -> artifacts.presetSnapshot().getPrompt(id));
    if (captured.isPresent()) return captured.get();
    var registry = plugin.getPresetRegistry();
    return registry != null ? registry.getPrompt(id).orElse(null) : null;
  }

  /** Validates all answer-bearing dialog rows before submitting the batch. */
  private void handleBatchResult(
      Player player,
      PromptSession session,
      PromptTag tag,
      String rawPayload,
      int expected,
      long expectedIncarnation,
      long expectedGeneration) {
    var rawAnswers = decodeAnswers(rawPayload, expected);
    var fields =
        new DialogFieldValidation(tag, tag.isPreset() ? presetDefinition(player, tag) : null);
    if (rawAnswers == null || !fields.acceptsCount(expected)) {
      plugin.getPluginLogger().warn("Malformed dialog payload for " + player.getName());
      reshowAfterRejectedAnswer(player, tag);
      return;
    }
    var origin = engine.originOf(player);
    var toLookUp = new HashSet<String>();
    for (int i = 0; i < rawAnswers.size(); i++) {
      validator
          .nameToLookUp(player, rawAnswers.get(i), tag, fields.alias(i), origin)
          .ifPresent(toLookUp::add);
    }
    lookUpNames(
        player,
        session,
        tag,
        false,
        toLookUp,
        names ->
            submitBatch(
                player, tag, rawAnswers, fields, names, expectedIncarnation, expectedGeneration));
  }

  private void submitBatch(
      Player player,
      PromptTag tag,
      List<String> rawAnswers,
      DialogFieldValidation fields,
      NetworkNames names,
      long expectedIncarnation,
      long expectedGeneration) {
    var answers = new ArrayList<String>(rawAnswers.size());
    int firstIndex = nextAnswerIndex(player);
    for (var rawAnswer : rawAnswers) {
      var answer = validateAnswer(player, rawAnswer, tag, firstIndex + answers.size(), names);
      if (!fields.validate(plugin, player, answers.size(), answer, names)) {
        reshowAfterRejectedAnswer(player, tag);
        return;
      }
      answers.add(answer);
    }
    if (checkBreakIf(player, tag, answers)) return;

    var submitted = engine.submitAnswers(player, answers, answers.size());
    handleSubmitted(player, submitted, expectedIncarnation, expectedGeneration);
  }

  private boolean checkBreakIf(Player player, PromptTag tag, List<String> candidateAnswers) {
    var reason = validator.breakReason(player, tag, candidateAnswers, currentPicks(player));
    reason.ifPresent(cancel -> teardown(player, cancel, false, true));
    return reason.isPresent();
  }

  /**
   * Returns the tags whose answers are actually submitted for a prompt.
   *
   * <p>For compound tags this is the sub-tag list filtered to answer-bearing kinds (everything
   * except {@link DialogInputKind#TITLE} and {@link DialogInputKind#BODY} — layout rows never
   * validate or enter answer history). Non-compound tags (including JSON preset references) yield
   * the tag itself, so validation falls back to the block-level constraints exactly as before.
   */
  public static List<PromptTag> answerBearingTags(PromptTag tag) {
    return ScreenResultRouter.answerBearingTags(tag);
  }

  /**
   * Decodes a compound payload via {@link AnswerEncoding#decode}. Returns null if the payload is
   * malformed.
   */
  static List<String> decodeAnswers(String payload, int expected) {
    return AnswerEncoding.decode(payload, expected);
  }

  /**
   * Keeps the verified snapshot of a slot-format item answer from the player's own inventory, so
   * the command can check the slot still holds that item right before it runs.
   */
  private void recordItemSelection(Player player, InputScreen screen, int answerIndex) {
    var inner = screen instanceof TitleWrapperScreen wrapper ? wrapper.delegate() : screen;
    if (!(inner instanceof dev.cyr1en.promptpaper.screen.item.ItemPromptScreen itemScreen)) return;
    var snapshot = itemScreen.selectedSlotSnapshot();
    var session = engine.getSession(player).orElse(null);
    if (snapshot == null || session == null) return;
    itemSelections.compute(
        player.getUniqueId(),
        (uuid, existing) -> {
          var selections =
              existing != null && existing.incarnation() == session.incarnation()
                  ? new java.util.HashMap<>(existing.byAnswerIndex())
                  : new java.util.HashMap<Integer, ItemSnapshot>();
          selections.put(answerIndex, snapshot);
          return new ItemSelections(session.incarnation(), Map.copyOf(selections));
        });
  }

  /** The recorded item selections of the session with this incarnation, removing them. */
  private Map<Integer, ItemSnapshot> takeItemSelections(UUID uuid, long incarnation) {
    var selections = itemSelections.remove(uuid);
    return selections != null && selections.incarnation() == incarnation
        ? selections.byAnswerIndex()
        : Map.of();
  }

  /** Who was picked in PlayerUI, or null if this screen is another one or gave a typed answer. */
  private static PickedPlayer pickedIn(InputScreen screen) {
    return ScreenResultRouter.unwrap(screen) instanceof PicksPlayer picker ? picker.picked() : null;
  }

  /** Keeps who was picked in PlayerUI, because the answer is only a name. */
  private void recordPick(Player player, PromptTag tag, PickedPlayer picked, int answerIndex) {
    var session = engine.getSession(player).orElse(null);
    if (picked == null || session == null) return;
    playerPicks.compute(
        player.getUniqueId(),
        (uuid, existing) -> {
          var earlier =
              existing != null && existing.incarnation() == session.incarnation()
                  ? existing
                  : new PlayerPicks(session.incarnation(), Map.of(), null);
          var picks = new java.util.HashMap<>(earlier.byAnswerIndex());
          picks.put(answerIndex, picked);
          return new PlayerPicks(
              session.incarnation(),
              Map.copyOf(picks),
              tag.follows() ? picked : earlier.followed());
        });
  }

  /** The players picked so far in the player's session. */
  private Map<Integer, PickedPlayer> currentPicks(Player player) {
    var picks = playerPicks.get(player.getUniqueId());
    return picks != null
            && engine
                .getSession(player)
                .filter(session -> session.incarnation() == picks.incarnation())
                .isPresent()
        ? picks.byAnswerIndex()
        : Map.of();
  }

  /** The players picked in the session with this incarnation, removing them. */
  private PlayerPicks takePicks(UUID uuid, long incarnation) {
    var picks = playerPicks.remove(uuid);
    return picks != null && picks.incarnation() == incarnation
        ? picks
        : new PlayerPicks(incarnation, Map.of(), null);
  }

  /** The index the session's next answer gets, as {@code {N}} in a template refers to it. */
  private int nextAnswerIndex(Player player) {
    return engine.getSession(player).map(session -> session.answers().size()).orElse(0);
  }

  /**
   * Returns the normalized answer when valid, or null when rejected.
   *
   * @param answerIndex the index this answer gets in the session's answers
   */
  private String validateAnswer(
      Player player, String rawAnswer, PromptTag tag, int answerIndex, NetworkNames names) {
    return validator.validate(
        player,
        rawAnswer,
        tag,
        answerIndex,
        dispatchModes.containsKey(player.getUniqueId()),
        names);
  }

  /** Whether the player is in a prompt: one is open, or the names in its answer are checked. */
  public boolean hasActiveScreen(Player player) {
    return getActiveScreenHandle(player.getUniqueId()) != null || nameCheck(player) != null;
  }

  /** The check that the player's session waits for, otherwise {@code null}. */
  private NameCheck nameCheck(Player player) {
    var check = nameChecks.get(player.getUniqueId());
    return check != null && isCurrent(player, check.session()) ? check : null;
  }

  public InputScreen getActiveScreen(Player player) {
    var handle = getActiveScreenHandle(player.getUniqueId());
    return handle != null ? handle.screen() : null;
  }

  /** The player's active screen when it takes input from server events, otherwise {@code null}. */
  public PromptInputReceiver getInputReceiver(Player player) {
    return ScreenResultRouter.unwrap(getActiveScreen(player))
            instanceof PromptInputReceiver receiver
        ? receiver
        : null;
  }

  /**
   * Whether chat from this player belongs to a prompt and must stay private. While the names in an
   * answer from chat are checked, {@link #handleChatInput} drops what the player types.
   */
  public boolean hasChatScreen(Player player) {
    if (chatScreen(getActiveScreen(player)) != null) return true;
    var check = nameCheck(player);
    return check != null && check.inChat();
  }

  private static ChatPromptScreen chatScreen(InputScreen screen) {
    // A chat screen that is not open yet (a title wrapper still showing its title) does not take
    // chat, so the player's messages reach chat normally until the prompt appears.
    return withoutWrappers(screen) instanceof ChatPromptScreen chatScreen && chatScreen.isOpen()
        ? chatScreen
        : null;
  }

  private static InputScreen withoutWrappers(InputScreen screen) {
    if (screen instanceof TitleWrapperScreen wrapper) {
      screen = wrapper.delegate();
    }
    return screen instanceof AbstractWrapperPromptScreen wrapper ? wrapper.wrapped : screen;
  }

  /** Cancels the active screen, timeout, and session for the player. */
  public void cancelAll(Player player) {
    cancelAll(player, dev.cyr1en.promptpaper.engine.CancellationMode.USER_ACTIONS, false);
  }

  /**
   * Cancels the active screen, timeout, and session for the player, optionally notifying players
   * whose active prompt was cancelled.
   */
  public void cancelAll(Player player, boolean notifyCancelled) {
    cancelAll(player, dev.cyr1en.promptpaper.engine.CancellationMode.USER_ACTIONS, notifyCancelled);
  }

  /**
   * Cancels the active screen, timeout, and session for the player with the specified cancellation
   * mode.
   */
  public void cancelAll(Player player, dev.cyr1en.promptpaper.engine.CancellationMode mode) {
    cancelAll(player, mode, false);
  }

  /**
   * Cancels the active screen, timeout, and session for the player with the specified cancellation
   * mode and notification flag.
   */
  public void cancelAll(
      Player player, dev.cyr1en.promptpaper.engine.CancellationMode mode, boolean notifyCancelled) {
    var hadActiveSession = engine.hasActiveSession(player);
    teardown(player, CancelReason.MANUAL, true, notifyCancelled && hadActiveSession, mode);
    plugin
        .getPluginLogger()
        .debug("Cancelled all for " + player.getName() + " (mode=" + mode + ")");
  }

  /** Clears state after a player scheduler retires without invoking player APIs. */
  public void discardState(UUID uuid) {
    if (uuid != null) discardState(uuid, lifecycle.unlink(uuid));
  }

  private void discardAttempt(SessionVerificationSnapshot snapshot) {
    var screen = lifecycle.take(snapshot);
    if (screen != null) discardState(snapshot.playerUuid(), screen);
  }

  void discardAttempt(ActiveScreenHandle handle) {
    var screen = lifecycle.take(handle);
    if (screen != null) discardState(handle.playerUuid(), screen);
  }

  private void discardState(UUID uuid, InputScreen screen) {
    cancelTimeout(uuid);
    ScreenLifecycle.invalidate(screen, true);
    takeDispatchContext(uuid);
    releaseDerivedResources(uuid);
    engine.discard(uuid);
  }

  private InputScreen unlinkAndInvalidateScreen(UUID uuid, boolean detachCustomProvider) {
    cancelTimeout(uuid);
    var screen = lifecycle.unlink(uuid);
    ScreenLifecycle.invalidate(screen, detachCustomProvider);
    return screen;
  }

  private void releaseDerivedResources(UUID uuid) {
    lifecycle.clearRetries(uuid);
    itemSelections.remove(uuid);
    playerPicks.remove(uuid);
    timeoutWarnings.cancel(uuid);
    if (plugin.getNonceRegistry() != null) {
      plugin.getNonceRegistry().invalidatePlayer(uuid);
    }
    if (plugin.getRateLimiter() != null) {
      plugin.getRateLimiter().reset(uuid);
    }
    if (executionCoordinator != null) {
      executionCoordinator.cancel(uuid);
    }
  }

  /**
   * Performs bulk teardown of all active custom screen sessions during host CommandPrompter
   * shutdown. Detaches all registrations, cancels sessions, detaches adapter delegates, discards
   * state, and attempts direct platform inventory closure without calling any custom provider
   * delegate methods.
   */
  public void bulkTeardownCustomScreens() {
    if (engine != null
        && engine.getScreenKeyResolver() != null
        && engine.getScreenKeyResolver().customRegistry() != null) {
      engine.getScreenKeyResolver().customRegistry().unregisterAllAndGet();
    }

    var teardown = new CustomScreenTeardown(this, playerExecutorFactory);
    customScreens(id -> true).forEach(teardown::schedule);
  }

  List<ActiveScreenHandle> customScreens(LongPredicate providers) {
    return lifecycle.customScreens(providers);
  }

  /**
   * Tears down any remaining built-in active screens across online players during host shutdown.
   *
   * <p>Paper's main thread and Folia's normal shutdown thread own the players, so the executor
   * closes their screens inline before listeners are unregistered. When only this plugin is
   * disabled on a running Folia server, a foreign region may reject new work. In that case we can
   * discard state but cannot safely close its inventory. See docs/paper-smoke.md.
   */
  public void teardownBuiltInScreens() {
    for (var player : Bukkit.getOnlinePlayers()) {
      var handle = lifecycle.active(player.getUniqueId());
      if (handle == null || handle.isCustom()) continue;
      try {
        playerExecutorFactory
            .apply(player)
            .execute(
                () -> {
                  if (lifecycle.active(handle.playerUuid()) == handle) {
                    cancelAll(
                        player, dev.cyr1en.promptpaper.engine.CancellationMode.DISCARD_ONLY, false);
                  }
                },
                () -> discardAttempt(handle));
      } catch (Throwable t) {
        discardAttempt(handle);
      }
    }
  }

  /**
   * Gracefully tears down a custom screen session when its provider plugin is disabled.
   *
   * <p>Enforces cancel-before-close ordering, detaches adapter delegate references, directly closes
   * player platform UI, and never invokes provider delegate methods.
   *
   * @param player the target player
   * @param activeHandle the active screen handle belonging to the disabled provider
   */
  public void teardownCustomProvider(Player player, ActiveScreenHandle activeHandle) {
    var uuid = player.getUniqueId();
    if (activeHandle == null
        || !uuid.equals(activeHandle.playerUuid())
        || !teardownInProgress.add(uuid)) return;
    try {
      var screen = lifecycle.take(activeHandle);
      if (screen == null) return;
      cancelTimeout(uuid);
      ScreenLifecycle.invalidate(screen, true);
      var dispatchContext = takeDispatchContext(uuid);
      releaseDerivedResources(uuid);
      engine.cancel(
          player,
          CancelReason.MANUAL,
          dispatchContext,
          dev.cyr1en.promptpaper.engine.CancellationMode.DISCARD_ONLY);
      if (plugin.getConfigLoader() != null
          && plugin.getConfigLoader().getConfig() != null
          && plugin.getConfigLoader().getConfig().showCancelled()) {
        player.sendMessage(plugin.getConfigLoader().getI18n().get("prompt.cancelled", player));
      }
      try {
        player.closeInventory();
      } catch (Throwable ignored) {
      }
    } finally {
      teardownInProgress.remove(uuid);
    }
  }

  private void teardown(
      Player player, CancelReason reason, boolean closeScreen, boolean notifyCancelled) {
    teardown(
        player,
        reason,
        closeScreen,
        notifyCancelled,
        dev.cyr1en.promptpaper.engine.CancellationMode.USER_ACTIONS);
  }

  private void teardown(
      Player player,
      CancelReason reason,
      boolean closeScreen,
      boolean notifyCancelled,
      dev.cyr1en.promptpaper.engine.CancellationMode mode) {
    var uuid = player.getUniqueId();
    if (!teardownInProgress.add(uuid)) return;
    try {
      var screen = unlinkAndInvalidateScreen(uuid, false);
      var dispatchContext = takeDispatchContext(uuid);
      var picks = currentPicks(player);
      releaseDerivedResources(uuid);
      // Close before the on-cancel actions run: one of them may open a menu or dialog, which the
      // prompt screen's close would dismiss. The attempt is already unlinked, so a result that
      // close() delivers is discarded as stale.
      if (closeScreen && screen != null) {
        try {
          screen.close();
        } catch (Exception e) {
          plugin
              .getPluginLogger()
              .debug("Unable to close screen for " + uuid + ": " + e.getMessage());
        }
      }
      engine.cancel(player, reason, dispatchContext, mode, picks);
      if (notifyCancelled
          && plugin.getConfigLoader() != null
          && plugin.getConfigLoader().getConfig() != null
          && plugin.getConfigLoader().getConfig().showCancelled()) {
        player.sendMessage(plugin.getConfigLoader().getI18n().get("prompt.cancelled", player));
      }
    } finally {
      teardownInProgress.remove(uuid);
    }
  }

  private PromptEngine.DispatchContext takeDispatchContext(UUID uuid) {
    var mode = dispatchModes.remove(uuid);
    var key = attachmentKeys.remove(uuid);
    if (mode == DispatchMode.CONSOLE) {
      return new PromptEngine.DispatchContext(
          dev.cyr1en.promptpaper.preset.ExecuteAs.CONSOLE, null, false);
    }
    if (mode == DispatchMode.ATTACHMENT) {
      var permissionSnapshot = capturePermissionSnapshot(key);
      return new PromptEngine.DispatchContext(
          dev.cyr1en.promptpaper.preset.ExecuteAs.PLAYER, key, true, permissionSnapshot);
    }
    return PromptEngine.DispatchContext.player();
  }

  private DispatchContextSnapshot takeDispatchContextSnapshot(UUID uuid) {
    var mode = dispatchModes.remove(uuid);
    var key = attachmentKeys.remove(uuid);
    if (mode == DispatchMode.CONSOLE) {
      return DispatchContextSnapshot.console();
    }
    if (mode == DispatchMode.ATTACHMENT) {
      var permissionSnapshot = capturePermissionSnapshot(key);
      return new DispatchContextSnapshot(
          dev.cyr1en.promptpaper.preset.ExecuteAs.PLAYER, key, true, permissionSnapshot);
    }
    return DispatchContextSnapshot.player();
  }

  /** Captures the exact attachment list at the session completion/cancellation boundary. */
  private List<String> capturePermissionSnapshot(String permissionKey) {
    if (permissionKey == null || permissionKey.isBlank()) return List.of();
    try {
      var config = plugin.getConfigLoader().getConfig();
      var permissions = config == null ? null : config.getPermissionAttachment(permissionKey);
      if (permissions == null || permissions.length == 0) return List.of();
      return List.copyOf(java.util.Arrays.asList(permissions));
    } catch (Exception e) {
      plugin
          .getPluginLogger()
          .debug(
              "Unable to capture permission attachment key "
                  + permissionKey
                  + ": "
                  + e.getMessage());
      return List.of();
    }
  }

  /**
   * Schedules a timeout that auto-cancels the session if the player does not respond within the
   * configured duration.
   */
  private void scheduleTimeout(
      Player player,
      int timeoutSecs,
      SessionVerificationSnapshot snapshot,
      java.util.function.BooleanSupplier stillApplies) {
    if (!verifyAttempt(player, snapshot)) return;
    cancelTimeout(player);
    if (timeoutSecs <= 0) return;
    plugin
        .getPluginLogger()
        .debug("Scheduling timeout for " + player.getName() + " in " + timeoutSecs + "s");
    timeouts.schedule(
        player,
        timeoutSecs,
        () -> {
          if (!verifyAttempt(player, snapshot) || !stillApplies.getAsBoolean()) return;
          plugin.getPluginLogger().debug("Timeout triggered for " + player.getName());
          teardown(player, CancelReason.TIMEOUT, true, false);
          if (plugin.getConfigLoader().getConfig().showCancelled()) {
            player.sendMessage(plugin.getConfigLoader().getI18n().get("prompt.timed_out", player));
          }
        },
        () -> discardAttempt(snapshot));
  }

  private void cancelTimeout(Player player) {
    timeoutWarnings.cancel(player.getUniqueId());
    cancelTimeout(player.getUniqueId());
  }

  private void cancelTimeout(UUID uuid) {
    timeouts.cancel(uuid);
  }
}

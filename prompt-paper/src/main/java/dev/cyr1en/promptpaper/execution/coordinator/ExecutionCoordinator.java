package dev.cyr1en.promptpaper.execution.coordinator;

import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.SessionResult;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptcore.logic.transform.MathMode;
import dev.cyr1en.promptcore.logic.transform.TemplateBindings;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptcore.plan.ExecutionPlanDefinition;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchError;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchErrorKind;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchMode;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchOutcome;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchSanitizer;
import dev.cyr1en.promptpaper.execution.dispatch.ImmediateActionDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.ImmediateActionRequest;
import dev.cyr1en.promptpaper.execution.dispatch.PermissionAttachmentContext;
import dev.cyr1en.promptpaper.execution.dispatch.PrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PrimaryDispatchRequest;
import dev.cyr1en.promptpaper.execution.postaction.ConsoleAnswerRule;
import dev.cyr1en.promptpaper.execution.postaction.PostActionRunner;
import dev.cyr1en.promptpaper.execution.postaction.PostActionScheduler;
import dev.cyr1en.promptpaper.execution.postaction.RunOnOrders;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateBindings;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateErrorCode;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateResult;
import dev.cyr1en.promptpaper.execution.postaction.template.PapiReferenceResolver;
import dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionId;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionPlanInstance;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionStage;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.execution.runtime.SessionAnswers;
import dev.cyr1en.promptpaper.item.snapshot.ItemSelectionVerifier;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.ExecutionPolicy;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.entity.Player;

/**
 * Coordinates the execution lifecycle of command prompt plans after input completion.
 *
 * <ul>
 *   <li>Enforces single active execution per initiator via {@link ExecutionRegistry}.
 *   <li>Evaluates pre-dispatch approval gates sequentially in {@link
 *       ExecutionStage#PRE_DISPATCH_GATES} via {@link PreDispatchGateHandler}.
 *   <li>Upon gate approval, transitions to {@link ExecutionStage#PRIMARY_DISPATCH}, claims primary
 *       execution, and dispatches primary command.
 *   <li>Upon gate denial/timeout/disconnect, aborts primary command, dispatches optional immediate
 *       on-deny action, and runs lifecycle CANCEL post-actions. A gate error also runs the CANCEL
 *       post-actions, without the on-deny action, and ends in {@link ExecutionStage#ERROR}.
 *   <li>Runs post-actions sequentially via {@link PostActionRunner} in {@link
 *       ExecutionStage#POST_ACTIONS}, remaining active until runner completion before transitioning
 *       to terminal {@link ExecutionStage#COMPLETED} (or {@link ExecutionStage#ERROR} / {@link
 *       ExecutionStage#CANCELLED}).
 *   <li>Coordinates standalone input cancellation plans through {@link
 *       #coordinateCancellation(Player, InputCompletion)}.
 *   <li>All dispatcher and gate callbacks re-enter initiator {@link PlayerExecutor}, verify exact
 *       identity/stage/registry state.
 * </ul>
 */
public class ExecutionCoordinator {

  private static final Pattern C0_CONTROLS = Pattern.compile("[\\u0000-\\u001F\\u007F]");
  private static final int MAX_DETAIL_LENGTH = 256;
  private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

  private final CommandPrompter plugin;
  private final PromptEngine engine;
  private final ExecutionRegistry registry;
  private final PrimaryCommandDispatcher primaryDispatcher;
  private final ImmediateActionDispatcher immediateActionDispatcher;
  private final PreDispatchGateHandler preDispatchGateHandler;
  private final PostActionScheduler postActionScheduler;
  private final Function<Player, PapiReferenceResolver> papiResolverFactory;
  private final Function<Player, PlayerExecutor> playerExecutorFactory;
  private final Predicate<Player> ownsPlayer;
  private final RunOnOrders runOnOrders;

  public ExecutionCoordinator(
      CommandPrompter plugin,
      PromptEngine engine,
      ExecutionRegistry registry,
      PrimaryCommandDispatcher primaryDispatcher,
      ImmediateActionDispatcher immediateActionDispatcher) {
    this(
        plugin,
        engine,
        registry,
        primaryDispatcher,
        immediateActionDispatcher,
        null,
        null,
        null,
        null);
  }

  public ExecutionCoordinator(
      CommandPrompter plugin,
      PromptEngine engine,
      ExecutionRegistry registry,
      PrimaryCommandDispatcher primaryDispatcher,
      ImmediateActionDispatcher immediateActionDispatcher,
      PreDispatchGateHandler preDispatchGateHandler) {
    this(
        plugin,
        engine,
        registry,
        primaryDispatcher,
        immediateActionDispatcher,
        preDispatchGateHandler,
        null,
        null,
        null);
  }

  public ExecutionCoordinator(
      CommandPrompter plugin,
      PromptEngine engine,
      ExecutionRegistry registry,
      PrimaryCommandDispatcher primaryDispatcher,
      ImmediateActionDispatcher immediateActionDispatcher,
      Function<Player, PlayerExecutor> playerExecutorFactory) {
    this(
        plugin,
        engine,
        registry,
        primaryDispatcher,
        immediateActionDispatcher,
        null,
        null,
        null,
        playerExecutorFactory);
  }

  public ExecutionCoordinator(
      CommandPrompter plugin,
      PromptEngine engine,
      ExecutionRegistry registry,
      PrimaryCommandDispatcher primaryDispatcher,
      ImmediateActionDispatcher immediateActionDispatcher,
      PreDispatchGateHandler preDispatchGateHandler,
      Function<Player, PlayerExecutor> playerExecutorFactory) {
    this(
        plugin,
        engine,
        registry,
        primaryDispatcher,
        immediateActionDispatcher,
        preDispatchGateHandler,
        null,
        null,
        playerExecutorFactory);
  }

  public ExecutionCoordinator(
      CommandPrompter plugin,
      PromptEngine engine,
      ExecutionRegistry registry,
      PrimaryCommandDispatcher primaryDispatcher,
      ImmediateActionDispatcher immediateActionDispatcher,
      PreDispatchGateHandler preDispatchGateHandler,
      PostActionScheduler postActionScheduler,
      Function<Player, PapiReferenceResolver> papiResolverFactory,
      Function<Player, PlayerExecutor> playerExecutorFactory) {
    this(
        plugin,
        engine,
        registry,
        primaryDispatcher,
        immediateActionDispatcher,
        preDispatchGateHandler,
        postActionScheduler,
        papiResolverFactory,
        playerExecutorFactory,
        null);
  }

  /**
   * @param ownsPlayer whether the calling thread may read the given player's inventory; {@code
   *     null} asks Paper ({@link PlayerExecutor#isCurrentThreadOwningPlayer}). Tests pass their
   *     own, because MockBukkit cannot answer that question.
   */
  public ExecutionCoordinator(
      CommandPrompter plugin,
      PromptEngine engine,
      ExecutionRegistry registry,
      PrimaryCommandDispatcher primaryDispatcher,
      ImmediateActionDispatcher immediateActionDispatcher,
      PreDispatchGateHandler preDispatchGateHandler,
      PostActionScheduler postActionScheduler,
      Function<Player, PapiReferenceResolver> papiResolverFactory,
      Function<Player, PlayerExecutor> playerExecutorFactory,
      Predicate<Player> ownsPlayer) {
    this.plugin = plugin;
    this.engine = engine;
    this.registry = Objects.requireNonNull(registry, "registry must not be null");
    this.primaryDispatcher =
        Objects.requireNonNull(primaryDispatcher, "primaryDispatcher must not be null");
    this.immediateActionDispatcher =
        Objects.requireNonNull(
            immediateActionDispatcher, "immediateActionDispatcher must not be null");
    this.preDispatchGateHandler = preDispatchGateHandler;
    this.postActionScheduler =
        postActionScheduler != null
            ? postActionScheduler
            : (plugin != null ? PostActionScheduler.forPlugin(plugin) : (p, t, r, d) -> () -> {});
    this.papiResolverFactory =
        papiResolverFactory != null ? papiResolverFactory : p -> defaultPapiResolver(plugin, p);
    this.playerExecutorFactory =
        playerExecutorFactory != null
            ? playerExecutorFactory
            : p -> PlayerExecutor.forPlayer(plugin, p);
    this.ownsPlayer = ownsPlayer != null ? ownsPlayer : PlayerExecutor::isCurrentThreadOwningPlayer;
    this.runOnOrders = new RunOnOrders(plugin);
  }

  /** Returns the underlying execution registry. */
  public ExecutionRegistry getRegistry() {
    return registry;
  }

  /** Returns the primary command dispatcher. */
  public PrimaryCommandDispatcher getPrimaryDispatcher() {
    return primaryDispatcher;
  }

  /** Returns the immediate action dispatcher used for denial actions and post-actions. */
  public ImmediateActionDispatcher getImmediateActionDispatcher() {
    return immediateActionDispatcher;
  }

  /** Returns the pre-dispatch gate handler. */
  public PreDispatchGateHandler getPreDispatchGateHandler() {
    return preDispatchGateHandler;
  }

  /** Returns the post-action scheduler. */
  public PostActionScheduler getPostActionScheduler() {
    return postActionScheduler;
  }

  /** Returns the PAPI resolver factory. */
  public Function<Player, PapiReferenceResolver> getPapiResolverFactory() {
    return papiResolverFactory;
  }

  /**
   * Sanitizes detail messages by stripping C0 control characters, capping length, and escaping
   * MiniMessage tags so it remains literal text in a message sent to a player. Log text is already
   * literal; it uses {@link DispatchSanitizer#sanitizeDetail} instead.
   *
   * @param raw the raw detail message
   * @return sanitized, bounded, escaped message
   */
  public static String sanitizeDetail(String raw) {
    if (raw == null || raw.isBlank()) {
      return "unknown error";
    }
    String cleaned = C0_CONTROLS.matcher(raw).replaceAll("").strip();
    if (cleaned.length() > MAX_DETAIL_LENGTH) {
      cleaned = cleaned.substring(0, MAX_DETAIL_LENGTH);
    }
    if (cleaned.isBlank()) {
      return "unknown error";
    }
    return MINI_MESSAGE.escapeTags(cleaned);
  }

  /**
   * Default PAPI reference resolver adapter using the plugin's {@code PlaceholderService}.
   *
   * @param plugin CommandPrompter plugin instance
   * @param player context player
   * @return a PapiReferenceResolver
   */
  public static PapiReferenceResolver defaultPapiResolver(CommandPrompter plugin, Player player) {
    if (plugin == null || plugin.hooks() == null || player == null) {
      return PapiReferenceResolver.empty();
    }
    var placeholders = plugin.hooks().placeholders();
    if (!placeholders.isAvailable()) {
      return PapiReferenceResolver.empty();
    }
    return token -> placeholders.resolveToken(player, token);
  }

  /**
   * Coordinates the execution of an input completion plan.
   *
   * @param player initiator player
   * @param completion immutable input completion snapshot
   * @return optional containing the active execution instance, or empty if rejected
   */
  public Optional<ExecutionPlanInstance> coordinate(Player player, InputCompletion completion) {
    return coordinate(player, completion, null);
  }

  /**
   * Coordinates the execution of an input completion plan with backward-compatible sessionResult.
   *
   * @param player initiator player
   * @param completion immutable input completion snapshot
   * @param sessionResult optional raw session result for backward compatibility
   * @return optional containing the active execution instance, or empty if rejected
   */
  public Optional<ExecutionPlanInstance> coordinate(
      Player player, InputCompletion completion, SessionResult sessionResult) {
    Objects.requireNonNull(player, "player must not be null");
    Objects.requireNonNull(completion, "completion must not be null");

    if (plugin != null && !plugin.isPluginActive()) {
      return Optional.empty();
    }
    // The session is already consumed here, so tell the player why nothing ran.
    if (plugin != null
        && plugin.getEngine() != null
        && plugin.getEngine().rejectIfReloading(player)) {
      return Optional.empty();
    }

    Optional<String> unauthorizedPreset = findUnauthorizedConsolePreset(player, completion);
    if (unauthorizedPreset.isPresent()) {
      // Checked before anything runs, so the command is not left half done when the dispatcher
      // later refuses the console post-command.
      reportCommandFailure(
          player,
          null,
          player.getUniqueId(),
          "unauthorized console action in preset post-command '" + unauthorizedPreset.get() + "'");
      return Optional.empty();
    }

    List<PreDispatchGateSpec> gates =
        completion
            .getCompiledPlan()
            .map(ExecutionPlanDefinition::preDispatchGates)
            .orElse(List.of());

    ExecutionId executionId = ExecutionId.create();
    ExecutionStage initialStage =
        gates.isEmpty() ? ExecutionStage.PRIMARY_DISPATCH : ExecutionStage.PRE_DISPATCH_GATES;
    ExecutionPlanInstance instance =
        new ExecutionPlanInstance(executionId, completion, initialStage);

    ExecutionRegistry.RegistrationResult regResult = registry.register(instance);
    if (!(regResult instanceof ExecutionRegistry.RegistrationResult.Success)) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .warn(
                "Rejected execution registration for initiator "
                    + player.getUniqueId()
                    + " (result: "
                    + regResult.getClass().getSimpleName()
                    + ")");
      }
      instance.tryTransitionTo(ExecutionStage.ERROR);
      reportCommandFailure(
          player,
          executionId,
          player.getUniqueId(),
          "execution registration rejected: active execution already in progress");
      return Optional.empty();
    }

    PlayerExecutor initiatorExecutor;
    try {
      initiatorExecutor = playerExecutorFactory.apply(player);
    } catch (Throwable t) {
      handleSynchronousFailure(
          player, instance, executionId, player.getUniqueId(), t, "executor creation failure");
      return Optional.of(instance);
    }

    if (gates.isEmpty()) {
      if (!instance.claimPrimaryExecution()) {
        instance.tryTransitionTo(ExecutionStage.ERROR);
        registry.removeIfExact(player.getUniqueId(), executionId);
        return Optional.of(instance);
      }
      try {
        dispatchPrimaryOrPostActions(player, instance, initiatorExecutor);
      } catch (Throwable t) {
        handleSynchronousFailure(
            player, instance, executionId, player.getUniqueId(), t, "primary dispatch error");
      }
      return Optional.of(instance);
    }

    if (preDispatchGateHandler == null) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .err(
                "PreDispatchGateHandler is not configured [execId="
                    + executionId
                    + ", initiator="
                    + player.getUniqueId()
                    + "]");
      }
      instance.tryTransitionTo(ExecutionStage.ERROR);
      registry.removeIfExact(player.getUniqueId(), executionId);
      reportCommandFailure(
          player, executionId, player.getUniqueId(), "pre-dispatch gates handler not available");
      return Optional.of(instance);
    }

    try {
      evaluateGateSequence(player, instance, gates, 0, initiatorExecutor);
    } catch (Throwable t) {
      handleSynchronousFailure(
          player, instance, executionId, player.getUniqueId(), t, "gate evaluation error");
    }
    return Optional.of(instance);
  }

  /**
   * Coordinates the cancellation execution of an input completion snapshot (e.g. from breakIf,
   * keyword cancel, or GUI exit before primary dispatch exists).
   *
   * @param player initiator player
   * @param completion immutable input completion snapshot
   * @return optional containing the active execution instance, or empty if registration rejected
   */
  public Optional<ExecutionPlanInstance> coordinateCancellation(
      Player player, InputCompletion completion) {
    Objects.requireNonNull(player, "player must not be null");
    Objects.requireNonNull(completion, "completion must not be null");

    if (plugin != null
        && (!plugin.isPluginActive()
            || (plugin.getEngine() != null && plugin.getEngine().isReloadInProgress()))) {
      return Optional.empty();
    }

    ExecutionId executionId = ExecutionId.create();
    ExecutionPlanInstance instance =
        new ExecutionPlanInstance(executionId, completion, ExecutionStage.POST_ACTIONS);

    ExecutionRegistry.RegistrationResult regResult = registry.register(instance);
    if (!(regResult instanceof ExecutionRegistry.RegistrationResult.Success)) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .warn(
                "Rejected cancellation execution registration for initiator "
                    + player.getUniqueId()
                    + " (result: "
                    + regResult.getClass().getSimpleName()
                    + ")");
      }
      instance.tryTransitionTo(ExecutionStage.ERROR);
      return Optional.empty();
    }

    PlayerExecutor initiatorExecutor;
    try {
      initiatorExecutor = playerExecutorFactory.apply(player);
    } catch (Throwable t) {
      handleSynchronousFailure(
          player,
          instance,
          executionId,
          completion.initiatorUuid(),
          t,
          "executor creation failure");
      return Optional.of(instance);
    }

    UUID initiatorUuid = completion.initiatorUuid();

    try {
      runPostActions(
          player,
          instance,
          initiatorExecutor,
          ExecutionPolicy.ON_CANCEL,
          () -> {
            instance.tryTransitionTo(ExecutionStage.CANCELLED);
            registry.removeIfExact(initiatorUuid, executionId);
          },
          error -> {
            instance.tryTransitionTo(ExecutionStage.ERROR);
            registry.removeIfExact(initiatorUuid, executionId);
          });
    } catch (Throwable t) {
      handleSynchronousFailure(
          player, instance, executionId, initiatorUuid, t, "cancellation post-action failure");
    }

    return Optional.of(instance);
  }

  /**
   * Returns the ID of the first referenced preset post-command that runs as console but that the
   * dispatcher will refuse for this player, using the same rule as {@link
   * ActionProvenance#isConsoleAuthorized(Player)}. Both branches of a conditional count.
   */
  private static Optional<String> findUnauthorizedConsolePreset(
      Player player, InputCompletion completion) {
    PresetSnapshot snapshot = completion.capturedPresetSnapshot();
    for (PostCommandMeta pcm : completion.postCommands()) {
      if (pcm == null || !pcm.isPreset()) {
        continue;
      }
      String presetId = pcm.command();
      boolean runsAsConsole =
          snapshot
                  .getPostCommand(presetId)
                  .map(def -> def.executeAs() == ExecuteAs.CONSOLE)
                  .orElse(false)
              || snapshot
                  .getConditionalPostCommand(presetId)
                  .map(
                      def ->
                          isConsoleAction(def.ifTrueAction())
                              || isConsoleAction(def.ifFalseAction()))
                  .orElse(false);
      if (runsAsConsole
          && !ActionProvenance.trustedPreset(
                  presetId, completion.dispatchContext().isConsoleDelegated())
              .isConsoleAuthorized(player)) {
        return Optional.of(presetId);
      }
    }
    return Optional.empty();
  }

  private static boolean isConsoleAction(TrustedPresetAction action) {
    return action != null && action.executeAs() == ExecuteAs.CONSOLE;
  }

  private void evaluateGateSequence(
      Player player,
      ExecutionPlanInstance instance,
      List<PreDispatchGateSpec> gates,
      int gateIndex,
      PlayerExecutor initiatorExecutor) {
    if (gateIndex >= gates.size()) {
      if (!instance.tryTransitionTo(ExecutionStage.PRIMARY_DISPATCH)) {
        return;
      }
      if (!instance.claimPrimaryExecution()) {
        instance.tryTransitionTo(ExecutionStage.ERROR);
        registry.removeIfExact(instance.getInitiatorUuid(), instance.getExecutionId());
        return;
      }
      try {
        dispatchPrimaryOrPostActions(player, instance, initiatorExecutor);
      } catch (Throwable t) {
        handleSynchronousFailure(
            player,
            instance,
            instance.getExecutionId(),
            instance.getInitiatorUuid(),
            t,
            "primary dispatch error");
      }
      return;
    }

    PreDispatchGateSpec gateSpec = gates.get(gateIndex);
    ExecutionId executionId = instance.getExecutionId();
    UUID initiatorUuid = instance.getInitiatorUuid();
    long expectedIncarnation = instance.getIncarnation();
    AtomicBoolean resultConsumed = new AtomicBoolean();

    try {
      preDispatchGateHandler.evaluateGate(
          player,
          instance,
          gateSpec,
          gateIndex,
          result -> {
            if (!resultConsumed.compareAndSet(false, true)) {
              return;
            }
            try {
              initiatorExecutor.execute(
                  () -> {
                    try {
                      handleGateResult(
                          player,
                          instance,
                          executionId,
                          initiatorUuid,
                          expectedIncarnation,
                          gates,
                          gateIndex,
                          result,
                          initiatorExecutor);
                    } catch (Throwable t) {
                      handleSynchronousFailure(
                          player, instance, executionId, initiatorUuid, t, "gate callback error");
                    }
                  },
                  () -> handleInitiatorRetired(instance, executionId, initiatorUuid));
            } catch (Throwable t) {
              handleInitiatorRetired(instance, executionId, initiatorUuid);
            }
          });
    } catch (Throwable t) {
      handleSynchronousFailure(
          player, instance, executionId, initiatorUuid, t, "gate evaluation invocation error");
    }
  }

  private void handleGateResult(
      Player player,
      ExecutionPlanInstance instance,
      ExecutionId executionId,
      UUID initiatorUuid,
      long expectedIncarnation,
      List<PreDispatchGateSpec> gates,
      int gateIndex,
      PreDispatchGateResult result,
      PlayerExecutor initiatorExecutor) {
    Optional<ExecutionPlanInstance> verifiedOpt =
        registry.verifyAndGet(executionId, initiatorUuid, expectedIncarnation);
    if (verifiedOpt.isEmpty() || verifiedOpt.get() != instance) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .debug(
                "Discarding stale or unverified gate callback [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + ", inc="
                    + expectedIncarnation
                    + "]");
      }
      return;
    }

    if (instance.getStage() != ExecutionStage.PRE_DISPATCH_GATES) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .debug(
                "Discarding gate callback [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + "] in unexpected stage: "
                    + instance.getStage());
      }
      return;
    }

    if (result == null) {
      instance.tryTransitionTo(ExecutionStage.ERROR);
      registry.removeIfExact(initiatorUuid, executionId);
      reportCommandFailure(player, executionId, initiatorUuid, "gate evaluation error");
      return;
    }

    switch (result.status()) {
      case ERROR -> {
        reportCommandFailure(
            player,
            executionId,
            initiatorUuid,
            result.detail() != null ? result.detail() : "gate evaluation error");
        // The approver never decided, so no on-deny action; the plan still did not go through.
        runGateCancellationPostActions(player, instance, initiatorExecutor, ExecutionStage.ERROR);
        return;
      }
      case APPROVED -> {
        evaluateGateSequence(player, instance, gates, gateIndex + 1, initiatorExecutor);
        return;
      }
      case INITIATOR_DISCONNECTED -> {
        instance.tryTransitionTo(ExecutionStage.CANCELLED);
        registry.removeIfExact(initiatorUuid, executionId);
        return;
      }
      case DENIED, TIMED_OUT, TARGET_DISCONNECTED -> {
        // Continue below with the shared cancellation action path.
      }
    }

    Optional<TrustedPresetAction> onDenyOpt = result.getOnDenyAction();
    PreDispatchGateSpec gateSpec =
        (gateIndex >= 0 && gateIndex < gates.size()) ? gates.get(gateIndex) : null;
    String gateId =
        (gateSpec instanceof PreDispatchGateSpec.Approval approval)
            ? approval.presetId()
            : "unknown";
    if (onDenyOpt.isPresent()) {
      try {
        dispatchOnDenyAction(
            player,
            instance,
            executionId,
            initiatorUuid,
            expectedIncarnation,
            gateId,
            onDenyOpt.get(),
            initiatorExecutor);
      } catch (Throwable t) {
        if (plugin != null && plugin.getPluginLogger() != null) {
          plugin
              .getPluginLogger()
              .err(
                  "Exception in dispatchOnDenyAction [execId="
                      + executionId
                      + ", initiator="
                      + initiatorUuid
                      + "]: "
                      + DispatchSanitizer.sanitizeDetail(t.getMessage()));
        }
        runGateCancellationPostActions(
            player, instance, initiatorExecutor, ExecutionStage.CANCELLED);
      }
    } else {
      runGateCancellationPostActions(player, instance, initiatorExecutor, ExecutionStage.CANCELLED);
    }
  }

  private void dispatchOnDenyAction(
      Player player,
      ExecutionPlanInstance instance,
      ExecutionId executionId,
      UUID initiatorUuid,
      long expectedIncarnation,
      String gateId,
      TrustedPresetAction onDenyAction,
      PlayerExecutor initiatorExecutor) {
    Optional<ExecutionPlanInstance> verifiedOpt =
        registry.verifyAndGet(executionId, initiatorUuid, expectedIncarnation);
    if (verifiedOpt.isEmpty() || verifiedOpt.get() != instance) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .debug(
                "Discarding stale or unverified on-deny dispatch [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + ", inc="
                    + expectedIncarnation
                    + "]");
      }
      return;
    }

    if (instance.getStage() != ExecutionStage.PRE_DISPATCH_GATES) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .debug(
                "Discarding on-deny dispatch [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + "] in unexpected stage: "
                    + instance.getStage());
      }
      return;
    }

    InputCompletion completion = instance.getInputCompletion();
    if (onDenyAction.runOn() != null) {
      runOnOrders.sendOnDeny(
          player,
          completion,
          gateId,
          onDenyAction,
          placeholdersFor(player),
          currentTemplateSyntax());
      runGateCancellationPostActions(player, instance, initiatorExecutor, ExecutionStage.CANCELLED);
      return;
    }

    // Rendered like the other trusted preset actions, so {input}, {input:N} and %papi% resolve.
    ActionTemplateResult renderResult;
    try {
      PapiReferenceResolver papiResolver = papiResolverFactory.apply(player);
      var onDenyTemplate =
          ActionTemplateCompiler.compile(
              onDenyAction.command().source(),
              currentTemplateSyntax(),
              ActionTrustLevel.TRUSTED_PRESET);
      var unsafeAnswer =
          onDenyAction.executeAs() == ExecuteAs.CONSOLE && !onDenyAction.allowArgs()
              ? ConsoleAnswerRule.firstUnsafeAnswer(onDenyTemplate, completion.sessionAnswers())
              : java.util.OptionalInt.empty();
      renderResult =
          unsafeAnswer.isPresent()
              ? ActionTemplateResult.failure(
                  ActionTemplateErrorCode.UNSAFE_CONSOLE_ARGUMENT,
                  "answer "
                      + unsafeAnswer.getAsInt()
                      + " is not a single argument; the console action was not dispatched")
              : onDenyTemplate.render(
                  ActionTemplateBindings.of(
                      completion.sessionAnswers(),
                      player.getName(),
                      papiResolver != null ? papiResolver : PapiReferenceResolver.empty()),
                  MathMode.STRICT);
    } catch (Throwable t) {
      renderResult =
          ActionTemplateResult.failure(
              ActionTemplateErrorCode.MALFORMED_TEMPLATE,
              t.getMessage() != null ? t.getMessage() : "render error");
    }

    if (renderResult.isFailure()) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .err(
                "Failed to render on-deny action command [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + "]: "
                    + DispatchSanitizer.sanitizeDetail(
                        renderResult.error() != null
                            ? renderResult.error().message()
                            : "render error"));
      }
      runGateCancellationPostActions(player, instance, initiatorExecutor, ExecutionStage.CANCELLED);
      return;
    }

    // An on-deny action enters dispatch here, so its authored slash is removed here only.
    String renderedCommand = DispatchSanitizer.stripLeadingSlash(renderResult.renderedText());
    ExecuteAs executeAs = onDenyAction.executeAs();
    String sourceId = "approval-gate:" + (gateId != null ? gateId : "unknown");
    ActionProvenance provenance =
        ActionProvenance.trustedPreset(sourceId, completion.dispatchContext().isConsoleDelegated());

    ImmediateActionRequest req =
        new ImmediateActionRequest(
            player,
            renderedCommand,
            executeAs,
            provenance,
            initiatorExecutor,
            sourceId,
            () ->
                registry.getByExecutionId(executionId).orElse(null) == instance
                    && instance.getStage() == ExecutionStage.PRE_DISPATCH_GATES);

    try {
      immediateActionDispatcher.dispatch(
          req,
          actionOutcome -> {
            try {
              initiatorExecutor.execute(
                  () -> {
                    try {
                      handleOnDenyOutcome(
                          player,
                          instance,
                          executionId,
                          initiatorUuid,
                          expectedIncarnation,
                          actionOutcome,
                          initiatorExecutor);
                    } catch (Throwable t) {
                      handleSynchronousFailure(
                          player,
                          instance,
                          executionId,
                          initiatorUuid,
                          t,
                          "on-deny callback error");
                    }
                  },
                  () -> handleInitiatorRetired(instance, executionId, initiatorUuid));
            } catch (Throwable t) {
              handleInitiatorRetired(instance, executionId, initiatorUuid);
            }
          });
    } catch (Throwable t) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .err(
                "Exception dispatching on-deny action [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + "]: "
                    + DispatchSanitizer.sanitizeDetail(t.getMessage()));
      }
      runGateCancellationPostActions(player, instance, initiatorExecutor, ExecutionStage.CANCELLED);
    }
  }

  private void handleOnDenyOutcome(
      Player player,
      ExecutionPlanInstance instance,
      ExecutionId executionId,
      UUID initiatorUuid,
      long expectedIncarnation,
      DispatchOutcome actionOutcome,
      PlayerExecutor initiatorExecutor) {
    Optional<ExecutionPlanInstance> verifiedOpt =
        registry.verifyAndGet(executionId, initiatorUuid, expectedIncarnation);
    if (verifiedOpt.isEmpty() || verifiedOpt.get() != instance) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .debug(
                "Discarding stale or unverified on-deny callback [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + ", inc="
                    + expectedIncarnation
                    + "]");
      }
      return;
    }

    if (instance.getStage() != ExecutionStage.PRE_DISPATCH_GATES) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .debug(
                "Discarding on-deny callback [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + "] in unexpected stage: "
                    + instance.getStage());
      }
      return;
    }

    if (actionOutcome != null && !actionOutcome.isSuccess()) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .warn(
                "On-deny action execution failed [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + "]: "
                    + DispatchSanitizer.sanitizeDetail(
                        actionOutcome.error() != null ? actionOutcome.error().detail() : "failed"));
      }
    }

    runGateCancellationPostActions(player, instance, initiatorExecutor, ExecutionStage.CANCELLED);
  }

  private void runGateCancellationPostActions(
      Player player,
      ExecutionPlanInstance instance,
      PlayerExecutor initiatorExecutor,
      ExecutionStage terminalStage) {
    UUID initiatorUuid = instance.getInitiatorUuid();
    ExecutionId executionId = instance.getExecutionId();
    if (!instance.tryTransitionTo(ExecutionStage.POST_ACTIONS)) {
      instance.tryTransitionTo(terminalStage);
      registry.removeIfExact(initiatorUuid, executionId);
      return;
    }

    runPostActions(
        player,
        instance,
        initiatorExecutor,
        ExecutionPolicy.ON_CANCEL,
        () -> {
          instance.tryTransitionTo(terminalStage);
          registry.removeIfExact(initiatorUuid, executionId);
        },
        error -> {
          instance.tryTransitionTo(terminalStage);
          registry.removeIfExact(initiatorUuid, executionId);
        });
  }

  private void dispatchPrimaryOrPostActions(
      Player player, ExecutionPlanInstance instance, PlayerExecutor initiatorExecutor) {
    dispatchPrimaryOrPostActions(player, instance, initiatorExecutor, false);
  }

  private void dispatchPrimaryOrPostActions(
      Player player,
      ExecutionPlanInstance instance,
      PlayerExecutor initiatorExecutor,
      boolean itemsVerified) {
    InputCompletion completion = instance.getInputCompletion();
    String command = completion.assembledCommand();
    UUID initiatorUuid = completion.initiatorUuid();
    ExecutionId executionId = instance.getExecutionId();

    if (command == null || command.isBlank()) {
      if (!instance.tryTransitionTo(ExecutionStage.POST_ACTIONS)) {
        return;
      }
      runPostActions(
          player,
          instance,
          initiatorExecutor,
          ExecutionPolicy.ON_COMPLETE,
          () -> {
            instance.tryTransitionTo(ExecutionStage.COMPLETED);
            registry.removeIfExact(initiatorUuid, executionId);
          },
          error -> {
            instance.tryTransitionTo(ExecutionStage.ERROR);
            registry.removeIfExact(initiatorUuid, executionId);
            reportCommandFailure(
                player,
                executionId,
                initiatorUuid,
                error != null && error.detail() != null ? error.detail() : "post-action failed");
          });
      return;
    }

    if (!itemsVerified && !completion.itemSelections().isEmpty()) {
      // Between the pick and now the player could move items, so check the picked slots again,
      // on the player's thread, before the command runs.
      initiatorExecutor.execute(
          () -> {
            try {
              if (selectedItemChanged(player, completion)) {
                refuseChangedItem(player, instance, initiatorExecutor);
              } else {
                dispatchPrimaryOrPostActions(player, instance, initiatorExecutor, true);
              }
            } catch (Throwable t) {
              handleSynchronousFailure(
                  player, instance, executionId, initiatorUuid, t, "item re-check error");
            }
          },
          () -> handleInitiatorRetired(instance, executionId, initiatorUuid));
      return;
    }

    DispatchMode mode = mapDispatchMode(completion.dispatchContext());
    PermissionAttachmentContext attachmentContext =
        mapAttachmentContext(completion.dispatchContext());

    // A player-run command is dispatched in the task that just checked the picked slots. A console
    // command is dispatched from a later task, and the player can move items in between, so that
    // task checks the slots once more, immediately before the command. It can only do so on a
    // thread that owns the player: Folia runs console commands on its global region thread, which
    // must not read a player's inventory, and there the check above is the last one.
    AtomicBoolean itemChangedAtDispatch = new AtomicBoolean();
    var decision = decideRunOn(player, completion, ExecutionPolicy.ON_COMPLETE);
    PrimaryDispatchRequest request =
        new PrimaryDispatchRequest(
            player,
            command,
            mode,
            attachmentContext,
            initiatorExecutor,
            null,
            () -> {
              if (registry.getByExecutionId(executionId).orElse(null) != instance
                  || instance.getStage() != ExecutionStage.PRIMARY_DISPATCH) {
                return false;
              }
              if (!completion.itemSelections().isEmpty()
                  && ownsPlayer.test(player)
                  && selectedItemChanged(player, completion)) {
                itemChangedAtDispatch.set(true);
                return false;
              }
              return true;
            },
            completion.origin(),
            decision.orders(),
            completion.followed(),
            completion.isSensitive());

    long expectedIncarnation = completion.incarnation();

    try {
      primaryDispatcher.dispatch(
          request,
          outcome -> {
            // At once if the execution has already ended.
            if (outcome != null) instance.registerCleanupHook(outcome.whenOver());
            try {
              initiatorExecutor.execute(
                  () -> {
                    try {
                      handleDispatchOutcome(
                          player,
                          instance,
                          executionId,
                          initiatorUuid,
                          expectedIncarnation,
                          command,
                          outcome,
                          itemChangedAtDispatch.get(),
                          decision,
                          completion,
                          initiatorExecutor);
                    } catch (Throwable t) {
                      handleSynchronousFailure(
                          player,
                          instance,
                          executionId,
                          initiatorUuid,
                          t,
                          "primary dispatch callback error");
                    }
                  },
                  () -> {
                    handleInitiatorRetired(instance, executionId, initiatorUuid);
                    if (outcome != null && outcome.isSuccess() && !outcome.elsewhere()) {
                      runOnOrders.notSent(player, decision.orders(), "the player has left");
                    }
                  });
            } catch (Throwable t) {
              handleInitiatorRetired(instance, executionId, initiatorUuid);
            }
          });
    } catch (Throwable t) {
      handleSynchronousFailure(
          player, instance, executionId, initiatorUuid, t, "primary dispatcher error");
    }
  }

  /** Whether a slot picked for a slot-format item answer no longer holds the picked item. */
  private static boolean selectedItemChanged(Player player, InputCompletion completion) {
    var inventory = player.getInventory();
    for (var snapshot : completion.itemSelections().values()) {
      if (ItemSelectionVerifier.verifyPlayerSlot(inventory, snapshot.playerSlot(), snapshot)
          .isFailure()) {
        return true;
      }
    }
    return false;
  }

  /**
   * Ends the execution before the primary command, as a denied gate does, and tells the player. It
   * is logged like a failed command: the console that delegated a command hears of it no other way.
   */
  private void refuseChangedItem(
      Player player, ExecutionPlanInstance instance, PlayerExecutor initiatorExecutor) {
    if (plugin != null && plugin.getPluginLogger() != null) {
      plugin
          .getPluginLogger()
          .info(
              "Command not run [execId="
                  + instance.getExecutionId()
                  + ", initiator="
                  + instance.getInitiatorUuid()
                  + "]: the item in a picked inventory slot changed");
    }
    if (plugin != null
        && plugin.getConfigLoader() != null
        && plugin.getConfigLoader().getI18n() != null) {
      try {
        player.sendMessage(
            plugin.getConfigLoader().getI18n().get("prompt.error.item_changed", player));
      } catch (Throwable ignored) {
      }
    }
    runGateCancellationPostActions(player, instance, initiatorExecutor, ExecutionStage.CANCELLED);
  }

  /**
   * Decides which post-commands run on the proxy or another server. Their orders travel with the
   * command, so this happens before it runs.
   */
  private RunOnOrders.Decision decideRunOn(
      Player player, InputCompletion completion, ExecutionPolicy policy) {
    if (completion.capturedPresetSnapshot().sharedHash().isEmpty()) {
      return RunOnOrders.Decision.NONE;
    }
    try {
      return runOnOrders.decide(
          player, completion, policy, placeholdersFor(player), currentTemplateSyntax());
    } catch (RuntimeException e) {
      // The player's own command does not depend on these.
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .err(
                "The run_on commands of "
                    + player.getName()
                    + " did not run: "
                    + DispatchSanitizer.sanitizeDetail(e.getMessage()));
      }
      return RunOnOrders.Decision.NONE;
    }
  }

  private PapiReferenceResolver placeholdersFor(Player player) {
    var resolver = papiResolverFactory.apply(player);
    return resolver != null ? resolver : PapiReferenceResolver.empty();
  }

  /** Runs the post-commands of a session that has no command, or none that succeeded. */
  private void runPostActions(
      Player player,
      ExecutionPlanInstance instance,
      PlayerExecutor initiatorExecutor,
      ExecutionPolicy lifecyclePolicy,
      Runnable onSuccess,
      Consumer<DispatchError> onFailure) {
    var decision = decideRunOn(player, instance.getInputCompletion(), lifecyclePolicy);
    runOnOrders.send(player, decision.orders());
    runPostActions(
        player,
        instance,
        initiatorExecutor,
        lifecyclePolicy,
        postActionScheduler,
        decision,
        onSuccess,
        onFailure);
  }

  private void runPostActions(
      Player player,
      ExecutionPlanInstance instance,
      PlayerExecutor initiatorExecutor,
      ExecutionPolicy lifecyclePolicy,
      PostActionScheduler scheduler,
      RunOnOrders.Decision decision,
      Runnable onSuccess,
      Consumer<DispatchError> onFailure) {
    InputCompletion completion = instance.getInputCompletion();
    ExecutionId executionId = instance.getExecutionId();
    UUID initiatorUuid = completion.initiatorUuid();
    long expectedIncarnation = completion.incarnation();

    PapiReferenceResolver papiResolver;
    try {
      papiResolver = placeholdersFor(player);
    } catch (Throwable t) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .err(
                "Exception resolving PapiReferenceResolver [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + "]: "
                    + DispatchSanitizer.sanitizeDetail(t.getMessage()));
      }
      onFailure.accept(
          DispatchError.of(
              DispatchErrorKind.EXCEPTION_THROWN,
              "Exception resolving PapiReferenceResolver: "
                  + DispatchSanitizer.sanitizeDetail(t.getMessage()),
              t));
      return;
    }

    var templateSyntax = currentTemplateSyntax();

    try {
      PostActionRunner.execute(
          player,
          initiatorExecutor,
          instance,
          completion,
          lifecyclePolicy,
          immediateActionDispatcher,
          scheduler,
          papiResolver,
          templateSyntax,
          () -> registry.getByExecutionId(executionId).orElse(null) == instance,
          decision,
          result -> {
            try {
              initiatorExecutor.execute(
                  () -> {
                    try {
                      Optional<ExecutionPlanInstance> verifiedOpt =
                          registry.verifyAndGet(executionId, initiatorUuid, expectedIncarnation);
                      if (verifiedOpt.isEmpty() || verifiedOpt.get() != instance) {
                        return;
                      }
                      if (instance.getStage() != ExecutionStage.POST_ACTIONS) {
                        return;
                      }
                      if (result != null && result.isSuccess()) {
                        onSuccess.run();
                      } else {
                        onFailure.accept(result != null ? result.error() : null);
                      }
                    } catch (Throwable t) {
                      handleSynchronousFailure(
                          player,
                          instance,
                          executionId,
                          initiatorUuid,
                          t,
                          "post-action callback error");
                    }
                  },
                  () -> handleInitiatorRetired(instance, executionId, initiatorUuid));
            } catch (Throwable t) {
              handleInitiatorRetired(instance, executionId, initiatorUuid);
            }
          });
    } catch (Throwable t) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .err(
                "Exception launching PostActionRunner [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + "]: "
                    + DispatchSanitizer.sanitizeDetail(t.getMessage()));
      }
      onFailure.accept(
          DispatchError.of(
              DispatchErrorKind.EXCEPTION_THROWN,
              "Exception launching PostActionRunner: "
                  + DispatchSanitizer.sanitizeDetail(t.getMessage()),
              t));
    }
  }

  private TemplateSyntax currentTemplateSyntax() {
    return plugin != null
            && plugin.getConfigLoader() != null
            && plugin.getConfigLoader().getConfig() != null
        ? plugin.getConfigLoader().getConfig().templateSyntax()
        : TemplateSyntax.DEFAULT;
  }

  private void handleSynchronousFailure(
      Player player,
      ExecutionPlanInstance instance,
      ExecutionId executionId,
      UUID initiatorUuid,
      Throwable t,
      String category) {
    String detail = t != null && t.getMessage() != null ? t.getMessage() : category;
    if (plugin != null && plugin.getPluginLogger() != null) {
      plugin
          .getPluginLogger()
          .err(
              "Execution failure [execId="
                  + executionId
                  + ", initiator="
                  + initiatorUuid
                  + "]: "
                  + DispatchSanitizer.sanitizeDetail(detail));
    }
    instance.tryTransitionTo(ExecutionStage.ERROR);
    registry.removeIfExact(initiatorUuid, executionId);
    reportCommandFailure(player, executionId, initiatorUuid, detail);
  }

  private void handleInitiatorRetired(
      ExecutionPlanInstance instance, ExecutionId executionId, UUID initiatorUuid) {
    if (plugin != null && plugin.getPluginLogger() != null) {
      plugin
          .getPluginLogger()
          .debug(
              "Initiator PlayerExecutor retired [execId="
                  + executionId
                  + ", initiator="
                  + initiatorUuid
                  + "]; running safe retirement cleanup");
    }
    instance.tryTransitionTo(ExecutionStage.ERROR);
    registry.removeIfExact(initiatorUuid, executionId);
  }

  private void handleDispatchOutcome(
      Player player,
      ExecutionPlanInstance instance,
      ExecutionId executionId,
      UUID initiatorUuid,
      long expectedIncarnation,
      String command,
      DispatchOutcome outcome,
      boolean itemChangedAtDispatch,
      RunOnOrders.Decision decision,
      InputCompletion completion,
      PlayerExecutor initiatorExecutor) {
    Optional<ExecutionPlanInstance> verifiedOpt =
        registry.verifyAndGet(executionId, initiatorUuid, expectedIncarnation);
    if (verifiedOpt.isEmpty() || verifiedOpt.get() != instance) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .debug(
                "Discarding stale or unverified dispatch callback [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + ", inc="
                    + expectedIncarnation
                    + "]");
      }
      return;
    }

    if (instance.getStage() != ExecutionStage.PRIMARY_DISPATCH) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .debug(
                "Discarding callback [execId="
                    + executionId
                    + ", initiator="
                    + initiatorUuid
                    + "] in unexpected stage: "
                    + instance.getStage());
      }
      return;
    }

    if (itemChangedAtDispatch) {
      refuseChangedItem(player, instance, initiatorExecutor);
      return;
    }

    if (outcome != null && outcome.isSuccess()) {
      if (!instance.tryTransitionTo(ExecutionStage.POST_ACTIONS)) {
        return;
      }

      report(player, executionId, command, completion.isSensitive(), outcome);
      if (!outcome.elsewhere()) runOnOrders.send(player, decision.orders());

      PostActionScheduler scheduler =
          (who, task, retired, ticks) -> {
            // Nobody is kept here for a delay.
            outcome.whenOver().run();
            return postActionScheduler.scheduleDelayed(who, task, retired, ticks);
          };
      runPostActions(
          player,
          instance,
          initiatorExecutor,
          ExecutionPolicy.ON_COMPLETE,
          scheduler,
          decision,
          () -> {
            instance.tryTransitionTo(ExecutionStage.COMPLETED);
            registry.removeIfExact(initiatorUuid, executionId);
          },
          error -> {
            instance.tryTransitionTo(ExecutionStage.ERROR);
            registry.removeIfExact(initiatorUuid, executionId);
            reportCommandFailure(
                player,
                executionId,
                initiatorUuid,
                error != null && error.detail() != null ? error.detail() : "post-action failed");
          });
    } else {
      var failure =
          outcome != null
              ? outcome
              : DispatchOutcome.failure(
                  DispatchErrorKind.DISPATCH_RETURNED_FALSE, "dispatch failed");
      ExecutionStage terminalStage =
          failure.isCancelledByListener() ? ExecutionStage.CANCELLED : ExecutionStage.ERROR;
      report(player, executionId, command, completion.isSensitive(), failure);

      if (failure.error().kind().mayHaveRun()
          || !instance.tryTransitionTo(ExecutionStage.POST_ACTIONS)) {
        instance.tryTransitionTo(terminalStage);
        registry.removeIfExact(initiatorUuid, executionId);
        return;
      }

      runPostActions(
          player,
          instance,
          initiatorExecutor,
          ExecutionPolicy.ON_CANCEL,
          () -> {
            instance.tryTransitionTo(terminalStage);
            registry.removeIfExact(initiatorUuid, executionId);
          },
          error -> {
            instance.tryTransitionTo(terminalStage);
            registry.removeIfExact(initiatorUuid, executionId);
          });
    }
  }

  public static TemplateBindings createTemplateBindings(Player player, SessionAnswers answers) {
    String playerName = player != null ? player.getName() : "";
    return key -> {
      if ("player".equalsIgnoreCase(key)) {
        return playerName;
      }
      return answers.get(key);
    };
  }

  private DispatchMode mapDispatchMode(DispatchContextSnapshot context) {
    if (context == null) return DispatchMode.PLAYER;
    if (context.isConsoleDelegated()) return DispatchMode.CONSOLE;
    if (context.attachmentRequired()) return DispatchMode.ATTACHMENT;
    return DispatchMode.PLAYER;
  }

  private PermissionAttachmentContext mapAttachmentContext(DispatchContextSnapshot context) {
    if (context == null || !context.attachmentRequired()) {
      return PermissionAttachmentContext.empty();
    }
    return new PermissionAttachmentContext(context.permissionKey(), context.permissionSnapshot());
  }

  /**
   * Tells the player how their command went.
   *
   * @param executionId what the log calls it, or null if it started on another server
   */
  public void report(
      Player player,
      ExecutionId executionId,
      String command,
      boolean sensitive,
      DispatchOutcome outcome) {
    if (outcome.isSuccess()) {
      // A listener may have rewritten the command. Redacting individual arguments is unreliable.
      if (!sensitive) {
        sendCompletedCommand(
            player, outcome.rewrittenCommand() != null ? outcome.rewrittenCommand() : command);
      }
    } else if (!outcome.isCancelledByListener()) {
      // A listener cancelling the command is not an error, so the player gets no error message.
      var error = outcome.error();
      reportCommandFailure(
          player, executionId, player.getUniqueId(), error.detail(), error.kind().messageKey());
    }
  }

  private void sendCompletedCommand(Player player, String command) {
    if (player != null
        && plugin != null
        && plugin.getConfigLoader() != null
        && plugin.getConfigLoader().getConfig() != null
        && plugin.getConfigLoader().getConfig().showCompleted()) {
      try {
        player.sendMessage(net.kyori.adventure.text.Component.text(command));
      } catch (Throwable ignored) {
      }
    }
  }

  private void reportCommandFailure(
      Player player, ExecutionId executionId, UUID initiatorUuid, String detail) {
    reportCommandFailure(player, executionId, initiatorUuid, detail, null);
  }

  /**
   * @param messageKey what the player is told, or null for the general message with the detail
   */
  private void reportCommandFailure(
      Player player,
      ExecutionId executionId,
      UUID initiatorUuid,
      String detail,
      String messageKey) {
    // The log takes the detail as literal text; the player's message is MiniMessage, so only
    // there are its tags escaped.
    String logDetail = DispatchSanitizer.sanitizeDetail(detail);
    String safeDetail = sanitizeDetail(detail);
    String execIdStr = executionId != null ? executionId.toString() : "unknown";
    String uuidStr =
        initiatorUuid != null
            ? initiatorUuid.toString()
            : (player != null ? player.getUniqueId().toString() : "unknown");

    if (plugin != null && plugin.getPluginLogger() != null) {
      plugin
          .getPluginLogger()
          .info(
              "Command execution failed [execId="
                  + execIdStr
                  + ", initiator="
                  + uuidStr
                  + "]: "
                  + logDetail);
    }
    if (player != null
        && plugin != null
        && plugin.getConfigLoader() != null
        && plugin.getConfigLoader().getI18n() != null) {
      try {
        var executor = playerExecutorFactory.apply(player);
        executor.execute(
            () -> {
              try {
                var i18n = plugin.getConfigLoader().getI18n();
                player.sendMessage(
                    messageKey != null
                        ? i18n.get(messageKey, player)
                        : i18n.get(
                            "prompt.error.command_failed",
                            player,
                            Placeholder.of("message", safeDetail)));
              } catch (Throwable ignored) {
              }
            },
            () -> {});
      } catch (Throwable ignored) {
      }
    }
  }

  /**
   * Cancels and removes the active execution for the given initiator UUID idempotently.
   *
   * @param initiator initiator UUID
   * @return true if found and cancelled
   */
  public boolean cancel(UUID initiator) {
    return registry.cancelAndRemove(initiator);
  }

  /**
   * Withdraws the player's own execution while it waits at an approval gate, for {@code
   * /commandprompter cancel}. It ends the way a cancel during a prompt does: its on-cancel
   * post-actions run, then it ends as CANCELLED and its cleanup releases every reservation. Run it
   * on the initiator's thread, where the execution's stage changes happen.
   *
   * @param player the initiator
   * @return true if an execution was waiting for approval and has been withdrawn
   */
  public boolean withdrawAwaitingApproval(Player player) {
    Optional<ExecutionPlanInstance> waiting =
        registry
            .getByInitiator(player.getUniqueId())
            .filter(instance -> instance.getStage() == ExecutionStage.PRE_DISPATCH_GATES);
    if (waiting.isEmpty()) {
      return false;
    }
    ExecutionPlanInstance instance = waiting.get();
    PlayerExecutor initiatorExecutor;
    try {
      initiatorExecutor = playerExecutorFactory.apply(player);
    } catch (Throwable t) {
      registry.cancelAndRemove(instance.getExecutionId());
      return true;
    }
    runGateCancellationPostActions(player, instance, initiatorExecutor, ExecutionStage.CANCELLED);
    return true;
  }

  /**
   * Cancels and removes the execution corresponding to the given ExecutionId idempotently.
   *
   * @param executionId execution ID
   * @return true if found and cancelled
   */
  public boolean cancel(ExecutionId executionId) {
    return registry.cancelAndRemove(executionId);
  }

  /** Cancels all registered executions and clears the registry. */
  public void cancelAll() {
    registry.cancelAll();
  }
}

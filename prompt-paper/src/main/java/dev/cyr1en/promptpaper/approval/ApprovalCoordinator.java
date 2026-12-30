package dev.cyr1en.promptpaper.approval;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptcore.logic.transform.MathMode;
import dev.cyr1en.promptcore.logic.transform.RenderResult;
import dev.cyr1en.promptcore.logic.transform.TemplateBindings;
import dev.cyr1en.promptcore.plan.ExecutionPlanDefinition;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.coordinator.PreDispatchGateCallback;
import dev.cyr1en.promptpaper.execution.coordinator.PreDispatchGateHandler;
import dev.cyr1en.promptpaper.execution.coordinator.PreDispatchGateResult;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchSanitizer;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateError;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateException;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateResult;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionId;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionPlanInstance;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionStage;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.execution.runtime.SessionAnswers;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.preset.ApprovalGateDefinition;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.SelfApprovalPolicy;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.util.CancellableTask;
import dev.cyr1en.promptpaper.util.Scheduler;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.LongFunction;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Coordinates approval gate evaluation, capability issuance, interaction leases, presentation on
 * target player schedulers, and timeout/response handling.
 *
 * <p>Implements {@link PreDispatchGateHandler} to integrate seamlessly with {@link
 * ExecutionCoordinator}.
 */
public class ApprovalCoordinator implements PreDispatchGateHandler {

  @FunctionalInterface
  public interface TimeoutScheduler {
    CancellableTask schedule(
        Player initiatorPlayer, long delayTicks, Runnable onTimeout, Runnable onRetired);
  }

  /**
   * @param anywhere whether the approver may be asked on another server
   */
  public record BoundGate(
      int gateIndex,
      String gateId,
      ApprovalGateDefinition definition,
      UUID targetUuid,
      String targetName,
      boolean anywhere) {}

  public static final class BoundApprovalPlan {
    private final ExecutionId executionId;
    private final List<BoundGate> boundGates;
    private final Map<UUID, AtomicInteger> remainingGatesPerTarget;

    public BoundApprovalPlan(ExecutionId executionId, List<BoundGate> boundGates) {
      this.executionId = Objects.requireNonNull(executionId, "executionId must not be null");
      this.boundGates = List.copyOf(boundGates);
      this.remainingGatesPerTarget = new ConcurrentHashMap<>();
      for (BoundGate gate : boundGates) {
        remainingGatesPerTarget
            .computeIfAbsent(gate.targetUuid(), ignored -> new AtomicInteger())
            .incrementAndGet();
      }
    }

    public ExecutionId executionId() {
      return executionId;
    }

    public List<BoundGate> boundGates() {
      return boundGates;
    }

    public int getRemainingCount(UUID targetUuid) {
      if (targetUuid == null) return 0;
      var count = remainingGatesPerTarget.get(targetUuid);
      return count != null ? count.get() : 0;
    }

    public int decrementRemaining(UUID targetUuid) {
      if (targetUuid == null) return 0;
      var count = remainingGatesPerTarget.get(targetUuid);
      return count != null ? count.decrementAndGet() : 0;
    }

    @Override
    public boolean equals(Object obj) {
      if (this == obj) return true;
      if (!(obj instanceof BoundApprovalPlan other)) return false;
      return Objects.equals(executionId, other.executionId)
          && Objects.equals(boundGates, other.boundGates);
    }

    @Override
    public int hashCode() {
      return Objects.hash(executionId, boundGates);
    }
  }

  /**
   * @param candidatePlayer null if they have to be looked for on other servers
   */
  private record CandidateGate(
      int gateIndex,
      String gateId,
      ApprovalGateDefinition definition,
      String targetStr,
      Player candidatePlayer,
      boolean anywhere) {

    CandidateGate elsewhere() {
      return new CandidateGate(gateIndex, gateId, definition, targetStr, null, anywhere);
    }
  }

  private record PendingApproval(
      ExecutionId executionId,
      ApprovalCapability capability,
      ApprovalGateDefinition gateDefinition,
      ExecutionPlanInstance instance,
      PreDispatchGateCallback callback,
      AtomicBoolean outcomeReported,
      AtomicReference<CancellableTask> timeoutTaskRef,
      BoundApprovalPlan boundPlan,
      int gateIndex,
      AtomicBoolean presented,
      Player initiatorPlayer,
      String message,
      Instant askedAt) {

    BoundGate gate() {
      return boundPlan.boundGates().get(gateIndex);
    }
  }

  /**
   * A question that the proxy has, because its approver is on another server. Whoever takes it out
   * of {@link #askedElsewhere} decides what becomes of the gate.
   */
  private static final class AskedElsewhere {
    final Player initiator;
    final BoundApprovalPlan plan;
    final BoundGate gate;
    final String message;
    final PreDispatchGateCallback callback;

    /** The number of the request, or 0 while it has not been sent. */
    private volatile long request;

    private volatile boolean withdrawn;

    AskedElsewhere(
        Player initiator,
        BoundApprovalPlan plan,
        BoundGate gate,
        String message,
        PreDispatchGateCallback callback) {
      this.initiator = initiator;
      this.plan = plan;
      this.gate = gate;
      this.message = ChatApprovalPresenter.sanitize(message);
      this.callback = callback;
    }

    /** What to send. The link may wait for the proxy first, and nobody may need it by then. */
    Message question(long id, int millis, boolean justLeft) {
      request = id;
      return withdrawn || millis == 0
          ? new Message.AskCancel(id)
          : new Message.Ask(id, gate.targetUuid().toString(), message, millis, justLeft);
    }

    void withdraw(Network network) {
      withdrawn = true;
      if (request != 0) network.tell(initiator, new Message.AskCancel(request));
    }
  }

  private final CommandPrompter plugin;
  private final ExecutionRegistry executionRegistry;
  private final ScreenManager screenManager;
  private final PromptEngine engine;
  private final ApprovalCapabilityRegistry capabilityRegistry;
  private final PlayerInteractionLeaseRegistry leaseRegistry;
  private final ChatApprovalPresenter presenter;
  private final Function<Player, PlayerExecutor> playerExecutorFactory;
  private final TimeoutScheduler timeoutScheduler;
  private final TargetResolver targetResolver;

  private final Map<ExecutionId, PendingApproval> pendingByExecution = new ConcurrentHashMap<>();
  private final Map<UUID, PendingApproval> pendingByTarget = new ConcurrentHashMap<>();
  private final Map<ExecutionId, BoundApprovalPlan> boundPlansByExecution =
      new ConcurrentHashMap<>();
  private final Map<ExecutionId, AskedElsewhere> askedElsewhere = new ConcurrentHashMap<>();
  private final QuestionsFromElsewhere fromElsewhere;

  public ApprovalCoordinator(
      CommandPrompter plugin,
      Scheduler scheduler,
      ExecutionRegistry executionRegistry,
      ScreenManager screenManager,
      PromptEngine engine) {
    this(
        plugin,
        scheduler,
        executionRegistry,
        screenManager,
        engine,
        new ApprovalCapabilityRegistry(),
        new PlayerInteractionLeaseRegistry(),
        new ChatApprovalPresenter(),
        null,
        null,
        null);
  }

  public ApprovalCoordinator(
      CommandPrompter plugin,
      Scheduler scheduler,
      ExecutionRegistry executionRegistry,
      ScreenManager screenManager,
      PromptEngine engine,
      ApprovalCapabilityRegistry capabilityRegistry,
      PlayerInteractionLeaseRegistry leaseRegistry,
      ChatApprovalPresenter presenter,
      Function<Player, PlayerExecutor> playerExecutorFactory,
      TimeoutScheduler timeoutScheduler) {
    this(
        plugin,
        scheduler,
        executionRegistry,
        screenManager,
        engine,
        capabilityRegistry,
        leaseRegistry,
        presenter,
        playerExecutorFactory,
        timeoutScheduler,
        null);
  }

  public ApprovalCoordinator(
      CommandPrompter plugin,
      Scheduler scheduler,
      ExecutionRegistry executionRegistry,
      ScreenManager screenManager,
      PromptEngine engine,
      ApprovalCapabilityRegistry capabilityRegistry,
      PlayerInteractionLeaseRegistry leaseRegistry,
      ChatApprovalPresenter presenter,
      Function<Player, PlayerExecutor> playerExecutorFactory,
      TimeoutScheduler timeoutScheduler,
      TargetResolver targetResolver) {
    this.plugin = plugin;
    this.executionRegistry = executionRegistry;
    this.screenManager = screenManager;
    this.engine = engine;
    this.capabilityRegistry =
        capabilityRegistry != null ? capabilityRegistry : new ApprovalCapabilityRegistry();
    this.leaseRegistry =
        leaseRegistry != null ? leaseRegistry : new PlayerInteractionLeaseRegistry();
    this.presenter = presenter != null ? presenter : new ChatApprovalPresenter();
    this.playerExecutorFactory =
        playerExecutorFactory != null
            ? playerExecutorFactory
            : p -> PlayerExecutor.forPlayer(plugin, p);
    this.timeoutScheduler =
        timeoutScheduler != null
            ? timeoutScheduler
            : (p, delay, run, ret) -> defaultScheduleTimeout(p, delay, run, ret);
    this.targetResolver =
        targetResolver != null ? targetResolver : ApprovalCoordinator::defaultResolveTarget;
    this.fromElsewhere =
        new QuestionsFromElsewhere(
            plugin,
            this.capabilityRegistry,
            this.leaseRegistry,
            this.presenter,
            this.timeoutScheduler,
            player -> occupation(player, null).isPresent());
  }

  /** Shows a question from someone on another server. The proxy sends it with its own number. */
  public void onAskedFromElsewhere(Player target, Message.AskTarget question) {
    fromElsewhere.ask(target, question);
  }

  /** Nobody waits any more for the answer to a question from another server. */
  public void onQuestionCancelled(Player target, Message.AskCancel cancel) {
    fromElsewhere.cancel(target, cancel.number());
  }

  /** The proxy cannot take back a question to this player any more, nor hear the answer. */
  public void onUnlinked(Player target) {
    fromElsewhere.unlinked(target);
  }

  public ApprovalCapabilityRegistry getCapabilityRegistry() {
    return capabilityRegistry;
  }

  public PlayerInteractionLeaseRegistry getLeaseRegistry() {
    return leaseRegistry;
  }

  public ChatApprovalPresenter getPresenter() {
    return presenter;
  }

  /**
   * Returns the target resolver seam.
   *
   * <p>Target resolvers must return opaque candidate handles without reading player properties
   * prior to entering the candidate's {@link PlayerExecutor}.
   *
   * @return the target resolver
   */
  public TargetResolver getTargetResolver() {
    return targetResolver;
  }

  public Optional<BoundApprovalPlan> getBoundPlan(ExecutionId executionId) {
    if (executionId == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(boundPlansByExecution.get(executionId));
  }

  public int boundPlansCount() {
    return boundPlansByExecution.size();
  }

  public synchronized boolean removeBoundPlanIfExact(
      ExecutionId executionId, BoundApprovalPlan plan) {
    if (executionId == null || plan == null) {
      return false;
    }
    return boundPlansByExecution.remove(executionId, plan);
  }

  @Override
  public void evaluateGate(
      Player initiatorPlayer,
      ExecutionPlanInstance instance,
      PreDispatchGateSpec gateSpec,
      int gateIndex,
      PreDispatchGateCallback callback) {
    Objects.requireNonNull(instance, "instance must not be null");
    Objects.requireNonNull(gateSpec, "gateSpec must not be null");
    Objects.requireNonNull(callback, "callback must not be null");

    ExecutionId executionId = instance.getExecutionId();
    InputCompletion completion = instance.getInputCompletion();
    PresetSnapshot snapshot = completion.capturedPresetSnapshot();
    long expectedIncarnation = instance.getIncarnation();
    UUID initiatorUuid = instance.getInitiatorUuid();

    BoundApprovalPlan plan = boundPlansByExecution.get(executionId);
    if (plan != null) {
      executeBoundGate(
          plan,
          gateIndex,
          instance,
          initiatorPlayer,
          initiatorUuid,
          expectedIncarnation,
          completion,
          callback);
      return;
    }

    List<PreDispatchGateSpec> allGateSpecs =
        completion
            .getCompiledPlan()
            .map(ExecutionPlanDefinition::preDispatchGates)
            .orElse(List.of());
    if (allGateSpecs.isEmpty()) {
      allGateSpecs = List.of(gateSpec);
    }

    TemplateBindings bindings =
        ExecutionCoordinator.createTemplateBindings(initiatorPlayer, completion.sessionAnswers());

    List<CandidateGate> candidates = new ArrayList<>();
    for (int i = 0; i < allGateSpecs.size(); i++) {
      PreDispatchGateSpec spec = allGateSpecs.get(i);
      if (!(spec instanceof PreDispatchGateSpec.Approval approvalSpec)) {
        callback.onResult(PreDispatchGateResult.error("Unsupported gate spec: " + spec));
        return;
      }

      String gId = approvalSpec.presetId();
      Optional<ApprovalGateDefinition> gDefOpt = snapshot.getApprovalGate(gId);
      if (gDefOpt.isEmpty()) {
        callback.onResult(
            PreDispatchGateResult.error(
                "Approval gate '" + gId + "' not found in captured preset snapshot"));
        return;
      }

      ApprovalGateDefinition gDef = gDefOpt.get();
      RenderResult targetResult = gDef.target().render(bindings, MathMode.STRICT);
      if (targetResult.isFailure()
          || targetResult.renderedText() == null
          || targetResult.renderedText().isBlank()) {
        callback.onResult(
            PreDispatchGateResult.error(
                "Failed to render target approver template for gate '"
                    + gId
                    + "': "
                    + (targetResult.isFailure() ? targetResult.error() : "blank target")));
        return;
      }

      String targetStr = targetResult.renderedText().trim();
      boolean anywhere = mayAskElsewhere(initiatorPlayer, completion, gDef, targetStr);
      Player candidate = targetResolver.resolveTarget(targetStr).orElse(null);
      if (candidate == null && !anywhere) {
        callback.onResult(
            initiatorPlayer != null && linked(initiatorPlayer)
                ? PreDispatchGateResult.error(
                    "Target approver '"
                        + targetStr
                        + "' for gate '"
                        + gId
                        + "' is not on this server, and the gate has no \"network\": true")
                : notFound(targetStr, gId));
        return;
      }

      candidates.add(new CandidateGate(i, gId, gDef, targetStr, candidate, anywhere));
    }

    bindCandidateGatesChain(
        0,
        candidates,
        instance,
        initiatorPlayer,
        initiatorUuid,
        expectedIncarnation,
        completion,
        callback,
        gateIndex,
        new ArrayList<>(),
        new ArrayList<>());
  }

  private static PreDispatchGateResult notFound(String target, String gateId) {
    return PreDispatchGateResult.error(
        "Target approver '" + target + "' for gate '" + gateId + "' is offline or ambiguous");
  }

  /** Whether a gate that finds nobody here goes on to look on the other servers. */
  private boolean mayAskElsewhere(
      Player initiator, InputCompletion completion, ApprovalGateDefinition gate, String target) {
    if (initiator == null || !linked(initiator)) {
      return false;
    }
    if (gate.network() || completion.origin() == CommandOrigin.PROXY) {
      return true;
    }
    var here = plugin.network().greeting(initiator.getUniqueId()).map(Message.Hello::server);
    return pick(completion, target)
        .map(PickedPlayer::server)
        .filter(server -> !server.isEmpty() && !server.equals(here.orElse("")))
        .isPresent();
  }

  private boolean linked(Player initiator) {
    return plugin != null
        && plugin.network() != null
        && plugin.network().standing(initiator.getUniqueId()) != Network.Standing.ABSENT;
  }

  /**
   * The player picked in PlayerUI whom the target of a gate names. The case does not matter, as for
   * {@code {0:lower}}: it is clear who is meant.
   */
  private static Optional<PickedPlayer> pick(InputCompletion completion, String target) {
    return completion.pickedPlayers().values().stream()
        .filter(
            p -> p.name().equalsIgnoreCase(target) || p.id().toString().equalsIgnoreCase(target))
        .findFirst();
  }

  /**
   * Whether a gate that looks on other servers has to treat this player as someone who is offline.
   * The proxy then gives the same answer for both. Call this on the player's scheduler.
   */
  private boolean isHidden(Player player, UUID initiatorUuid) {
    return !player.getUniqueId().equals(initiatorUuid)
        && plugin.hooks() != null
        && plugin.hooks().vanish().isVanished(player);
  }

  private void bindCandidateGatesChain(
      int index,
      List<CandidateGate> candidates,
      ExecutionPlanInstance instance,
      Player initiatorPlayer,
      UUID initiatorUuid,
      long expectedIncarnation,
      InputCompletion completion,
      PreDispatchGateCallback callback,
      int gateIndexToExecute,
      List<BoundGate> boundGatesSoFar,
      List<UUID> provisionalClaimsSoFar) {

    ExecutionId executionId = instance.getExecutionId();

    if (instance.isTerminal()
        || instance.getStage() != ExecutionStage.PRE_DISPATCH_GATES
        || instance.getIncarnation() != expectedIncarnation) {
      rollbackProvisionalClaims(provisionalClaimsSoFar, executionId);
      return;
    }

    if (index >= candidates.size()) {
      BoundApprovalPlan boundPlan =
          new BoundApprovalPlan(executionId, List.copyOf(boundGatesSoFar));
      boundPlansByExecution.put(executionId, boundPlan);
      instance.registerCleanupHook(() -> cleanupExecution(executionId, boundPlan));

      executeBoundGate(
          boundPlan,
          gateIndexToExecute,
          instance,
          initiatorPlayer,
          initiatorUuid,
          expectedIncarnation,
          completion,
          callback);
      return;
    }

    IntConsumer bind =
        next ->
            bindCandidateGatesChain(
                next,
                candidates,
                instance,
                initiatorPlayer,
                initiatorUuid,
                expectedIncarnation,
                completion,
                callback,
                gateIndexToExecute,
                boundGatesSoFar,
                provisionalClaimsSoFar);

    CandidateGate candidate = candidates.get(index);
    Player candidatePlayer = candidate.candidatePlayer();
    if (candidatePlayer == null) {
      // Everyone a gate needs is found before the first is asked, on this server and elsewhere.
      String target = candidate.targetStr();
      String wanted = pick(completion, target).map(p -> p.id().toString()).orElse(target);
      askProxy(
          initiatorPlayer,
          Network.REPLY,
          Message.ConfirmResult.class,
          id -> new Message.Confirm(id, wanted, List.of(), ""),
          callback,
          reply -> {
            var found = reply.map(Message.ConfirmResult::found).orElse(null);
            if (found == null) {
              rollbackProvisionalClaims(provisionalClaimsSoFar, executionId);
              boolean silent = reply.map(Message.ConfirmResult::silent).orElse(true);
              callback.onResult(
                  silent
                      ? PreDispatchGateResult.error(
                          (reply.isPresent() ? "Their server" : "The proxy")
                              + " did not answer in time, so target approver '"
                              + target
                              + "' could not be found")
                      : notFound(target, candidate.gateId()));
              return;
            }
            boundGatesSoFar.add(
                new BoundGate(
                    candidate.gateIndex(),
                    candidate.gateId(),
                    candidate.definition(),
                    found.id(),
                    found.name(),
                    true));
            bind.accept(index + 1);
          });
      return;
    }
    PlayerExecutor candidateExecutor = playerExecutorFactory.apply(candidatePlayer);

    candidateExecutor.execute(
        () -> {
          if (instance.isTerminal()
              || instance.getStage() != ExecutionStage.PRE_DISPATCH_GATES
              || instance.getIncarnation() != expectedIncarnation) {
            rollbackProvisionalClaims(provisionalClaimsSoFar, executionId);
            return;
          }

          if (!candidatePlayer.isOnline()) {
            rollbackProvisionalClaims(provisionalClaimsSoFar, executionId);
            callback.onResult(
                PreDispatchGateResult.targetDisconnected(candidate.definition().onDenyAction()));
            return;
          }

          if (candidate.anywhere() && isHidden(candidatePlayer, initiatorUuid)) {
            candidates.set(index, candidate.elsewhere());
            bind.accept(index);
            return;
          }

          UUID targetUuid = candidatePlayer.getUniqueId();
          String targetName = candidatePlayer.getName();

          boolean matchesUuid = candidate.targetStr().equalsIgnoreCase(targetUuid.toString());
          boolean picked =
              pick(completion, candidate.targetStr())
                  .filter(p -> p.id().equals(targetUuid))
                  .isPresent();
          // The proxy finds a name in any case, so it must not matter where the target is.
          boolean matchesName =
              candidate.anywhere()
                  ? targetName.equalsIgnoreCase(candidate.targetStr())
                  : targetName.equals(candidate.targetStr());

          if (!matchesUuid && !matchesName && !picked) {
            rollbackProvisionalClaims(provisionalClaimsSoFar, executionId);
            callback.onResult(
                PreDispatchGateResult.error(
                    "Target approver '"
                        + candidate.targetStr()
                        + "' must be written as '"
                        + targetName
                        + "'"));
            return;
          }

          // Busy policy checks on target owner thread
          Optional<String> occupation = occupation(candidatePlayer, executionId);
          if (occupation.isPresent()) {
            rollbackProvisionalClaims(provisionalClaimsSoFar, executionId);
            callback.onResult(
                PreDispatchGateResult.error(
                    "Target approver " + targetName + " " + occupation.get()));
            return;
          }

          Optional<PlayerInteractionLease> existingLease = leaseRegistry.getLease(targetUuid);
          if (existingLease.isPresent()) {
            PlayerInteractionLease l = existingLease.get();
            if (!l.isApproval() || !l.executionId().equals(executionId)) {
              rollbackProvisionalClaims(provisionalClaimsSoFar, executionId);
              callback.onResult(
                  PreDispatchGateResult.error(
                      "Target approver " + targetName + " has an active interaction lease"));
              return;
            }
          }

          // Hold the claim through this target's last gate, or until execution cleanup.
          if (leaseRegistry.acquire(targetUuid, executionId, null).isEmpty()) {
            rollbackProvisionalClaims(provisionalClaimsSoFar, executionId);
            callback.onResult(
                PreDispatchGateResult.error(
                    "Failed to acquire interaction lease for approver " + targetName));
            return;
          }

          provisionalClaimsSoFar.add(targetUuid);
          instance.registerCleanupHook(() -> leaseRegistry.releaseIfExact(targetUuid, executionId));
          boundGatesSoFar.add(
              new BoundGate(
                  candidate.gateIndex(),
                  candidate.gateId(),
                  candidate.definition(),
                  targetUuid,
                  targetName,
                  candidate.anywhere()));

          bind.accept(index + 1);
        },
        () -> {
          rollbackProvisionalClaims(provisionalClaimsSoFar, executionId);
          callback.onResult(
              PreDispatchGateResult.targetDisconnected(candidate.definition().onDenyAction()));
        });
  }

  private void rollbackProvisionalClaims(List<UUID> provisionalClaims, ExecutionId executionId) {
    if (provisionalClaims != null && executionId != null) {
      for (UUID targetUuid : provisionalClaims) {
        leaseRegistry.releaseIfExact(targetUuid, executionId);
      }
    }
  }

  /**
   * What keeps a player from being asked now, or empty. Call this on the player's scheduler.
   *
   * @param own the execution that asks, which does not count
   */
  private Optional<String> occupation(Player player, ExecutionId own) {
    if (screenManager != null && screenManager.hasActiveScreen(player)) {
      return Optional.of("has an active screen");
    }
    if (engine != null && engine.hasActiveSession(player)) {
      return Optional.of("has an active prompt session");
    }
    UUID uuid = player.getUniqueId();
    if (executionRegistry != null
        && executionRegistry
            .getByInitiator(uuid)
            .filter(active -> !active.getExecutionId().equals(own))
            .isPresent()) {
      return Optional.of("has an active command execution");
    }
    return capabilityRegistry.isTargetBusy(uuid)
        ? Optional.of("already has a pending approval request")
        : Optional.empty();
  }

  /** Asks the proxy, and ends the gate with an error if handling its answer fails. */
  private <R extends Message.Reply> void askProxy(
      Player initiator,
      Duration limit,
      Class<R> answer,
      LongFunction<Message> question,
      PreDispatchGateCallback callback,
      Consumer<Optional<R>> then) {
    plugin
        .network()
        .ask(initiator, limit, answer, question)
        .thenAccept(then)
        .exceptionally(
            error -> {
              plugin
                  .getLogger()
                  .log(Level.SEVERE, "Could not handle an answer of the proxy to a gate", error);
              callback.onResult(PreDispatchGateResult.error("gate evaluation error"));
              return null;
            });
  }

  /** Asks an approver who is not on this server. The question follows them from there. */
  private void askElsewhere(
      BoundApprovalPlan plan,
      BoundGate gate,
      ExecutionPlanInstance instance,
      Player initiator,
      String message,
      PreDispatchGateCallback callback) {
    var asked = new AskedElsewhere(initiator, plan, gate, message, callback);
    boolean justLeft;
    synchronized (this) {
      if (instance.isTerminal() || instance.getStage() != ExecutionStage.PRE_DISPATCH_GATES) {
        return;
      }
      // Reserved here for this gate, so they were here a moment ago.
      justLeft = leaseRegistry.releaseIfExact(gate.targetUuid(), plan.executionId());
      askedElsewhere.put(plan.executionId(), asked);
    }
    send(asked, () -> millis(gate), justLeft);
  }

  /**
   * @param millis how long there is to answer from now on. It is counted when the question is sent,
   *     which can take a moment on Folia: the asker's region may hang.
   */
  private void send(AskedElsewhere asked, IntSupplier millis, boolean justLeft) {
    Runnable timedOut = () -> decidedElsewhere(asked, Optional.empty());
    playerExecutorFactory
        .apply(asked.initiator)
        .execute(
            () -> {
              int left = millis.getAsInt();
              if (left == 0) {
                timedOut.run();
                return;
              }
              askProxy(
                  asked.initiator,
                  Duration.ofMillis(left),
                  Message.AskResult.class,
                  id -> asked.question(id, millis.getAsInt(), justLeft),
                  asked.callback,
                  reply -> decidedElsewhere(asked, reply.map(Message.AskResult::decision)));
            },
            timedOut);
  }

  /**
   * @param decision empty if the proxy said nothing until the time was up
   */
  private void decidedElsewhere(AskedElsewhere asked, Optional<Message.Decision> decision) {
    BoundGate gate = asked.gate;
    var onDeny = gate.definition().onDenyAction();
    PreDispatchGateResult result =
        switch (decision.orElse(Message.Decision.TIMED_OUT)) {
          case YES -> PreDispatchGateResult.approved();
          case NO -> PreDispatchGateResult.denied(onDeny);
          case BUSY ->
              PreDispatchGateResult.error("Target approver " + gate.targetName() + " is busy");
          case NOT_THERE -> PreDispatchGateResult.targetDisconnected(onDeny);
          case TIMED_OUT -> PreDispatchGateResult.timedOut(onDeny);
        };
    synchronized (this) {
      if (!askedElsewhere.remove(asked.plan.executionId(), asked)) {
        return;
      }
      logTerminalDecision(
          asked.initiator.getUniqueId(), gate.targetUuid(), gate.gateId(), result.status().name());
      if (result.status().isApproved()) {
        passGate(asked.plan, gate.gateIndex());
      } else {
        cleanupExecution(asked.plan.executionId(), asked.plan);
      }
      if (decision.isEmpty()) {
        asked.withdraw(plugin.network());
      }
    }
    asked.callback.onResult(result);
  }

  /** Gives up what the gate needed, unless a later gate of the same command needs it too. */
  private void passGate(BoundApprovalPlan plan, int gateIndex) {
    UUID target = plan.boundGates().get(gateIndex).targetUuid();
    if (plan.decrementRemaining(target) <= 0) {
      leaseRegistry.releaseIfExact(target, plan.executionId());
    }
    if (gateIndex == plan.boundGates().size() - 1) {
      removeBoundPlanIfExact(plan.executionId(), plan);
    }
  }

  private void executeBoundGate(
      BoundApprovalPlan plan,
      int gateIndex,
      ExecutionPlanInstance instance,
      Player initiatorPlayer,
      UUID initiatorUuid,
      long expectedIncarnation,
      InputCompletion completion,
      PreDispatchGateCallback callback) {

    ExecutionId executionId = instance.getExecutionId();

    if (gateIndex >= plan.boundGates().size()) {
      callback.onResult(PreDispatchGateResult.error("Invalid gate index: " + gateIndex));
      return;
    }

    BoundGate currentGate = plan.boundGates().get(gateIndex);
    ApprovalGateDefinition gate = currentGate.definition();
    UUID targetUuid = currentGate.targetUuid();

    if (targetUuid.equals(initiatorUuid)) {
      if (gate.selfApprovalPolicy() == SelfApprovalPolicy.AUTO_APPROVE) {
        if (plugin != null && plugin.getPluginLogger() != null) {
          plugin
              .getPluginLogger()
              .info(
                  "Auto-approved gate '"
                      + gate.id()
                      + "' for self-execution by "
                      + (initiatorPlayer != null ? initiatorPlayer.getName() : initiatorUuid)
                      + " ("
                      + initiatorUuid
                      + ")");
        }
        passGate(plan, gateIndex);
        callback.onResult(PreDispatchGateResult.approved());
        return;
      }
    }

    // The message may say something about the initiator, which has to be read on their thread.
    playerExecutorFactory
        .apply(initiatorPlayer)
        .execute(
            () ->
                approvalMessage(plan, gate, initiatorPlayer, completion, callback)
                    .ifPresent(
                        message ->
                            askTarget(
                                plan,
                                gateIndex,
                                instance,
                                initiatorPlayer,
                                initiatorUuid,
                                expectedIncarnation,
                                message,
                                callback)),
            () -> {
              cleanupExecution(executionId, plan);
              callback.onResult(PreDispatchGateResult.initiatorDisconnected());
            });
  }

  /** Asks the target of a gate, here or on the server where they are now. */
  private void askTarget(
      BoundApprovalPlan plan,
      int gateIndex,
      ExecutionPlanInstance instance,
      Player initiatorPlayer,
      UUID initiatorUuid,
      long expectedIncarnation,
      String message,
      PreDispatchGateCallback callback) {

    ExecutionId executionId = instance.getExecutionId();
    BoundGate currentGate = plan.boundGates().get(gateIndex);
    ApprovalGateDefinition gate = currentGate.definition();
    UUID targetUuid = currentGate.targetUuid();

    Optional<Player> targetOpt = targetResolver.resolveTarget(targetUuid.toString());
    if (targetOpt.isEmpty() && currentGate.targetName() != null) {
      targetOpt = targetResolver.resolveTarget(currentGate.targetName());
    }
    Player targetPlayer = targetOpt.orElseGet(() -> Bukkit.getPlayer(targetUuid));
    Runnable notHere =
        () -> {
          if (currentGate.anywhere() && !targetUuid.equals(initiatorUuid)) {
            askElsewhere(plan, currentGate, instance, initiatorPlayer, message, callback);
            return;
          }
          cleanupExecution(executionId, plan);
          if (targetUuid.equals(initiatorUuid)) {
            callback.onResult(PreDispatchGateResult.initiatorDisconnected());
          } else {
            callback.onResult(PreDispatchGateResult.targetDisconnected(gate.onDenyAction()));
          }
        };
    if (targetPlayer == null) {
      notHere.run();
      return;
    }

    PlayerExecutor targetExecutor = playerExecutorFactory.apply(targetPlayer);

    targetExecutor.execute(
        () -> {
          if (instance.isTerminal()
              || instance.getStage() != ExecutionStage.PRE_DISPATCH_GATES
              || instance.getIncarnation() != expectedIncarnation) {
            return;
          }

          if (!targetPlayer.isOnline() || !targetPlayer.getUniqueId().equals(targetUuid)) {
            notHere.run();
            return;
          }

          if (currentGate.anywhere() && isHidden(targetPlayer, initiatorUuid)) {
            // Not every vanish plugin has an event, so the proxy may not know yet.
            plugin.network().refresh(targetPlayer);
            notHere.run();
            return;
          }

          Optional<String> occupation = occupation(targetPlayer, executionId);
          if (occupation.isPresent()) {
            cleanupExecution(executionId, plan);
            callback.onResult(
                PreDispatchGateResult.error(
                    "Target approver " + targetPlayer.getName() + " " + occupation.get()));
            return;
          }

          // Someone who was elsewhere when the gates were bound could not be reserved then.
          if (currentGate.anywhere()) {
            leaseRegistry.acquire(targetUuid, executionId, null);
          }
          if (leaseRegistry
              .getLease(targetUuid)
              .filter(lease -> executionId.equals(lease.executionId()))
              .isEmpty()) {
            cleanupExecution(executionId, plan);
            callback.onResult(
                PreDispatchGateResult.error(
                    "Missing interaction lease for approver " + targetPlayer.getName()));
            return;
          }

          Optional<ApprovalCapability> capOpt =
              capabilityRegistry.register(
                  executionId,
                  gate.id(),
                  initiatorUuid,
                  instance.getIncarnation(),
                  targetUuid,
                  capabilityBackstopTtl(gate.timeout()));
          if (capOpt.isEmpty()) {
            cleanupExecution(executionId, plan);
            callback.onResult(
                PreDispatchGateResult.error(
                    "Failed to register approval capability for approver "
                        + targetPlayer.getName()));
            return;
          }

          ApprovalCapability capability = capOpt.get();
          AtomicBoolean outcomeReported = new AtomicBoolean(false);
          AtomicReference<CancellableTask> timeoutRef = new AtomicReference<>();

          PendingApproval pending =
              new PendingApproval(
                  executionId,
                  capability,
                  gate,
                  instance,
                  callback,
                  outcomeReported,
                  timeoutRef,
                  plan,
                  gateIndex,
                  new AtomicBoolean(false),
                  initiatorPlayer,
                  message,
                  capabilityRegistry.now());

          pendingByExecution.put(executionId, pending);
          pendingByTarget.put(targetUuid, pending);

          instance.registerCleanupHook(() -> cleanupExecution(executionId, plan));

          long delayTicks = gate.timeout() * 20L;
          CancellableTask timeoutTask =
              timeoutScheduler.schedule(
                  initiatorPlayer,
                  delayTicks,
                  () -> {
                    if (outcomeReported.compareAndSet(false, true)) {
                      logTerminalDecision(
                          initiatorUuid, targetUuid, gate.id(), ApprovalDecision.TIMED_OUT.name());
                      cleanupExecution(executionId, plan);
                      callback.onResult(PreDispatchGateResult.timedOut(gate.onDenyAction()));
                    }
                  },
                  () -> {
                    if (outcomeReported.compareAndSet(false, true)) {
                      logTerminalDecision(
                          initiatorUuid,
                          targetUuid,
                          gate.id(),
                          ApprovalDecision.INITIATOR_DISCONNECTED.name());
                      cleanupExecution(executionId, plan);
                      callback.onResult(PreDispatchGateResult.initiatorDisconnected());
                    }
                  });

          timeoutRef.set(timeoutTask);
          instance.registerCancellable(timeoutTask);

          if (instance.isTerminal()
              || instance.getStage() != ExecutionStage.PRE_DISPATCH_GATES
              || instance.getIncarnation() != expectedIncarnation
              || outcomeReported.get()
              || pendingByExecution.get(executionId) != pending
              || !capabilityRegistry
                  .getByExecution(executionId)
                  .map(c -> c.equals(capability))
                  .orElse(false)
              || !leaseRegistry
                  .getLease(targetUuid)
                  .map(l -> executionId.equals(l.executionId()))
                  .orElse(false)
              || !capability.target().equals(targetUuid)
              || !capability.executionId().equals(executionId)
              || !capability.gateId().equals(gate.id())) {
            return;
          }

          pending.presented().set(true);
          presenter.present(targetPlayer, capability, message, typedAnswerHint(targetPlayer));
        },
        notHere);
  }

  /** The finished message of a gate. Without one it ends the execution and reports why. */
  private Optional<String> approvalMessage(
      BoundApprovalPlan plan,
      ApprovalGateDefinition gate,
      Player initiator,
      InputCompletion completion,
      PreDispatchGateCallback callback) {
    var result = renderApprovalMessage(gate, initiator, completion.sessionAnswers());
    if (!result.isFailure() && !result.renderedText().isBlank()) {
      return Optional.of(result.renderedText());
    }
    cleanupExecution(plan.executionId(), plan);
    callback.onResult(
        PreDispatchGateResult.error(
            "Failed to render approval message for gate '"
                + gate.id()
                + "': "
                + (result.isFailure() ? result.error().code() : "blank message")));
    return Optional.empty();
  }

  private ActionTemplateResult renderApprovalMessage(
      ApprovalGateDefinition gate, Player initiator, SessionAnswers answers) {
    var message = gate.message();
    var baseBindings = ExecutionCoordinator.createTemplateBindings(initiator, answers);
    TemplateBindings bindings =
        key -> "input".equalsIgnoreCase(key) ? answers.get("0") : baseBindings.get(key);
    if (message.source().indexOf('%') >= 0) {
      try {
        var template = ActionTemplateCompiler.compile(message, ActionTrustLevel.TRUSTED_PRESET);
        if (!template.papiTokens().isEmpty()) {
          return template.render(
              bindings,
              ExecutionCoordinator.defaultPapiResolver(plugin, initiator),
              MathMode.STRICT);
        }
      } catch (ActionTemplateException e) {
        return ActionTemplateResult.failure(e.error());
      }
    }
    var rendered = message.render(bindings, MathMode.STRICT);
    return rendered.isFailure()
        ? ActionTemplateResult.failure(ActionTemplateError.fromCore(rendered.error()))
        : ActionTemplateResult.success(rendered.renderedText(), rendered.notices());
  }

  /**
   * Handles an incoming approval response from ResponseCommand as a single atomic transaction.
   *
   * @param responder the player issuing the response
   * @param nonce the raw nonce token
   * @param decisionStr the decision string (e.g. "confirm" / "decline")
   */
  public void handleResponse(Player responder, String nonce, String decisionStr) {
    Objects.requireNonNull(responder, "responder must not be null");
    Runnable deferred;
    synchronized (this) {
      deferred = decideResponse(responder, nonce, decisionStr);
    }
    runDeferred(deferred);
  }

  private Runnable decideResponse(Player responder, String nonce, String decisionStr) {
    if (nonce == null || decisionStr == null) {
      return null;
    }
    UUID responderUuid = responder.getUniqueId();
    var rateLimiter = plugin != null ? plugin.getRateLimiter() : null;
    int attempts = rateLimiter != null ? rateLimiter.attemptCount(responderUuid) : 1;
    boolean shouldLog = rateLimiter == null || rateLimiter.shouldLogRejection(responderUuid);

    var parsedDecisionOpt = ApprovalDecision.parse(decisionStr);
    if (parsedDecisionOpt.isEmpty()) {
      if (plugin != null && plugin.getPluginLogger() != null && shouldLog) {
        plugin
            .getPluginLogger()
            .warn(
                "Approval response rejected: invalid decision for "
                    + responder.getName()
                    + " [nonce="
                    + ApprovalCapabilityRegistry.truncateNonce(nonce)
                    + ", attempts="
                    + attempts
                    + "]");
      }
      return null;
    }

    ApprovalDecision decision = parsedDecisionOpt.get();
    if (decision != ApprovalDecision.APPROVED && decision != ApprovalDecision.DENIED) {
      if (plugin != null && plugin.getPluginLogger() != null && shouldLog) {
        plugin
            .getPluginLogger()
            .warn(
                "Approval response rejected: unsupported decision for "
                    + responder.getName()
                    + " [nonce="
                    + ApprovalCapabilityRegistry.truncateNonce(nonce)
                    + ", attempts="
                    + attempts
                    + "]");
      }
      return null;
    }

    Optional<ApprovalCapability> consumedOpt = capabilityRegistry.consume(nonce, responderUuid);
    if (consumedOpt.isEmpty()) {
      if (plugin != null && plugin.getPluginLogger() != null && shouldLog) {
        plugin
            .getPluginLogger()
            .warn(
                "Approval response rejected (wrong target, replay, or expired) for "
                    + responder.getName()
                    + " [nonce="
                    + ApprovalCapabilityRegistry.truncateNonce(nonce)
                    + ", attempts="
                    + attempts
                    + "]");
      }
      return null;
    }

    ApprovalCapability capability = consumedOpt.get();
    if (fromElsewhere.has(capability)) {
      return () ->
          fromElsewhere.answer(responder, capability, decision == ApprovalDecision.APPROVED);
    }
    ApprovalOutcome outcome = ApprovalOutcome.of(capability, decision, Instant.now());
    return decideOutcome(outcome);
  }

  /**
   * Handles an incoming approval outcome from ResponseCommand or test execution.
   *
   * @param outcome the immutable approval outcome
   */
  public void handleOutcome(ApprovalOutcome outcome) {
    Objects.requireNonNull(outcome, "outcome must not be null");
    Runnable deferred;
    synchronized (this) {
      deferred = decideOutcome(outcome);
    }
    runDeferred(deferred);
  }

  /**
   * Applies an outcome to the coordinator state. Must be called while holding this monitor; returns
   * the gate callback to run after the monitor is released, or null.
   */
  private Runnable decideOutcome(ApprovalOutcome outcome) {
    ApprovalCapability capability = outcome.capability();
    ExecutionId executionId = capability.executionId();

    PendingApproval pending = pendingByExecution.get(executionId);
    if (pending == null) {
      capabilityRegistry.invalidateNonce(capability.nonce());
      leaseRegistry.releaseIfExact(capability.target(), executionId);
      return null;
    }

    if (!pending.capability().equals(capability)) {
      capabilityRegistry.invalidateNonce(capability.nonce());
      return null;
    }

    pendingByExecution.remove(executionId, pending);
    pendingByTarget.remove(capability.target(), pending);

    if (pending.outcomeReported().compareAndSet(false, true)) {
      logTerminalDecision(
          pending.capability().initiator(),
          pending.capability().target(),
          pending.capability().gateId(),
          outcome.decision().name());
      if (pending.timeoutTaskRef().get() != null) {
        try {
          pending.timeoutTaskRef().get().cancel();
        } catch (Throwable ignored) {
        }
      }
      capabilityRegistry.invalidateExecution(executionId);

      ApprovalDecision decision = outcome.decision();
      PreDispatchGateCallback callback = pending.callback();
      return switch (decision) {
        case APPROVED -> {
          passGate(pending.boundPlan(), pending.gateIndex());
          yield () -> callback.onResult(PreDispatchGateResult.approved());
        }
        case DENIED -> {
          cleanupExecution(executionId, pending.boundPlan());
          PreDispatchGateResult result =
              PreDispatchGateResult.denied(pending.gateDefinition().onDenyAction());
          yield () -> callback.onResult(result);
        }
        case TIMED_OUT -> {
          cleanupExecution(executionId, pending.boundPlan());
          PreDispatchGateResult result =
              PreDispatchGateResult.timedOut(pending.gateDefinition().onDenyAction());
          yield () -> callback.onResult(result);
        }
        case TARGET_DISCONNECTED -> {
          cleanupExecution(executionId, pending.boundPlan());
          PreDispatchGateResult result =
              capability.initiator().equals(capability.target())
                  ? PreDispatchGateResult.initiatorDisconnected()
                  : PreDispatchGateResult.targetDisconnected(
                      pending.gateDefinition().onDenyAction());
          yield () -> callback.onResult(result);
        }
        case INITIATOR_DISCONNECTED -> {
          cleanupExecution(executionId, pending.boundPlan());
          yield () -> callback.onResult(PreDispatchGateResult.initiatorDisconnected());
        }
      };
    }
    return null;
  }

  /**
   * Handles target player disconnection. If the gate looks on other servers, the proxy asks the
   * target again where they arrive, with the time that is left.
   *
   * @param targetUuid target player UUID
   */
  public void onTargetQuit(UUID targetUuid) {
    if (targetUuid == null) {
      return;
    }
    fromElsewhere.quit(targetUuid);
    Runnable deferred = null;
    synchronized (this) {
      PendingApproval pending = pendingByTarget.get(targetUuid);
      if (pending != null) {
        deferred = decideTargetQuit(pending, targetUuid);
      }
    }
    runDeferred(deferred);
  }

  private Runnable decideTargetQuit(PendingApproval pending, UUID targetUuid) {
    PreDispatchGateCallback callback = pending.callback();
    if (pending.capability().initiator().equals(targetUuid)
        || (pending.instance() != null
            && targetUuid.equals(pending.instance().getInitiatorUuid()))) {
      if (pending.outcomeReported().compareAndSet(false, true)) {
        logTerminalDecision(
            pending.capability().initiator(),
            pending.capability().target(),
            pending.capability().gateId(),
            ApprovalDecision.INITIATOR_DISCONNECTED.name());
        cleanupExecution(pending.executionId(), pending.boundPlan());
        return () -> callback.onResult(PreDispatchGateResult.initiatorDisconnected());
      }
      return null;
    }
    BoundGate gate = pending.gate();
    if (!gate.anywhere() || !linked(pending.initiatorPlayer())) {
      return decideTargetGone(pending);
    }
    if (pending.outcomeReported().compareAndSet(false, true)) {
      endLocally(pending);
      var asked =
          new AskedElsewhere(
              pending.initiatorPlayer(), pending.boundPlan(), gate, pending.message(), callback);
      askedElsewhere.put(pending.executionId(), asked);
      return () -> send(asked, () -> millisLeft(pending), true);
    }
    return null;
  }

  /**
   * Ends the request to a player here who has just vanished, if its gate looks on other servers. If
   * it stayed open, the asker could tell that the player has not left. The proxy does the same for
   * questions to players on other servers. Call this on the player's scheduler.
   */
  public void onTargetVanished(Player target) {
    UUID uuid = target.getUniqueId();
    PendingApproval pending;
    Runnable deferred;
    synchronized (this) {
      pending = pendingByTarget.get(uuid);
      if (pending == null
          || !pending.gate().anywhere()
          || pending.capability().initiator().equals(uuid)) {
        return;
      }
      deferred = decideTargetGone(pending);
    }
    if (deferred != null) {
      fromElsewhere.sayClosed(target, pending.initiatorPlayer().getName());
      deferred.run();
    }
  }

  private Runnable decideTargetGone(PendingApproval pending) {
    if (pending.outcomeReported().compareAndSet(false, true)) {
      logTerminalDecision(
          pending.capability().initiator(),
          pending.capability().target(),
          pending.capability().gateId(),
          ApprovalDecision.TARGET_DISCONNECTED.name());
      cleanupExecution(pending.executionId(), pending.boundPlan());
      PreDispatchGateResult result =
          PreDispatchGateResult.targetDisconnected(pending.gateDefinition().onDenyAction());
      return () -> pending.callback().onResult(result);
    }
    return null;
  }

  /** Ends a request here without an outcome for its gate, which goes on elsewhere. */
  private void endLocally(PendingApproval pending) {
    pendingByExecution.remove(pending.executionId(), pending);
    pendingByTarget.remove(pending.capability().target(), pending);
    var timeout = pending.timeoutTaskRef().get();
    if (timeout != null) {
      timeout.cancel();
    }
    capabilityRegistry.invalidateExecution(pending.executionId());
    leaseRegistry.releaseIfExact(pending.capability().target(), pending.executionId());
  }

  private static int millis(BoundGate gate) {
    return gate.definition().timeout() * 1_000;
  }

  private int millisLeft(PendingApproval pending) {
    int timeout = millis(pending.gate());
    long passed = Duration.between(pending.askedAt(), capabilityRegistry.now()).toMillis();
    return Math.clamp(timeout - passed, 0, timeout);
  }

  /**
   * Handles initiator player disconnection.
   *
   * @param initiatorUuid initiator player UUID
   */
  public void onInitiatorQuit(UUID initiatorUuid) {
    if (initiatorUuid == null || executionRegistry == null) {
      return;
    }
    Runnable deferred;
    synchronized (this) {
      // Not everything they asked: a question from the server they went to can be here already.
      deferred =
          executionRegistry
              .getByInitiator(initiatorUuid)
              .map(active -> pendingByExecution.get(active.getExecutionId()))
              .map(this::decideInitiatorGone)
              .orElse(null);
    }
    runDeferred(deferred);
  }

  private Runnable decideInitiatorGone(PendingApproval pending) {
    if (!pending.outcomeReported().compareAndSet(false, true)) {
      return null;
    }
    logTerminalDecision(
        pending.capability().initiator(),
        pending.capability().target(),
        pending.capability().gateId(),
        ApprovalDecision.INITIATOR_DISCONNECTED.name());
    cleanupExecution(pending.executionId(), pending.boundPlan());
    return () -> pending.callback().onResult(PreDispatchGateResult.initiatorDisconnected());
  }

  /** Runs a gate callback chosen under the monitor, after the monitor has been released. */
  private static void runDeferred(Runnable deferred) {
    if (deferred != null) {
      deferred.run();
    }
  }

  private void logTerminalDecision(
      UUID initiatorUuid, UUID targetUuid, String gateId, String outcome) {
    if (plugin != null && plugin.getPluginLogger() != null) {
      String sanitizedGateId = DispatchSanitizer.sanitizeDetail(gateId);
      plugin
          .getPluginLogger()
          .info(
              "Approval gate '"
                  + sanitizedGateId
                  + "' decision: outcome="
                  + outcome
                  + " initiator="
                  + initiatorUuid
                  + " target="
                  + targetUuid);
    }
  }

  /**
   * Cleans up an execution exact-removing its bound plan and releasing all interaction claims and
   * capabilities.
   *
   * @param executionId execution ID
   * @param boundPlan bound plan if known, or null
   */
  public synchronized void cleanupExecution(ExecutionId executionId, BoundApprovalPlan boundPlan) {
    if (executionId == null) {
      return;
    }
    if (boundPlan != null) {
      removeBoundPlanIfExact(executionId, boundPlan);
    } else {
      boundPlansByExecution.remove(executionId);
    }
    PendingApproval pending = pendingByExecution.remove(executionId);
    if (pending != null) {
      pendingByTarget.remove(pending.capability().target(), pending);
      pending.outcomeReported().set(true);
      if (pending.timeoutTaskRef().get() != null) {
        try {
          pending.timeoutTaskRef().get().cancel();
        } catch (Throwable ignored) {
        }
      }
      if (pending.boundPlan() != null) {
        removeBoundPlanIfExact(executionId, pending.boundPlan());
      }
    }
    AskedElsewhere asked = askedElsewhere.remove(executionId);
    if (asked != null) {
      logTerminalDecision(
          asked.initiator.getUniqueId(), asked.gate.targetUuid(), asked.gate.gateId(), "WITHDRAWN");
      asked.withdraw(plugin.network());
    }
    capabilityRegistry.invalidateExecution(executionId);
    leaseRegistry.releaseAllForExecution(executionId);
  }

  /**
   * The gate times out on the initiator's tick scheduler, and that timeout (or any other terminal
   * path) invalidates the capability. The wall-clock TTL is only a backstop, sized so that it
   * cannot run out before the tick timeout unless the server drops below one tick per second.
   */
  static Duration capabilityBackstopTtl(int timeoutSeconds) {
    return Duration.ofSeconds(timeoutSeconds * 20L);
  }

  private CancellableTask defaultScheduleTimeout(
      Player player, long delayTicks, Runnable onTimeout, Runnable onRetired) {
    if (player == null) {
      if (onRetired != null) onRetired.run();
      return () -> {};
    }
    try {
      var scheduledTask =
          player.getScheduler().runDelayed(plugin, st -> onTimeout.run(), onRetired, delayTicks);
      if (scheduledTask == null) {
        if (onRetired != null) onRetired.run();
        return () -> {};
      }
      return () -> {
        try {
          scheduledTask.cancel();
        } catch (Throwable ignored) {
        }
      };
    } catch (Throwable t) {
      if (onRetired != null) onRetired.run();
      return () -> {};
    }
  }

  /**
   * Resolves a candidate target player handle by UUID or exact name lookup without reading player
   * properties.
   *
   * <p>This method performs platform lookup (via {@link Bukkit#getPlayer(UUID)} or {@link
   * Bukkit#getPlayerExact(String)}) solely to obtain an opaque candidate {@link Player} handle.
   * Target resolver implementations MUST NOT iterate over live players or call any methods on the
   * {@link Player} instance (such as {@code getName()}, {@code getUniqueId()}, or {@code
   * isOnline()}) prior to entering the candidate's {@link PlayerExecutor}. All exact-name matching,
   * online state checks, identity capture, and ambiguity validation are performed exclusively
   * inside the candidate player's {@link PlayerExecutor}.
   *
   * @param targetNameOrUuid the rendered target name or UUID string
   * @return optional containing the opaque candidate player handle, or empty if not found
   */
  public static Optional<Player> defaultResolveTarget(String targetNameOrUuid) {
    if (targetNameOrUuid == null || targetNameOrUuid.isBlank()) {
      return Optional.empty();
    }
    try {
      UUID uuid = UUID.fromString(targetNameOrUuid);
      return Optional.ofNullable(Bukkit.getPlayer(uuid));
    } catch (IllegalArgumentException ignored) {
    }
    return Optional.ofNullable(Bukkit.getPlayerExact(targetNameOrUuid));
  }

  /**
   * Pending requests only, excluding reservations for future gates. Counts questions to players on
   * other servers and questions from there as well.
   */
  public int pendingApprovalCount() {
    return pendingByTarget.size() + askedElsewhere.size() + fromElsewhere.count();
  }

  /**
   * The players who currently hold an approval request of this server to answer. A question from
   * another server is not among them, because a reload here leaves it open. A snapshot only:
   * callers notify them outside this coordinator's monitor.
   */
  public Set<UUID> pendingApprovalTargets() {
    return Set.copyOf(pendingByTarget.keySet());
  }

  /** The player who has to answer the request this execution waits for on this server. */
  public Optional<UUID> pendingApprovalTarget(ExecutionId executionId) {
    return Optional.ofNullable(pendingByExecution.get(executionId))
        .map(pending -> pending.capability().target());
  }

  /**
   * The nonce of the approval request currently shown to {@code responder}, for answering it by
   * {@code /commandprompter approve} or {@code deny}. Empty when no request has been presented to
   * them, or when it has expired. The answer still goes through {@link #handleResponse}, which
   * checks the responder, expiry and replay exactly as for a click on a chat button.
   *
   * @param responder the player answering
   * @return the presented request's nonce, if any
   */
  public Optional<String> presentedNonce(UUID responder) {
    if (responder == null) {
      return Optional.empty();
    }
    PendingApproval pending = pendingByTarget.get(responder);
    if (pending == null) {
      return fromElsewhere.nonce(responder);
    }
    if (!pending.presented().get()) {
      return Optional.empty();
    }
    return capabilityRegistry
        .getByTarget(responder)
        .filter(capability -> capability.equals(pending.capability()))
        .map(ApprovalCapability::nonce);
  }

  /**
   * The initiator of another player's command that has reserved {@code approver} for one of its
   * approval gates. The reservation is taken for every gate when the first gate is reached, so it
   * covers approvers whose request has not been shown to them yet.
   *
   * @param approver the reserved player
   * @return the initiator's UUID, or empty if the player is not reserved for someone else
   */
  public Optional<UUID> reservingInitiator(UUID approver) {
    if (approver == null || executionRegistry == null) {
      return Optional.empty();
    }
    return leaseRegistry
        .getLease(approver)
        .filter(PlayerInteractionLease::isApproval)
        .flatMap(lease -> executionRegistry.getByExecutionId(lease.executionId()))
        .map(ExecutionPlanInstance::getInitiatorUuid)
        .filter(initiatorUuid -> !initiatorUuid.equals(approver));
  }

  /** The name of someone on another server whose question {@code approver} has to answer. */
  public Optional<String> askerElsewhere(UUID approver) {
    return fromElsewhere.asker(approver);
  }

  /**
   * Withdraws the approval request of an execution whose initiator cancelled it while it waited for
   * approval ({@code /commandprompter cancel}). Under the monitor this ends the pending request, so
   * neither an answer nor the timeout can report an outcome for it, and releases every approver the
   * execution reserved. No gate callback runs; the caller ends the execution. After the monitor is
   * released, an approver who had already been shown the request is told it was withdrawn.
   *
   * @param initiator the initiator withdrawing their command
   * @param executionId the execution waiting for approval
   */
  public void withdraw(Player initiator, ExecutionId executionId) {
    Objects.requireNonNull(initiator, "initiator must not be null");
    Objects.requireNonNull(executionId, "executionId must not be null");
    UUID shownTo = null;
    synchronized (this) {
      PendingApproval pending = pendingByExecution.get(executionId);
      if (pending != null && pending.outcomeReported().compareAndSet(false, true)) {
        ApprovalCapability capability = pending.capability();
        logTerminalDecision(
            capability.initiator(), capability.target(), capability.gateId(), "WITHDRAWN");
        if (pending.presented().get() && !capability.target().equals(initiator.getUniqueId())) {
          shownTo = capability.target();
        }
      }
      cleanupExecution(executionId, null);
    }
    if (shownTo != null) {
      notifyWithdrawn(shownTo, initiator.getName());
    }
  }

  private void notifyWithdrawn(UUID approverUuid, String initiatorName) {
    Player approver = Bukkit.getPlayer(approverUuid);
    if (approver == null
        || plugin == null
        || plugin.getConfigLoader() == null
        || plugin.getConfigLoader().getI18n() == null) {
      return;
    }
    var i18n = plugin.getConfigLoader().getI18n();
    try {
      playerExecutorFactory
          .apply(approver)
          .execute(
              () ->
                  approver.sendMessage(
                      i18n.get(
                          "command.approval.withdrawn",
                          approver,
                          Placeholder.of("initiator", initiatorName))),
              () -> {});
    } catch (Exception e) {
      if (plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .debug("Unable to notify " + approverUuid + " of a withdrawn approval request");
      }
    }
  }

  /** The line under an approval request that offers the typed commands, or null without i18n. */
  private Component typedAnswerHint(Player target) {
    if (plugin == null
        || plugin.getConfigLoader() == null
        || plugin.getConfigLoader().getI18n() == null) {
      return null;
    }
    return plugin.getConfigLoader().getI18n().get("command.approval.typed_hint", target);
  }

  /** Clears all state and invalidates all capabilities/leases. */
  public synchronized void clear() {
    capabilityRegistry.clear();
    leaseRegistry.clear();
    for (PendingApproval pending : pendingByExecution.values()) {
      if (pending.timeoutTaskRef().get() != null) {
        try {
          pending.timeoutTaskRef().get().cancel();
        } catch (Throwable ignored) {
        }
      }
    }
    pendingByExecution.clear();
    pendingByTarget.clear();
    boundPlansByExecution.clear();
    askedElsewhere.clear();
    fromElsewhere.clear();
  }

  /** Shuts down the approval coordinator. */
  public void shutdown() {
    clear();
  }
}

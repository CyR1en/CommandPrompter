package dev.cyr1en.promptpaper.engine;

import dev.cyr1en.promptcore.BuiltInPromptType;
import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptcore.ParsedCommand;
import dev.cyr1en.promptcore.ParserConfig;
import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.SessionResult;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptcore.parser.CommandLineParser;
import dev.cyr1en.promptcore.plan.ExecutionPlanAdapter;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptcore.session.PromptSession;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.approval.PlayerInteractionLeaseRegistry;
import dev.cyr1en.promptpaper.config.CommandPrompterConfig;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.custom.CustomScreenRegistry;
import dev.cyr1en.promptpaper.custom.ScreenKeyResolver;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.dispatch.PaperImmediateActionDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PaperPrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.PlayerUiPrompt;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.PromptDefinition;
import dev.cyr1en.promptpaper.util.MiniMessageTagFilter;
import dev.cyr1en.promptpaper.util.Scheduler;
import dev.cyr1en.promptpaper.validation.ValidatorSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.bukkit.entity.Player;

/**
 * Manages the lifecycle of interactive prompt sessions for players. Parses command lines for prompt
 * tags, tracks per-player sessions, collects answers, and dispatches post-completion/cancellation
 * commands. All session state is held in a {@link ConcurrentHashMap} keyed by player UUID.
 */
public class PromptEngine {

  /** Immutable dispatch context captured before ScreenManager clears its per-player maps. */
  public record DispatchContext(
      ExecuteAs executeAs,
      String permissionKey,
      boolean attachmentRequired,
      List<String> permissionSnapshot) {
    public DispatchContext {
      if (executeAs == null) executeAs = ExecuteAs.PLAYER;
      permissionSnapshot = permissionSnapshot == null ? List.of() : List.copyOf(permissionSnapshot);
    }

    public DispatchContext(ExecuteAs executeAs, String permissionKey, boolean attachmentRequired) {
      this(executeAs, permissionKey, attachmentRequired, List.of());
    }

    public DispatchContext(ExecuteAs executeAs, String permissionKey) {
      this(executeAs, permissionKey, permissionKey != null, List.of());
    }

    public static DispatchContext player() {
      return new DispatchContext(ExecuteAs.PLAYER, null, false, List.of());
    }

    public static DispatchContext console() {
      return new DispatchContext(ExecuteAs.CONSOLE, null, false, List.of());
    }

    public boolean isConsoleDelegated() {
      return executeAs == ExecuteAs.CONSOLE;
    }

    public boolean isDelegated() {
      return executeAs == ExecuteAs.CONSOLE || attachmentRequired;
    }

    public DispatchContextSnapshot toSnapshot() {
      return new DispatchContextSnapshot(
          executeAs, permissionKey, attachmentRequired, permissionSnapshot);
    }
  }

  /**
   * The outcome of the last {@link CommandLineParser#parse} call, either a result or the structural
   * error it threw. One command event asks the engine several questions about the same command line
   * (intercept, preset references, structural error); they share this one parse.
   *
   * <p>Besides the command line, a parse depends only on the parser and, when a tag uses a key that
   * is not built in, on the screen mappings its aliases resolve against. {@code aliases} is the
   * snapshot that parse resolved against, or {@code null} when it resolved no alias, in which case
   * the outcome holds under any mappings.
   */
  private record ParseOutcome(
      CommandLineParser parser,
      String commandLine,
      AliasSnapshot aliases,
      ParsedCommand parsed,
      IllegalArgumentException failure) {}

  /**
   * The screen mappings one parse resolves key aliases against. They are read at most once, on the
   * first key that is not built in, so every alias in the command resolves against the same
   * mappings, and those are the mappings the cached outcome is keyed on. A read that throws is
   * retried on the next key, as before, and marks the snapshot failed: an outcome that depended on
   * a failed read is never cached.
   */
  private final class AliasSnapshot {
    private boolean read;
    private boolean failed;
    private Map<String, ScreenType> mappings;

    Optional<BuiltInPromptType> resolve(String key) {
      if (!read) {
        try {
          mappings = currentScreenMappings();
        } catch (RuntimeException | Error e) {
          failed = true;
          throw e;
        }
        read = true;
      }
      return promptTypeFor(mappings, key);
    }

    boolean wasRead() {
      return read;
    }

    boolean readFailed() {
      return failed;
    }
  }

  private final CommandPrompter plugin;
  private volatile CommandLineParser parser;
  private final AtomicReference<ParseOutcome> lastParse = new AtomicReference<>();
  private final Map<UUID, PromptSession> sessions;
  private final Map<UUID, SessionInceptionArtifacts> sessionInceptionArtifacts;
  private final Scheduler scheduler;
  private final Object sessionLifecycleMonitor;
  private final AtomicBoolean reloadInProgress;
  private final AtomicLong sessionIncarnationSequence;
  private final ScreenKeyResolver screenKeyResolver;
  private volatile ExecutionRegistry executionRegistry;
  private volatile PlayerInteractionLeaseRegistry leaseRegistry;
  private volatile ExecutionCoordinator executionCoordinator;
  private final Map<UUID, InterceptResult> lastInterceptResults;
  private static final Pattern C0_CONTROLS = Pattern.compile("[\\u0000-\\u001F\\u007F]");
  private static final int MAX_SUMMARY_LENGTH = 256;
  private static final int MAX_ID_LENGTH = 64;

  public PromptEngine(CommandPrompter plugin, Scheduler scheduler) {
    this(plugin, scheduler, defaultScreenKeyResolver(plugin), null, null);
  }

  public PromptEngine(
      CommandPrompter plugin, Scheduler scheduler, ScreenKeyResolver screenKeyResolver) {
    this(plugin, scheduler, screenKeyResolver, null, null);
  }

  public PromptEngine(
      CommandPrompter plugin,
      Scheduler scheduler,
      ScreenKeyResolver screenKeyResolver,
      ExecutionRegistry executionRegistry) {
    this(plugin, scheduler, screenKeyResolver, executionRegistry, null);
  }

  public PromptEngine(
      CommandPrompter plugin,
      Scheduler scheduler,
      ScreenKeyResolver screenKeyResolver,
      ExecutionRegistry executionRegistry,
      PlayerInteractionLeaseRegistry leaseRegistry) {
    this.plugin = plugin;
    this.parser = buildParser(plugin);
    this.sessions = new ConcurrentHashMap<>();
    this.sessionInceptionArtifacts = new ConcurrentHashMap<>();
    this.scheduler = scheduler;
    this.sessionLifecycleMonitor = new Object();
    this.reloadInProgress = new AtomicBoolean();
    this.sessionIncarnationSequence = new AtomicLong();
    this.screenKeyResolver =
        screenKeyResolver != null ? screenKeyResolver : defaultScreenKeyResolver(plugin);
    this.executionRegistry = executionRegistry;
    this.leaseRegistry =
        leaseRegistry != null ? leaseRegistry : new PlayerInteractionLeaseRegistry();
    this.lastInterceptResults = new ConcurrentHashMap<>();
  }

  public void setExecutionRegistry(ExecutionRegistry executionRegistry) {
    this.executionRegistry = executionRegistry;
  }

  public void setLeaseRegistry(PlayerInteractionLeaseRegistry leaseRegistry) {
    this.leaseRegistry =
        leaseRegistry != null ? leaseRegistry : new PlayerInteractionLeaseRegistry();
  }

  public PlayerInteractionLeaseRegistry getEffectiveLeaseRegistry() {
    var reg = leaseRegistry;
    if (reg != null) return reg;
    if (plugin != null && plugin.getApprovalCoordinator() != null) {
      reg = plugin.getApprovalCoordinator().getLeaseRegistry();
      if (reg != null) return reg;
    }
    return new PlayerInteractionLeaseRegistry();
  }

  public PlayerInteractionLeaseRegistry getLeaseRegistry() {
    return getEffectiveLeaseRegistry();
  }

  private static ScreenKeyResolver defaultScreenKeyResolver(CommandPrompter plugin) {
    return new ScreenKeyResolver(
        new CustomScreenRegistry(),
        () -> {
          if (plugin == null) return Map.of();
          var loader = plugin.getConfigLoader();
          if (loader == null) return Map.of();
          var promptConfig = loader.getPromptConfig();
          return promptConfig != null && promptConfig.getScreenMappings() != null
              ? promptConfig.getScreenMappings()
              : Map.of();
        });
  }

  /**
   * Creates the command-line parser, optionally with a MiniMessage tag filter.
   *
   * <p>When {@code Ignore-MiniMessage} is enabled in the config and the prompt delimiters are angle
   * brackets, a {@link MiniMessageTagFilter} is attached so that MiniMessage formatting tags (e.g.
   * {@code <red>}, {@code </red>}) are not treated as prompts.
   */
  private CommandLineParser buildParser(CommandPrompter plugin) {
    if (plugin == null || plugin.getConfigLoader() == null) {
      return this.parser != null ? this.parser : new CommandLineParser();
    }
    var config = plugin.getConfigLoader().getConfig();
    if (config == null) {
      return this.parser != null ? this.parser : new CommandLineParser();
    }
    try {
      return prepareParser(config);
    } catch (Exception e) {
      if (plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .err("Failed to obtain valid parser configuration: " + e.getMessage());
      }
      return this.parser != null ? this.parser : new CommandLineParser();
    }
  }

  /** Builds and validates a parser for a staged configuration without publishing it. */
  public CommandLineParser prepareParser(CommandPrompterConfig config) {
    Objects.requireNonNull(config, "config");
    ParserConfig parserConfig = Objects.requireNonNull(config.parserConfig(), "parserConfig");
    boolean useFilter =
        config.ignoreMiniMessage()
            && "<".equals(parserConfig.opening())
            && ">".equals(parserConfig.closing());
    var filter = useFilter ? new MiniMessageTagFilter() : null;
    return new CommandLineParser(parserConfig, filter, this::resolveMappedPromptType);
  }

  /**
   * The built-in prompt type a {@code screen-mappings} key aliases, so the parser reads an alias
   * tag like the built-in key it maps to. The mappings are read when a tag is parsed, from the same
   * published configuration the screen is later resolved from, so they follow a reload.
   */
  private Optional<BuiltInPromptType> resolveMappedPromptType(String key) {
    return promptTypeFor(currentScreenMappings(), key);
  }

  /** The published screen mappings, or {@code null} when no prompt config is available. */
  private Map<String, ScreenType> currentScreenMappings() {
    if (plugin == null || plugin.getConfigLoader() == null) return null;
    var promptConfig = plugin.getConfigLoader().getPromptConfig();
    return promptConfig != null ? promptConfig.getScreenMappings() : null;
  }

  private static Optional<BuiltInPromptType> promptTypeFor(
      Map<String, ScreenType> mappings, String key) {
    var type = mappings != null ? mappings.get(key) : null;
    return type != null ? Optional.of(BuiltInPromptType.valueOf(type.name())) : Optional.empty();
  }

  /** Publishes a parser returned by {@link #prepareParser(CommandPrompterConfig)}. */
  public void publishParser(CommandLineParser prepared) {
    this.parser = Objects.requireNonNull(prepared, "prepared parser");
  }

  public CommandLineParser getParser() {
    return this.parser;
  }

  /**
   * Parses {@code commandLine} with the current parser, reusing the previous outcome when the same
   * command line was just parsed by the same parser and, if that parse resolved aliases, the screen
   * mappings are still equal to the ones it resolved against. Parsing has no side effects and
   * {@link ParsedCommand} is immutable, so a reused outcome is indistinguishable from a fresh one:
   * the same result, or the same {@link IllegalArgumentException} thrown again.
   */
  private ParsedCommand parseCommand(String commandLine) {
    var currentParser = getParser();
    var previous = lastParse.get();
    if (previous != null
        && previous.parser() == currentParser
        && Objects.equals(previous.commandLine(), commandLine)
        && aliasesUnchanged(previous.aliases())) {
      if (previous.failure() != null) throw previous.failure();
      return previous.parsed();
    }
    var snapshot = new AliasSnapshot();
    var parser =
        currentParser.hasKeyResolver()
            ? currentParser.withKeyResolver(snapshot::resolve)
            : currentParser;
    try {
      var parsed = parser.parse(commandLine);
      remember(
          snapshot,
          new ParseOutcome(currentParser, commandLine, aliasesOf(snapshot), parsed, null));
      return parsed;
    } catch (IllegalArgumentException e) {
      remember(
          snapshot, new ParseOutcome(currentParser, commandLine, aliasesOf(snapshot), null, e));
      throw e;
    }
  }

  /**
   * Caches {@code outcome} unless reading the screen mappings failed during its parse: that failure
   * is transient, so the next check must read them again rather than replay it.
   */
  private void remember(AliasSnapshot snapshot, ParseOutcome outcome) {
    lastParse.set(snapshot.readFailed() ? null : outcome);
  }

  private static AliasSnapshot aliasesOf(AliasSnapshot snapshot) {
    return snapshot.wasRead() ? snapshot : null;
  }

  private boolean aliasesUnchanged(AliasSnapshot aliases) {
    if (aliases == null) return true;
    try {
      return Objects.equals(aliases.mappings, currentScreenMappings());
    } catch (RuntimeException e) {
      return false;
    }
  }

  public ScreenKeyResolver getScreenKeyResolver() {
    return this.screenKeyResolver;
  }

  public Optional<InterceptResult> lastInterceptResult(Player player) {
    if (player == null) return Optional.empty();
    return Optional.ofNullable(lastInterceptResults.get(player.getUniqueId()));
  }

  public void reloadParser() {
    try {
      var newParser = buildParser(plugin);
      if (newParser != null) {
        publishParser(newParser);
      }
    } catch (Exception e) {
      if (plugin != null && plugin.getPluginLogger() != null) {
        plugin
            .getPluginLogger()
            .err("Failed to reload parser; retaining current parser: " + e.getMessage());
      }
    }
  }

  /**
   * Acquires the reload barrier before any player teardown is scheduled.
   *
   * <p>The monitor makes the gate transition atomic with the session-creation path. A prompt that
   * is already in the small hand-off between parsing and screen creation either completes that
   * hand-off before the barrier is acquired or is rejected before it can create screen state.
   *
   * @return {@code true} when this caller owns the barrier, or {@code false} when another reload is
   *     already in progress
   */
  public boolean beginReload() {
    synchronized (sessionLifecycleMonitor) {
      return reloadInProgress.compareAndSet(false, true);
    }
  }

  /** Releases the reload barrier after the complete reload attempt has finished. */
  public void endReload() {
    synchronized (sessionLifecycleMonitor) {
      reloadInProgress.set(false);
    }
  }

  /** Whether new prompt sessions are currently blocked by a configuration reload. */
  public boolean isReloadInProgress() {
    return reloadInProgress.get();
  }

  /**
   * Sends the reload-gate feedback when a new player session is rejected. The raw tagged command is
   * still rejected by the caller.
   */
  public boolean rejectIfReloading(Player player) {
    if (!reloadInProgress.get()) return false;
    try {
      player.sendMessage(
          plugin.getConfigLoader().getI18n().get("prompt.error.reload_in_progress", player));
    } catch (Exception e) {
      plugin.getPluginLogger().debug("Unable to send reload-gate feedback: " + e.getMessage());
    }
    return true;
  }

  /**
   * Runs the final session-to-screen hand-off while holding the same monitor used by the reload
   * barrier. This prevents a reload from being acquired between session acceptance and creation of
   * screen/timeout state.
   */
  public boolean runIfReloadNotInProgress(Runnable action) {
    synchronized (sessionLifecycleMonitor) {
      if (reloadInProgress.get()) return false;
      action.run();
      return true;
    }
  }

  /**
   * Parses a command line and, if it contains prompt tags, starts a new session for the player and
   * returns the parsed result.
   *
   * <p>Compatibility wrapper around {@link #interceptResult(Player, String)}.
   *
   * @return the parsed command with prompts, or empty if no prompts were found (or the command was
   *     rejected)
   */
  public Optional<ParsedCommand> intercept(Player player, String commandLine) {
    return interceptResult(player, commandLine).toOptional();
  }

  /**
   * Like {@link #intercept(Player, String)}, for a command line that a delegate command started.
   *
   * @param delegated whether {@code /consoledelegate} or {@code /playerdelegate} started this
   *     session; such a session skips the target's {@code promptpaper.use} check
   */
  public Optional<ParsedCommand> intercept(Player player, String commandLine, boolean delegated) {
    return interceptResult(player, commandLine, delegated).toOptional();
  }

  /**
   * Authoritative interception method that parses the command line, validates all preset
   * references, validator aliases, and screen keys fail-closed, and begins a new prompt session if
   * valid prompts are present.
   *
   * @param player the command sender
   * @param commandLine the raw or normalized command string
   * @return the typed outcome of the interception attempt
   */
  public InterceptResult interceptResult(Player player, String commandLine) {
    return interceptResult(player, commandLine, false);
  }

  /**
   * Like {@link #interceptResult(Player, String)}.
   *
   * @param delegated whether {@code /consoledelegate} or {@code /playerdelegate} started this
   *     session. Both are console-only, so the console wrote the command line and the target's
   *     {@code promptpaper.use} is not checked. Every other rejection still applies.
   */
  public InterceptResult interceptResult(Player player, String commandLine, boolean delegated) {
    return interceptResult(
        player, commandLine, delegated ? CommandOrigin.DELEGATE : CommandOrigin.SERVER);
  }

  /**
   * Like {@link #interceptResult(Player, String)}.
   *
   * @param origin who wrote the command line. The session keeps it, see {@link
   *     SessionInceptionArtifacts#origin()}. A {@link CommandOrigin#DELEGATE} skips the target's
   *     {@code promptpaper.use} check, because the console wrote the line.
   */
  public InterceptResult interceptResult(Player player, String commandLine, CommandOrigin origin) {
    if (rejectIfReloading(player) || (plugin != null && !plugin.isPluginActive())) {
      return recordLastResult(
          player,
          new InterceptResult.RejectedFailClosed("Configuration reload or shutdown in progress"));
    }
    var config =
        plugin != null && plugin.getConfigLoader() != null
            ? plugin.getConfigLoader().getConfig()
            : null;
    if (origin != CommandOrigin.DELEGATE
        && config != null
        && config.enablePermission()
        && !player.hasPermission("promptpaper.use")) {
      plugin
          .getPluginLogger()
          .debug(
              "Player " + player.getName() + " lacks promptpaper.use, skipping prompt intercept");
      return recordLastResult(player, InterceptResult.RejectedPermission.INSTANCE);
    }
    ParsedCommand parsed;
    try {
      parsed = parseCommand(commandLine);
    } catch (IllegalArgumentException e) {
      var safeMsg =
          C0_CONTROLS
              .matcher(e.getMessage() != null ? e.getMessage() : "malformed tag")
              .replaceAll("");
      if (safeMsg.length() > 128) safeMsg = safeMsg.substring(0, 128);
      plugin
          .getPluginLogger()
          .warn("Structural command parse failed for %s: %s", player.getName(), safeMsg);
      if (plugin.getConfigLoader() != null && plugin.getConfigLoader().getI18n() != null) {
        player.sendMessage(
            plugin.getConfigLoader().getI18n().get("prompt.error.malformed_tag", player));
      }
      return recordLastResult(
          player,
          new InterceptResult.RejectedFailClosed("Structural command parse failed: " + safeMsg));
    }

    var presetRegistry = plugin != null ? plugin.getPresetRegistry() : null;
    var presetSnapshot = presetRegistry != null ? presetRegistry.getSnapshot() : null;

    // Fail-fast: any unresolved preset ID or validator alias aborts the command flow.
    var missingPrompts = findMissingPromptPresets(parsed, presetSnapshot);
    var missingPostCmds = findMissingPostCommandPresets(parsed, presetSnapshot);
    parsed = applyPresetSanitize(parsed, presetSnapshot);
    var missingValidators = findMissingValidators(parsed, presetSnapshot);
    var missingGates = findMissingGatePresets(parsed, presetSnapshot);
    if (!missingPrompts.isEmpty()
        || !missingPostCmds.isEmpty()
        || !missingValidators.isEmpty()
        || !missingGates.isEmpty()) {
      failFastMissing(player, missingPrompts, missingPostCmds, missingValidators, missingGates);
      return recordLastResult(
          player, new InterceptResult.RejectedFailClosed("Missing presets or validators"));
    }

    // Fail-fast: validate every prompt tag key before session creation.
    var unresolvedKey = findUnresolvedScreenKey(parsed);
    if (unresolvedKey.isPresent()) {
      failFastUnresolvedKey(player, unresolvedKey.get());
      return recordLastResult(
          player,
          new InterceptResult.RejectedFailClosed(
              "Unresolved screen key: " + sanitizeKey(unresolvedKey.get())));
    }

    if (!parsed.hasPrompts()) {
      if (parsed.hasGates()) {
        var playerUuid = player != null ? String.valueOf(player.getUniqueId()) : "unknown";
        plugin
            .getPluginLogger()
            .warn(
                "Fail-fast: command from "
                    + playerUuid
                    + " contains approval gates with zero prompts; standalone gate execution is not supported");
        if (plugin.getConfigLoader() != null && plugin.getConfigLoader().getI18n() != null) {
          player.sendMessage(
              plugin.getConfigLoader().getI18n().get("command.error.missing_preset", player));
        }
        return recordLastResult(
            player,
            new InterceptResult.RejectedFailClosed(
                "Commands with approval gates but zero prompts are rejected fail-closed"));
      }
      plugin.getPluginLogger().debug("No prompts in command from " + player.getName());
      return recordLastResult(player, InterceptResult.NoPrompts.INSTANCE);
    }

    var followProblem = FollowRules.check(parsed, presetSnapshot, screenKeyResolver, origin);
    if (followProblem.isPresent()) {
      var problem = followProblem.get();
      plugin
          .getPluginLogger()
          .warn("Command from %s NOT executed: %s", player.getName(), problem.reason());
      if (plugin.getConfigLoader() != null && plugin.getConfigLoader().getI18n() != null) {
        player.sendMessage(plugin.getConfigLoader().getI18n().get(problem.messageKey(), player));
      }
      return recordLastResult(player, new InterceptResult.RejectedFailClosed(problem.reason()));
    }

    if (hasActiveSession(player) || hasActiveExecution(player) || hasActiveApprovalLease(player)) {
      plugin
          .getPluginLogger()
          .debug(
              "Player "
                  + player.getName()
                  + " already has an active session or execution, aborting new session");
      if (plugin.getConfigLoader() != null && plugin.getConfigLoader().getI18n() != null) {
        // A waiting initiator or a reserved approver is told so; a prompt session stays generic.
        var i18n = plugin.getConfigLoader().getI18n();
        player.sendMessage(
            hasActiveSession(player)
                ? i18n.get("prompt.error.session_active", player)
                : dev.cyr1en.promptpaper.approval.ApprovalNotices.busyMessage(plugin, player)
                    .orElseGet(() -> i18n.get("prompt.error.session_active", player)));
      }
      return recordLastResult(player, InterceptResult.RejectedActiveSession.INSTANCE);
    }

    var effectiveParsed = parsed;
    var templateSyntax =
        plugin != null
                && plugin.getConfigLoader() != null
                && plugin.getConfigLoader().getConfig() != null
            ? plugin.getConfigLoader().getConfig().templateSyntax()
            : TemplateSyntax.DEFAULT;
    var planDefinition = ExecutionPlanAdapter.fromParsedCommand(effectiveParsed, templateSyntax);

    long candidateIncarnation = sessionIncarnationSequence.incrementAndGet();
    var claimOpt =
        getEffectiveLeaseRegistry().acquirePrompt(player.getUniqueId(), candidateIncarnation);
    if (claimOpt.isEmpty()) {
      plugin
          .getPluginLogger()
          .debug(
              "Player "
                  + player.getName()
                  + " failed to acquire prompt interaction claim, aborting new session");
      if (plugin.getConfigLoader() != null && plugin.getConfigLoader().getI18n() != null) {
        player.sendMessage(
            plugin.getConfigLoader().getI18n().get("prompt.error.session_active", player));
      }
      return recordLastResult(player, InterceptResult.RejectedActiveSession.INSTANCE);
    }

    var accepted = new AtomicBoolean();
    boolean rejectedByReload;
    synchronized (sessionLifecycleMonitor) {
      rejectedByReload = reloadInProgress.get();
      if (!rejectedByReload && !hasActiveExecution(player)) {
        sessions.compute(
            player.getUniqueId(),
            (uuid, existing) -> {
              if (existing != null && existing.isActive()) return existing;
              accepted.set(true);
              sessionInceptionArtifacts.put(
                  uuid,
                  new SessionInceptionArtifacts(
                      candidateIncarnation,
                      0L,
                      planDefinition,
                      presetSnapshot != null ? presetSnapshot : PresetSnapshot.empty(),
                      List.copyOf(effectiveParsed.postCmds()),
                      origin));
              return PromptSession.start(uuid.toString(), effectiveParsed, candidateIncarnation);
            });
      }
    }
    if (rejectedByReload) {
      getEffectiveLeaseRegistry().releasePromptIfExact(player.getUniqueId(), candidateIncarnation);
      rejectIfReloading(player);
      return recordLastResult(
          player, new InterceptResult.RejectedFailClosed("Configuration reload in progress"));
    }
    if (!accepted.get()) {
      getEffectiveLeaseRegistry().releasePromptIfExact(player.getUniqueId(), candidateIncarnation);
      plugin
          .getPluginLogger()
          .debug(
              "Player "
                  + player.getName()
                  + " already has an active session, aborting new session");
      if (plugin.getConfigLoader() != null && plugin.getConfigLoader().getI18n() != null) {
        player.sendMessage(
            plugin.getConfigLoader().getI18n().get("prompt.error.session_active", player));
      }
      return recordLastResult(player, InterceptResult.RejectedActiveSession.INSTANCE);
    }
    plugin
        .getPluginLogger()
        .debug(
            "Intercepted "
                + effectiveParsed.promptTags().size()
                + " prompts for "
                + player.getName());
    return recordLastResult(player, new InterceptResult.Started(effectiveParsed));
  }

  private InterceptResult recordLastResult(Player player, InterceptResult result) {
    if (player != null && result != null) {
      lastInterceptResults.put(player.getUniqueId(), result);
    }
    return result;
  }

  /**
   * Overlays each preset prompt's sanitization and execution options onto its parsed tag before a
   * session starts. The parser defaults preset tags to {@code sanitize = true}, but the preset
   * definition is authoritative: a preset configured with {@code sanitize: false} must keep the
   * player's color codes intact. Commands without preset tags return the same parsed command object
   * unchanged.
   */
  ParsedCommand applyPresetSanitize(ParsedCommand parsed) {
    var snapshot =
        plugin != null && plugin.getPresetRegistry() != null
            ? plugin.getPresetRegistry().getSnapshot()
            : null;
    return applyPresetSanitize(parsed, snapshot);
  }

  ParsedCommand applyPresetSanitize(ParsedCommand parsed, PresetSnapshot snapshot) {
    if (parsed.promptTags().stream().noneMatch(PromptTag::isPreset)) return parsed;
    var adjustedTags =
        parsed.promptTags().stream()
            .map(
                tag -> {
                  if (!tag.isPreset()) return tag;
                  var definition = presetDefinition(tag.displayText(), snapshot);
                  var sanitize = definition != null ? definition.sanitize() : tag.sanitize();
                  var timeout = definition != null ? definition.timeout() : null;
                  var adjusted =
                      definition != null && definition.behavior() != null
                          ? definition.behavior().apply(tag, sanitize, timeout)
                          : withOptions(
                              tag,
                              sanitize,
                              timeout != null ? timeout : tag.timeout(),
                              tag.flags());
                  if (!(definition instanceof PlayerUiPrompt picker) || !picker.follow()) {
                    return adjusted;
                  }
                  var flags = new HashMap<>(adjusted.flags());
                  flags.put(PromptTag.FOLLOW_FLAG, "true");
                  return withOptions(adjusted, sanitize, adjusted.timeout(), flags);
                })
            .toList();
    return withPromptTags(parsed, adjustedTags);
  }

  private static PromptTag withOptions(
      PromptTag tag, boolean sanitize, Integer timeout, Map<String, String> flags) {
    return new PromptTag(
        tag.rawTag(),
        tag.key(),
        tag.filter(),
        tag.displayText(),
        sanitize,
        tag.validatorAlias(),
        tag.type(),
        tag.subTags(),
        tag.preset(),
        tag.title(),
        timeout,
        flags,
        tag.breakIf());
  }

  private static ParsedCommand withPromptTags(ParsedCommand parsed, List<PromptTag> promptTags) {
    return new ParsedCommand(
        parsed.templateCommand(),
        promptTags,
        parsed.postCmds(),
        parsed.preDispatchGates(),
        parsed.parserConfig(),
        parsed.rawTemplateCommand(),
        parsed.templateSpans());
  }

  /**
   * Whether the given command line contains at least one tag (prompt or PCM). Useful for callers
   * that need to distinguish "no tag form at all" from "had tag form but parsing returned empty for
   * some reason" — for example, the fail-fast path that must cancel the underlying command
   * dispatch.
   */
  public boolean commandHasTagForm(String commandLine) {
    return getParser().hasTagForm(commandLine);
  }

  /**
   * Whether the given command line contains at least one <b>preset reference</b> ({@code <@id>} or
   * {@code <!@id>}) or approval gate. The listener uses this to decide whether to cancel the {@link
   * org.bukkit.event.player.PlayerCommandPreprocessEvent} even when no prompt session was started —
   * the literal preset or gate tag must never reach the underlying command dispatcher.
   */
  public boolean hasPresetReferences(String commandLine) {
    if (!getParser().hasTagForm(commandLine)) return false;
    try {
      var parsed = parseCommand(commandLine);
      return parsed.promptTags().stream().anyMatch(PromptTag::isPreset)
          || parsed.postCmds().stream().anyMatch(PostCommandMeta::isPreset)
          || parsed.hasGates();
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /**
   * Whether parsing the given command line produces a structural parser error (e.g. invalid
   * timeout, exceeded tag limits).
   */
  public boolean hasStructuralParseError(String commandLine) {
    if (!getParser().hasTagForm(commandLine)) return false;
    try {
      parseCommand(commandLine);
      return false;
    } catch (IllegalArgumentException e) {
      return true;
    }
  }

  /**
   * Submits a single answer for the player's current prompt session.
   *
   * @return the completed session result if all prompts are now answered, or empty
   */
  public Optional<SessionResult> submit(Player player, String answer) {
    return updateSession(
        player, session -> session.submitAnswer(answer), "submit", "Answer accepted");
  }

  /**
   * Submit a batch of answers to the current prompt. The current prompt must be a compound tag with
   * the matching number of sub-answers. See {@link PromptSession#submitAnswers(List)} for the
   * size-validation rules.
   */
  public Optional<SessionResult> submitAnswers(Player player, List<String> answers) {
    return updateSession(
        player,
        session -> session.submitAnswers(answers),
        "submitAnswers",
        "Compound answers accepted");
  }

  /**
   * Submit a batch of answers to the current prompt with an explicit expected answer count. This is
   * the arity-aware entry point for dialog flows whose effective answer count is not derivable from
   * the parsed tag shape — JSON dialog presets may submit 0, 1, or N answers. Completion/finish
   * behavior mirrors {@link #submit(Player, String)}. See {@link PromptSession#submitAnswers(List,
   * int)} for the validation rules.
   *
   * @return the completed session result if all prompts are now answered, or empty
   */
  public Optional<SessionResult> submitAnswers(
      Player player, List<String> answers, int expectedCount) {
    return updateSession(
        player,
        session -> session.submitAnswers(answers, expectedCount),
        "submitAnswers(expected=" + expectedCount + ")",
        "Dialog answers accepted");
  }

  private Optional<SessionResult> updateSession(
      Player player,
      UnaryOperator<PromptSession> update,
      String operation,
      String acceptedMessage) {
    var found = new AtomicBoolean();
    var completed = new AtomicReference<SessionResult>();
    sessions.compute(
        player.getUniqueId(),
        (uuid, session) -> {
          if (session == null || !session.isActive()) return session;
          found.set(true);
          long priorIncarnation = session.incarnation();
          long priorGeneration = session.generation();
          var next = update.apply(session);
          if (next.isComplete()) {
            var result = next.finish();
            completed.set(result);
            getEffectiveLeaseRegistry().releasePromptIfExact(uuid, priorIncarnation);
            return null;
          }
          sessionInceptionArtifacts.computeIfPresent(
              uuid,
              (u, art) -> {
                if (art.incarnation() == priorIncarnation && art.generation() == priorGeneration) {
                  return art.withGeneration(next.generation());
                }
                return art;
              });
          return next;
        });
    if (!found.get()) {
      plugin
          .getPluginLogger()
          .debug("No active session for " + player.getName() + " on " + operation);
      return Optional.empty();
    }
    if (completed.get() != null) {
      plugin.getPluginLogger().debug("Session complete for " + player.getName());
      return Optional.of(completed.get());
    }
    var session = sessions.get(player.getUniqueId());
    plugin
        .getPluginLogger()
        .debug(
            acceptedMessage
                + " for "
                + player.getName()
                + ", "
                + (session != null ? session.remainingCount() : 0)
                + " remaining");
    return Optional.empty();
  }

  /** Returns the active session for a player, if one exists. */
  public Optional<PromptSession> getSession(Player player) {
    return Optional.ofNullable(sessions.get(player.getUniqueId()));
  }

  public ExecutionCoordinator getExecutionCoordinator() {
    if (executionCoordinator != null) return executionCoordinator;
    if (plugin != null && plugin.getExecutionCoordinator() != null) {
      return plugin.getExecutionCoordinator();
    }
    synchronized (this) {
      if (executionCoordinator == null) {
        var reg =
            executionRegistry != null
                ? executionRegistry
                : (plugin != null && plugin.getExecutionRegistry() != null
                    ? plugin.getExecutionRegistry()
                    : new ExecutionRegistry());
        var primaryDisp = new PaperPrimaryCommandDispatcher(plugin, scheduler);
        var actionDisp = new PaperImmediateActionDispatcher(plugin, scheduler);
        this.executionCoordinator =
            new ExecutionCoordinator(plugin, this, reg, primaryDisp, actionDisp);
      }
      return executionCoordinator;
    }
  }

  public void setExecutionCoordinator(ExecutionCoordinator executionCoordinator) {
    this.executionCoordinator = executionCoordinator;
  }

  /** Cancels the player's active session and dispatches on-cancel commands if present. */
  public void cancel(Player player, CancelReason reason) {
    cancel(player, reason, (DispatchContextSnapshot) null, CancellationMode.USER_ACTIONS);
  }

  /** Atomically cancels a session and dispatches its cancellation plan via ExecutionCoordinator. */
  public void cancel(Player player, CancelReason reason, DispatchContext dispatchContext) {
    cancel(
        player,
        reason,
        dispatchContext != null ? dispatchContext.toSnapshot() : null,
        CancellationMode.USER_ACTIONS);
  }

  /** Atomically cancels a session and dispatches its cancellation plan via ExecutionCoordinator. */
  public void cancel(
      Player player, CancelReason reason, DispatchContextSnapshot dispatchContextSnapshot) {
    cancel(player, reason, dispatchContextSnapshot, CancellationMode.USER_ACTIONS);
  }

  public void cancel(
      Player player, CancelReason reason, DispatchContext dispatchContext, CancellationMode mode) {
    cancel(player, reason, dispatchContext, mode, Map.of());
  }

  /**
   * As above, for a session in which players were picked.
   *
   * @param pickedPlayers who was picked in PlayerUI, by answer index
   */
  public void cancel(
      Player player,
      CancelReason reason,
      DispatchContext dispatchContext,
      CancellationMode mode,
      Map<Integer, PickedPlayer> pickedPlayers) {
    cancel(
        player,
        reason,
        dispatchContext != null ? dispatchContext.toSnapshot() : null,
        mode,
        pickedPlayers);
  }

  public void cancel(
      Player player,
      CancelReason reason,
      DispatchContextSnapshot dispatchContextSnapshot,
      CancellationMode mode) {
    cancel(player, reason, dispatchContextSnapshot, mode, Map.of());
  }

  private void cancel(
      Player player,
      CancelReason reason,
      DispatchContextSnapshot dispatchContextSnapshot,
      CancellationMode mode,
      Map<Integer, PickedPlayer> pickedPlayers) {
    if (player == null) return;
    UUID uuid = player.getUniqueId();

    if (mode == CancellationMode.DISCARD_ONLY
        || isReloadInProgress()
        || (plugin != null && !plugin.isPluginActive())) {
      var cancelledIncarnation = new AtomicLong(-1L);
      sessions.compute(
          uuid,
          (key, existing) -> {
            if (existing != null) {
              cancelledIncarnation.set(existing.incarnation());
            }
            return null;
          });
      sessionInceptionArtifacts.remove(uuid);
      lastInterceptResults.remove(uuid);
      if (cancelledIncarnation.get() >= 0) {
        getEffectiveLeaseRegistry().releasePromptIfExact(uuid, cancelledIncarnation.get());
      }
      var coordinator = getExecutionCoordinator();
      if (coordinator != null) {
        coordinator.cancel(uuid);
      }
      return;
    }

    var cancelledResult = new AtomicReference<SessionResult>();
    var cancelledIncarnation = new AtomicLong(-1L);
    var cancelledGeneration = new AtomicLong(-1L);
    sessions.compute(
        player.getUniqueId(),
        (u, session) -> {
          if (session == null || !session.isActive()) return session;
          cancelledIncarnation.set(session.incarnation());
          cancelledGeneration.set(session.generation());
          var cancelled = session.cancel(reason);
          if (cancelled.isCancelled()) {
            var result = cancelled.finish();
            cancelledResult.set(result);
            getEffectiveLeaseRegistry().releasePromptIfExact(u, session.incarnation());
          }
          return null;
        });
    if (cancelledResult.get() == null) {
      plugin.getPluginLogger().debug("No session to cancel for " + player.getName());
      return;
    }
    plugin
        .getPluginLogger()
        .debug("Session cancelled for " + player.getName() + " reason=" + reason);

    long inc = cancelledIncarnation.get();
    long gen = cancelledGeneration.get();
    var artifactsOpt = takeInceptionArtifacts(player.getUniqueId(), inc, gen);
    if (artifactsOpt.isEmpty()) {
      var safePlayer =
          player != null ? C0_CONTROLS.matcher(player.getName()).replaceAll("") : "unknown";
      if (safePlayer.length() > 64) safePlayer = safePlayer.substring(0, 64);
      plugin
          .getPluginLogger()
          .warn(
              "Missing or mismatched inception artifacts for cancelled session of "
                  + safePlayer
                  + " (inc="
                  + inc
                  + ", gen="
                  + gen
                  + "); failing closed with no on-cancel PCM dispatch");
      return;
    }

    var artifacts = artifactsOpt.get();
    var snapshot = artifacts.presetSnapshot();
    List<PostCommandMeta> pcms = artifacts.originalPostCommands();

    var completion =
        InputCompletion.of(
                player.getUniqueId(),
                inc,
                gen,
                cancelledResult.get(),
                artifacts.planDefinition(),
                snapshot,
                dispatchContextSnapshot != null
                    ? dispatchContextSnapshot
                    : DispatchContextSnapshot.player(),
                pcms)
            .withPickedPlayers(pickedPlayers);

    var coordinator = getExecutionCoordinator();
    if (coordinator != null) {
      coordinator.coordinateCancellation(player, completion);
    }
  }

  /** Cancels all active sessions (e.g. during plugin shutdown). */
  public void cancelAll() {
    cancelAll(CancellationMode.DISCARD_ONLY);
  }

  public void cancelAll(CancellationMode mode) {
    var snapshot = new ArrayList<>(sessions.keySet());
    for (var uuid : snapshot) {
      var player = plugin.getServer().getPlayer(uuid);
      if (player == null) {
        discard(uuid);
        continue;
      }
      try {
        if (mode == CancellationMode.DISCARD_ONLY) {
          discard(uuid);
        } else {
          var task =
              player
                  .getScheduler()
                  .run(
                      plugin,
                      scheduledTask ->
                          cancel(player, CancelReason.MANUAL, (DispatchContextSnapshot) null, mode),
                      () -> discard(uuid));
          if (task == null) discard(uuid);
        }
      } catch (Throwable t) {
        plugin.getPluginLogger().debug("Unable to cancel session for retired player " + uuid);
        discard(uuid);
      }
    }
  }

  /** Drops session state without dispatching cancellation PCMs. */
  public void discard(UUID uuid) {
    if (uuid != null) {
      var s = sessions.remove(uuid);
      sessionInceptionArtifacts.remove(uuid);
      lastInterceptResults.remove(uuid);
      if (s != null) {
        getEffectiveLeaseRegistry().releasePromptIfExact(uuid, s.incarnation());
      }
    }
  }

  /** Drops all session state without invoking player-affine work. */
  public void discardAll() {
    for (var entry : sessions.entrySet()) {
      getEffectiveLeaseRegistry()
          .releasePromptIfExact(entry.getKey(), entry.getValue().incarnation());
    }
    sessions.clear();
    sessionInceptionArtifacts.clear();
    lastInterceptResults.clear();
  }

  /**
   * Atomically takes and removes the captured session inception artifacts for the given player
   * UUID, verifying that the stored artifacts match the expected incarnation.
   *
   * @param uuid player UUID
   * @param expectedIncarnation expected session incarnation
   * @return optional containing the inception artifacts, or empty if absent or mismatched
   */
  public Optional<SessionInceptionArtifacts> takeInceptionArtifacts(
      UUID uuid, long expectedIncarnation) {
    return takeInceptionArtifacts(uuid, expectedIncarnation, -1L);
  }

  /**
   * Atomically takes and removes the captured session inception artifacts for the given player
   * UUID, verifying that the stored artifacts match the expected incarnation and generation.
   *
   * @param uuid player UUID
   * @param expectedIncarnation expected session incarnation
   * @param expectedGeneration expected session generation (or negative to ignore generation)
   * @return optional containing the inception artifacts, or empty if absent or mismatched
   */
  public Optional<SessionInceptionArtifacts> takeInceptionArtifacts(
      UUID uuid, long expectedIncarnation, long expectedGeneration) {
    if (uuid == null) return Optional.empty();
    var taken = new AtomicReference<SessionInceptionArtifacts>();
    sessionInceptionArtifacts.compute(
        uuid,
        (key, existing) -> {
          if (existing != null
              && existing.incarnation() == expectedIncarnation
              && (expectedGeneration < 0 || existing.generation() == expectedGeneration)) {
            taken.set(existing);
            return null;
          }
          return existing;
        });
    return Optional.ofNullable(taken.get());
  }

  /**
   * Looks up the captured session inception artifacts for the given player UUID without removing.
   *
   * @param uuid player UUID
   * @return optional containing the inception artifacts, or empty if not found
   */
  public Optional<SessionInceptionArtifacts> getInceptionArtifacts(UUID uuid) {
    if (uuid == null) return Optional.empty();
    return Optional.ofNullable(sessionInceptionArtifacts.get(uuid));
  }

  /** Who wrote the command line that the player is answering prompts for. */
  public CommandOrigin originOf(Player player) {
    return getInceptionArtifacts(player.getUniqueId())
        .map(SessionInceptionArtifacts::origin)
        .orElse(CommandOrigin.SERVER);
  }

  /**
   * Looks up the captured session inception artifacts for the given player UUID and expected
   * incarnation without removing.
   *
   * @param uuid player UUID
   * @param expectedIncarnation expected session incarnation
   * @return optional containing the inception artifacts, or empty if absent or mismatched
   */
  public Optional<SessionInceptionArtifacts> getInceptionArtifacts(
      UUID uuid, long expectedIncarnation) {
    return getInceptionArtifacts(uuid, expectedIncarnation, -1L);
  }

  /**
   * Looks up the captured session inception artifacts for the given player UUID, expected
   * incarnation, and expected generation without removing.
   *
   * @param uuid player UUID
   * @param expectedIncarnation expected session incarnation
   * @param expectedGeneration expected session generation (or negative to ignore generation)
   * @return optional containing the inception artifacts, or empty if absent or mismatched
   */
  public Optional<SessionInceptionArtifacts> getInceptionArtifacts(
      UUID uuid, long expectedIncarnation, long expectedGeneration) {
    if (uuid == null) return Optional.empty();
    var artifacts = sessionInceptionArtifacts.get(uuid);
    if (artifacts != null
        && artifacts.incarnation() == expectedIncarnation
        && (expectedGeneration < 0 || artifacts.generation() == expectedGeneration)) {
      return Optional.of(artifacts);
    }
    return Optional.empty();
  }

  /** Completed and cancelled sessions are removed as part of their atomic update. */
  public int activeSessionCount() {
    return sessions.size();
  }

  /** Returns whether the player has an active (non-complete, non-cancelled) session. */
  public boolean hasActiveSession(Player player) {
    var session = sessions.get(player.getUniqueId());
    return session != null && session.isActive();
  }

  /** Returns whether an active execution exists in the execution registry for the player. */
  public boolean hasActiveExecution(Player player) {
    if (player == null) return false;
    return hasActiveExecution(player.getUniqueId());
  }

  /** Returns whether an active execution exists in the execution registry for the UUID. */
  public boolean hasActiveExecution(UUID uuid) {
    if (uuid == null) return false;
    var reg =
        executionRegistry != null
            ? executionRegistry
            : (plugin != null ? plugin.getExecutionRegistry() : null);
    return reg != null && reg.hasActiveExecution(uuid);
  }

  /** Returns whether an active approval interaction lease exists for the player. */
  public boolean hasActiveApprovalLease(Player player) {
    if (player == null) return false;
    return hasActiveApprovalLease(player.getUniqueId());
  }

  /** Returns whether an active approval interaction lease exists for the UUID. */
  public boolean hasActiveApprovalLease(UUID uuid) {
    if (uuid == null) return false;
    var reg =
        leaseRegistry != null
            ? leaseRegistry
            : (plugin != null && plugin.getApprovalCoordinator() != null
                ? plugin.getApprovalCoordinator().getLeaseRegistry()
                : null);
    return reg != null && reg.isLeased(uuid);
  }

  // Preset validation (fail-fast)

  /** Resolve against the captured generation, using the live registry only without a snapshot. */
  private PromptDefinition presetDefinition(String id, PresetSnapshot snapshot) {
    if (snapshot != null) return snapshot.getPrompt(id).orElse(null);
    var registry = plugin != null ? plugin.getPresetRegistry() : null;
    return registry != null ? registry.getPrompt(id).orElse(null) : null;
  }

  private List<String> findMissingPromptPresets(ParsedCommand parsed, PresetSnapshot snapshot) {
    return parsed.promptTags().stream()
        .filter(PromptTag::isPreset)
        .map(PromptTag::displayText)
        .filter(id -> presetDefinition(id, snapshot) == null)
        .toList();
  }

  /**
   * Returns the list of preset post-command ids that appear in {@code parsed} but are not
   * registered in the plugin's {@code PresetRegistry}. Order matches the order of occurrence in the
   * parsed command.
   */
  private List<String> findMissingPostCommandPresets(
      ParsedCommand parsed, PresetSnapshot snapshot) {
    var registry = plugin != null ? plugin.getPresetRegistry() : null;
    return parsed.postCmds().stream()
        .filter(PostCommandMeta::isPreset)
        .map(PostCommandMeta::command)
        .filter(
            id ->
                snapshot != null
                    ? snapshot.getPostCommand(id).isEmpty()
                        && snapshot.getConditionalPostCommand(id).isEmpty()
                    : registry == null
                        || (registry.getPostCommand(id).isEmpty()
                            && registry.getConditionalPostCommand(id).isEmpty()))
        .toList();
  }

  private List<String> findMissingGatePresets(ParsedCommand parsed, PresetSnapshot snapshot) {
    if (parsed == null
        || parsed.preDispatchGates() == null
        || parsed.preDispatchGates().isEmpty()) {
      return List.of();
    }
    var missing = new ArrayList<String>();
    for (var gate : parsed.preDispatchGates()) {
      if (gate instanceof PreDispatchGateSpec.Approval approval) {
        String id = approval.presetId();
        boolean found = snapshot != null && snapshot.getApprovalGate(id).isPresent();
        if (!found) {
          missing.add(id);
        }
      }
    }
    return missing;
  }

  /**
   * Returns the list of validator aliases that appear in {@code parsed} but are not configured in
   * {@code Input-Validation}. Order matches occurrence order.
   */
  private List<String> findMissingValidators(ParsedCommand parsed, PresetSnapshot snapshot) {
    var configLoader = plugin.getConfigLoader();
    if (configLoader == null) return List.of();
    var validators = configLoader.snapshot().validators();
    var missing = new ArrayList<String>();
    for (var tag : parsed.promptTags()) {
      if (tag.isPreset()) {
        var definition = presetDefinition(tag.displayText(), snapshot);
        if (definition != null) {
          for (var alias : definition.validatorAliases()) {
            checkMissingValidator(alias, validators, missing);
          }
          continue;
        }
      }
      checkMissingValidator(tag.validatorAlias(), validators, missing);
      for (var subTag : tag.subTags()) {
        if (!Objects.equals(subTag.validatorAlias(), tag.validatorAlias())) {
          checkMissingValidator(subTag.validatorAlias(), validators, missing);
        }
      }
    }
    return missing;
  }

  private void checkMissingValidator(String alias, ValidatorSet validators, List<String> missing) {
    if (alias != null && !alias.isBlank() && !validators.has(alias)) {
      missing.add(alias);
    }
  }

  /**
   * Logs a severe warning to the console and sends a localized error message to the player when a
   * command references one or more unknown preset ids or validator aliases. Per the spec, the
   * command must not be executed and the player must be told why.
   */
  private void failFastMissing(
      Player player,
      List<String> missingPrompts,
      List<String> missingPostCmds,
      List<String> missingValidators,
      List<String> missingGates) {
    var all = new ArrayList<String>();
    if (!missingPrompts.isEmpty()) {
      all.add("prompts=" + sanitizeLogIdentifiers(missingPrompts));
    }
    if (!missingPostCmds.isEmpty()) {
      all.add("post-commands=" + sanitizeLogIdentifiers(missingPostCmds));
    }
    if (!missingValidators.isEmpty()) {
      all.add("validators=" + sanitizeLogIdentifiers(missingValidators));
    }
    if (!missingGates.isEmpty()) {
      all.add("gates=" + sanitizeLogIdentifiers(missingGates));
    }
    var summary = String.join(", ", all);
    if (summary.length() > MAX_SUMMARY_LENGTH) {
      summary = summary.substring(0, MAX_SUMMARY_LENGTH);
    }
    var playerUuid = player != null ? String.valueOf(player.getUniqueId()) : "unknown";
    plugin
        .getPluginLogger()
        .err(
            "Fail-fast: command from %s references unknown element(s) [%s] — command NOT executed.",
            playerUuid, summary);
    var i18n = plugin.getConfigLoader().getI18n();
    if (!missingValidators.isEmpty()
        && missingPrompts.isEmpty()
        && missingPostCmds.isEmpty()
        && missingGates.isEmpty()) {
      player.sendMessage(i18n.get("command.error.missing_validator", player));
    } else {
      player.sendMessage(i18n.get("command.error.missing_preset", player));
      explainSharedPresets();
    }
  }

  /** A preset may be missing because it is in the proxy's file. */
  private void explainSharedPresets() {
    var registry = plugin.getPresetRegistry();
    switch (registry == null ? null : registry.sharedStatus()) {
      case OWN_SYNTAX, MISSING, REFUSED ->
          plugin
              .getPluginLogger()
              .warn(
                  "This server does not use the proxy's current presets.json, which may have it."
                      + " /cmdp doctor says why.");
      case null, default -> {}
    }
  }

  private static String sanitizeLogIdentifier(String id) {
    if (id == null) return "";
    var clean = C0_CONTROLS.matcher(id).replaceAll("");
    if (clean.length() > MAX_ID_LENGTH) {
      clean = clean.substring(0, MAX_ID_LENGTH);
    }
    // Only logged, and log text is literal: escaping tags would show the backslashes.
    return clean;
  }

  private static List<String> sanitizeLogIdentifiers(List<String> ids) {
    if (ids == null || ids.isEmpty()) return List.of();
    var result = new ArrayList<String>(ids.size());
    for (var id : ids) {
      result.add(sanitizeLogIdentifier(id));
    }
    return result;
  }

  private Optional<String> findUnresolvedScreenKey(ParsedCommand parsed) {
    if (screenKeyResolver == null) return Optional.empty();
    for (var tag : parsed.promptTags()) {
      if (tag.isPreset()) continue;
      var resolution = screenKeyResolver.resolve(tag.key());
      if (resolution.isUnresolved()) {
        return Optional.of(tag.key());
      }
      if (tag.isCompound()) {
        for (var subTag : tag.subTags()) {
          if (subTag.isPreset()) continue;
          var subResolution = screenKeyResolver.resolve(subTag.key());
          if (subResolution.isUnresolved()) {
            return Optional.of(subTag.key());
          }
        }
      }
    }
    return Optional.empty();
  }

  private void failFastUnresolvedKey(Player player, String rawKey) {
    var safeKey = sanitizeKey(rawKey);
    var safePlayer =
        player != null ? C0_CONTROLS.matcher(player.getName()).replaceAll("") : "unknown";
    if (safePlayer.length() > 64) safePlayer = safePlayer.substring(0, 64);
    plugin
        .getPluginLogger()
        .warn(
            "Fail-fast: command from %s references unknown screen key [%s] — command NOT executed.",
            safePlayer, safeKey);
    if (plugin.getConfigLoader() != null && plugin.getConfigLoader().getI18n() != null) {
      player.sendMessage(
          plugin.getConfigLoader().getI18n().get("command.error.missing_preset", player));
    }
  }

  private static String sanitizeKey(String key) {
    if (key == null) return "";
    var clean = C0_CONTROLS.matcher(key).replaceAll("");
    return clean.length() > MAX_ID_LENGTH ? clean.substring(0, MAX_ID_LENGTH) : clean;
  }
}

package dev.cyr1en.promptpaper.hook;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.hook.capability.AnvilPresentationProvider;
import dev.cyr1en.promptpaper.hook.capability.BedrockAnvilService;
import dev.cyr1en.promptpaper.hook.capability.PlaceholderProvider;
import dev.cyr1en.promptpaper.hook.capability.PlaceholderService;
import dev.cyr1en.promptpaper.hook.capability.PlayerFilterService;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.hook.capability.VanishService;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter;
import dev.cyr1en.promptpaper.util.PluginLogger;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;

/**
 * Transactional lifecycle manager and capability registry for external plugin hooks.
 *
 * <p>Guarantees:
 *
 * <ul>
 *   <li>Lazy activation: optional plugin classes are loaded only after target-plugin and
 *       precondition checks pass.
 *   <li>Transactional rollback: declining ({@code false}) or throwing during activation immediately
 *       closes the hook's {@link ResourceScope} (unregistering listeners and closing external
 *       handles) without exposing the hook.
 *   <li>Folia-safe reads: every capability query reads from an immutable {@code volatile} {@link
 *       HookSnapshot}.
 *   <li>Dynamic detach: {@link #onPluginDisable(String)} atomically unpublishes hooks targeting a
 *       disabling plugin and closes their scopes.
 *   <li>Idempotent shutdown: {@link #disableAll()} clears the snapshot immediately and runs each
 *       hook's scope teardown at most once, in reverse activation order.
 * </ul>
 */
public class HookManager {

  private enum LifecycleState {
    UNINITIALIZED,
    ACTIVE,
    DISABLED
  }

  private record ActiveHook(
      HookDescriptor descriptor,
      ResourceScope scope,
      Map<Class<?>, List<Object>> capabilities,
      List<CacheFilter> filters) {}

  private final CommandPrompter plugin;
  private final List<HookDescriptor> descriptors;
  private final List<Pattern> reservedFilterPatterns;
  private final Predicate<String> pluginEnabledCheck;
  private final BiConsumer<Listener, CommandPrompter> listenerRegistrar;
  private final Consumer<Listener> listenerUnregistrar;

  private final Object lifecycleLock = new Object();
  private final Map<String, ActiveHook> activeHooks = new LinkedHashMap<>();
  private final List<Runnable> changeListeners = new CopyOnWriteArrayList<>();
  private LifecycleState state = LifecycleState.UNINITIALIZED;
  private volatile HookSnapshot snapshot;

  private final PlaceholderService placeholderService;
  private final VanishService vanishService;
  private final BedrockAnvilService bedrockAnvilService;
  private final PlayerFilterService playerFilterService;

  public HookManager(CommandPrompter plugin, List<HookDescriptor> descriptors) {
    this(
        plugin,
        descriptors,
        name -> Bukkit.getPluginManager().isPluginEnabled(name),
        (listener, owner) -> Bukkit.getPluginManager().registerEvents(listener, owner),
        HandlerList::unregisterAll);
  }

  public HookManager(
      CommandPrompter plugin,
      List<HookDescriptor> descriptors,
      Predicate<String> pluginEnabledCheck,
      BiConsumer<Listener, CommandPrompter> listenerRegistrar,
      Consumer<Listener> listenerUnregistrar) {
    this.plugin = plugin;
    this.descriptors = List.copyOf(Objects.requireNonNull(descriptors, "descriptors"));
    var seenIds = new java.util.HashSet<String>(this.descriptors.size());
    for (var descriptor : this.descriptors) {
      var id = descriptor.id();
      if (!seenIds.add(id)) {
        throw new IllegalArgumentException("Duplicate hook descriptor ID: " + id);
      }
    }
    this.reservedFilterPatterns = collectReservedPatterns(this.descriptors);
    this.pluginEnabledCheck = Objects.requireNonNull(pluginEnabledCheck, "pluginEnabledCheck");
    this.listenerRegistrar = Objects.requireNonNull(listenerRegistrar, "listenerRegistrar");
    this.listenerUnregistrar = Objects.requireNonNull(listenerUnregistrar, "listenerUnregistrar");
    this.snapshot = HookSnapshot.empty(this.reservedFilterPatterns);

    this.placeholderService =
        new PlaceholderService(
            () -> snapshot.firstProvider(PlaceholderProvider.class),
            this::pluginLogger,
            this::fallbackLogger);
    this.vanishService =
        new VanishService(() -> snapshot.providers(VanishProvider.class), this::pluginLogger);
    this.bedrockAnvilService =
        new BedrockAnvilService(
            () -> snapshot.providers(AnvilPresentationProvider.class), this::pluginLogger);
    this.playerFilterService =
        new PlayerFilterService(() -> snapshot.filters(), () -> snapshot.reservedFilterPatterns());
  }

  /** Creates a lightweight, mutable {@link TestHookManager} for unit tests without Bukkit mocks. */
  public static TestHookManager forTesting() {
    return new TestHookManager(null);
  }

  /**
   * Creates a {@link TestHookManager} wired to a plugin's logger for warning/logging assertions.
   */
  public static TestHookManager forTesting(CommandPrompter plugin) {
    return new TestHookManager(plugin);
  }

  /**
   * Evaluates and activates all configured hook descriptors in declaration order. Subsequent calls
   * after the first initialization (or after {@link #disableAll()}) are no-ops.
   */
  public void enableAll() {
    boolean notify = false;
    synchronized (lifecycleLock) {
      if (state != LifecycleState.UNINITIALIZED) {
        debug("Hooks already initialized (state=" + state + "); keeping existing state");
        return;
      }
      state = LifecycleState.ACTIVE;
      debug("Initializing hooks...");
      boolean changed = false;
      for (var descriptor : descriptors) {
        if (state != LifecycleState.ACTIVE) {
          break;
        }
        if (activateDescriptor(descriptor)) {
          changed = true;
        }
      }
      if (state == LifecycleState.ACTIVE) {
        publishSnapshotLocked();
        debug("Hooks initialized: " + activeHooks.size() + "/" + descriptors.size() + " active");
        notify = changed;
      }
    }
    if (notify) notifyChangeListeners();
  }

  private boolean activateDescriptor(HookDescriptor descriptor) {
    var id = descriptor.id();
    for (var blocker : descriptor.skipIfActive()) {
      if (activeHooks.containsKey(blocker)) {
        debug("Skipping hook " + id + ": superseded by active hook " + blocker);
        return false;
      }
    }
    if (descriptor.targetPlugin().isPresent()) {
      var target = descriptor.targetPlugin().get();
      if (!pluginEnabledCheck.test(target)) {
        debug("Skipping hook " + id + ": " + target + " not enabled");
        return false;
      }
    }
    try {
      if (!descriptor.precondition().test(plugin)) {
        debug("Skipping hook " + id + ": precondition not met");
        return false;
      }
    } catch (ServiceConfigurationError | LinkageError | Exception e) {
      logHookFailure(id, e);
      return false;
    }

    var scope = new ResourceScope(failure -> logHookFailure(id, failure));
    var ctx = new HookContext(this, plugin, id, scope, listenerRegistrar, listenerUnregistrar);
    try {
      // Publish partial snapshot before activating so ctx.isActive / ctx.hasCapability reflect
      // higher-priority hooks enabled earlier in this loop.
      publishSnapshotLocked();
      boolean activated = descriptor.activator().activate(ctx);
      if (state != LifecycleState.ACTIVE) {
        scope.close();
        debug("Hook " + id + " aborted because shutdown occurred during activation");
        return false;
      }
      if (!activated) {
        scope.close();
        debug("Hook " + id + " declined activation");
        return false;
      }
      if (scope.isClosed()) {
        debug("Hook " + id + " deactivated during activation");
        return false;
      }
      activeHooks.put(id, new ActiveHook(descriptor, scope, ctx.capabilities(), ctx.filters()));
      info(" \u2713 " + id + " hooked");
      return true;
    } catch (ServiceConfigurationError | LinkageError | Exception e) {
      scope.close();
      logHookFailure(id, e);
      return false;
    }
  }

  /**
   * Detaches all active hooks targeting {@code pluginName}, unpublishing them atomically before
   * closing their {@link ResourceScope}s in reverse order.
   */
  public void onPluginDisable(String pluginName) {
    if (pluginName == null || pluginName.isBlank()) return;
    List<ActiveHook> detached = new ArrayList<>();
    synchronized (lifecycleLock) {
      if (state != LifecycleState.ACTIVE) return;
      var idsToDetach =
          activeHooks.values().stream()
              .filter(
                  hook -> hook.descriptor().targetPlugin().map(pluginName::equals).orElse(false))
              .map(hook -> hook.descriptor().id())
              .toList();
      if (idsToDetach.isEmpty()) return;
      for (var id : idsToDetach) {
        var removed = activeHooks.remove(id);
        if (removed != null) detached.add(removed);
      }
      publishSnapshotLocked();
    }
    for (var hook : detached.reversed()) {
      debug(
          "Detaching hook "
              + hook.descriptor().id()
              + " (target plugin "
              + pluginName
              + " disabled)");
      hook.scope().close();
    }
    notifyChangeListeners();
  }

  /**
   * Detaches a single hook by id (e.g. when a multi-phase hook fails asynchronously), unpublishing
   * it atomically and closing its {@link ResourceScope}.
   */
  public void deactivate(String hookId) {
    if (hookId == null) return;
    ActiveHook removed;
    synchronized (lifecycleLock) {
      removed = activeHooks.remove(hookId);
      if (removed == null) return;
      publishSnapshotLocked();
    }
    removed.scope().close();
    notifyChangeListeners();
  }

  /**
   * Disables all active hooks in reverse registration order, clears the active snapshot
   * immediately, and unregisters every tracked listener and cleanup handle. Strictly idempotent.
   */
  public void disableAll() {
    List<ActiveHook> toDisable;
    synchronized (lifecycleLock) {
      if (state == LifecycleState.DISABLED) return;
      state = LifecycleState.DISABLED;
      debug("Disabling all hooks...");
      toDisable = new ArrayList<>(activeHooks.values());
      activeHooks.clear();
      snapshot = HookSnapshot.empty(reservedFilterPatterns);
    }
    for (var hook : toDisable.reversed()) {
      hook.scope().close();
    }
    if (!toDisable.isEmpty()) notifyChangeListeners();
  }

  /** Registers a listener invoked whenever active hooks change (activation, detach, or disable). */
  public void addChangeListener(Runnable listener) {
    changeListeners.add(Objects.requireNonNull(listener, "listener"));
  }

  public PlaceholderService placeholders() {
    return placeholderService;
  }

  public VanishService vanish() {
    return vanishService;
  }

  public BedrockAnvilService bedrockAnvil() {
    return bedrockAnvilService;
  }

  public PlayerFilterService filters() {
    return playerFilterService;
  }

  public <T> List<T> providers(Class<T> capabilityType) {
    return snapshot.providers(capabilityType);
  }

  public <T> Optional<T> firstProvider(Class<T> capabilityType) {
    return snapshot.firstProvider(capabilityType);
  }

  public boolean isActive(String hookId) {
    return snapshot.isActive(hookId);
  }

  public Set<String> activeHookIds() {
    return snapshot.activeHookIds();
  }

  public List<HookDescriptor> descriptors() {
    return descriptors;
  }

  protected void publishSnapshot(HookSnapshot newSnapshot) {
    this.snapshot = newSnapshot;
  }

  protected HookSnapshot currentSnapshot() {
    return this.snapshot;
  }

  private void publishSnapshotLocked() {
    var capabilities = new LinkedHashMap<Class<?>, List<Object>>();
    var filters = new ArrayList<CacheFilter>();
    for (var active : activeHooks.values()) {
      active
          .capabilities()
          .forEach(
              (type, impls) ->
                  capabilities.computeIfAbsent(type, k -> new ArrayList<>()).addAll(impls));
      filters.addAll(active.filters());
    }
    this.snapshot =
        new HookSnapshot(activeHooks.keySet(), capabilities, filters, reservedFilterPatterns);
  }

  private void notifyChangeListeners() {
    for (var listener : changeListeners) {
      try {
        listener.run();
      } catch (RuntimeException e) {
        debug("Hook change listener failed: " + e.getMessage());
      }
    }
  }

  private static List<Pattern> collectReservedPatterns(List<HookDescriptor> descriptors) {
    var patterns = new ArrayList<Pattern>();
    for (var descriptor : descriptors) {
      for (var key : descriptor.reservedFilters()) {
        patterns.add(key.pattern());
      }
    }
    return List.copyOf(patterns);
  }

  private PluginLogger pluginLogger() {
    return plugin != null ? plugin.getPluginLogger() : null;
  }

  private Logger fallbackLogger() {
    return plugin != null ? plugin.getLogger() : null;
  }

  private void debug(String msg) {
    var logger = pluginLogger();
    if (logger != null) logger.debug(msg);
  }

  private void info(String msg) {
    var logger = pluginLogger();
    if (logger != null) logger.info(msg);
  }

  private void logHookFailure(String id, Throwable failure) {
    var root =
        failure instanceof InvocationTargetException ite && ite.getCause() != null
            ? ite.getCause()
            : failure;
    var message = root.getMessage();
    var detail =
        message == null || message.isBlank()
            ? root.getClass().getSimpleName()
            : root.getClass().getSimpleName() + ": " + message;
    var logger = pluginLogger();
    if (logger != null) {
      logger.err("Skipping hook " + id + ": " + detail);
    }
  }

  /**
   * Mutable test double for {@link HookManager} that lets unit tests bind capability lambdas and
   * filters directly without Mockito hook stubs, private-field reflection, or static Bukkit mocks.
   */
  public static final class TestHookManager extends HookManager {
    private final Map<Class<?>, List<Object>> testCapabilities = new LinkedHashMap<>();
    private final List<CacheFilter> testFilters = new ArrayList<>();
    private final List<Pattern> testReserved = new ArrayList<>();

    TestHookManager(CommandPrompter plugin) {
      super(plugin, List.of(), name -> false, (l, p) -> {}, l -> {});
    }

    /** Appends a capability provider implementation and republishes the snapshot. */
    public <T> TestHookManager with(Class<T> capabilityType, T implementation) {
      Objects.requireNonNull(capabilityType, "capabilityType");
      Objects.requireNonNull(implementation, "implementation");
      testCapabilities.computeIfAbsent(capabilityType, k -> new ArrayList<>()).add(implementation);
      republish();
      return this;
    }

    /** Replaces all providers for {@code capabilityType} with {@code implementation}. */
    public <T> TestHookManager replace(Class<T> capabilityType, T implementation) {
      Objects.requireNonNull(capabilityType, "capabilityType");
      Objects.requireNonNull(implementation, "implementation");
      var list = new ArrayList<Object>();
      list.add(implementation);
      testCapabilities.put(capabilityType, list);
      republish();
      return this;
    }

    /** Removes all providers for {@code capabilityType}. */
    public TestHookManager clear(Class<?> capabilityType) {
      testCapabilities.remove(capabilityType);
      republish();
      return this;
    }

    /** Adds a live {@link CacheFilter} to {@link #filters()}. */
    public TestHookManager withFilter(CacheFilter filter) {
      testFilters.add(Objects.requireNonNull(filter, "filter"));
      republish();
      return this;
    }

    /** Adds reserved filter patterns (representing unavailable hooks) to {@link #filters()}. */
    public TestHookManager withReservedFilters(Pattern... patterns) {
      testReserved.addAll(List.of(patterns));
      republish();
      return this;
    }

    /** Adds reserved filter keys (representing unavailable hooks) to {@link #filters()}. */
    public TestHookManager withReservedFilters(FilterKey... keys) {
      for (var key : keys) testReserved.add(key.pattern());
      republish();
      return this;
    }

    private void republish() {
      publishSnapshot(new HookSnapshot(Set.of(), testCapabilities, testFilters, testReserved));
    }
  }
}

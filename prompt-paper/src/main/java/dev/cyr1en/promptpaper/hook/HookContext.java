package dev.cyr1en.promptpaper.hook;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter;
import dev.cyr1en.promptpaper.screen.playerui.Viewer;
import dev.cyr1en.promptpaper.util.PluginLogger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;

/**
 * Transactional activation context passed to {@link HookActivator#activate}. Everything registered
 * here (capabilities, Bukkit listeners, filters, and {@link AutoCloseable} resources) is scoped to
 * this hook's lifetime and automatically rolled back or released on failure, target-plugin disable,
 * or shutdown.
 */
public final class HookContext {

  private final HookManager manager;
  private final CommandPrompter plugin;
  private final String hookId;
  private final ResourceScope scope;
  private final BiConsumer<Listener, CommandPrompter> listenerRegistrar;
  private final Consumer<Listener> listenerUnregistrar;
  private final Map<Class<?>, List<Object>> capabilities = new LinkedHashMap<>();
  private final List<CacheFilter> filters = new ArrayList<>();

  HookContext(
      HookManager manager,
      CommandPrompter plugin,
      String hookId,
      ResourceScope scope,
      BiConsumer<Listener, CommandPrompter> listenerRegistrar,
      Consumer<Listener> listenerUnregistrar) {
    this.manager = manager;
    this.plugin = plugin;
    this.hookId = hookId;
    this.scope = scope;
    this.listenerRegistrar = listenerRegistrar;
    this.listenerUnregistrar = listenerUnregistrar;
  }

  /** Returns the owning {@link CommandPrompter} plugin instance. */
  public CommandPrompter plugin() {
    return plugin;
  }

  /** Returns the plugin logger (may be {@code null} in minimal unit tests). */
  public PluginLogger logger() {
    return plugin != null ? plugin.getPluginLogger() : null;
  }

  /** Returns this hook's descriptor id. */
  public String hookId() {
    return hookId;
  }

  /** Returns {@code true} if another hook with {@code otherHookId} is already active. */
  public boolean isActive(String otherHookId) {
    return manager.isActive(otherHookId);
  }

  /** Returns {@code true} if any already-active hook provides {@code capabilityType}. */
  public boolean hasCapability(Class<?> capabilityType) {
    return !manager.providers(capabilityType).isEmpty();
  }

  /**
   * Registers an {@link AutoCloseable} cleanup callback bound to this hook's {@link ResourceScope}.
   *
   * @return {@code true} if the hook scope is still open, or {@code false} if it has already closed
   *     (in which case {@code cleanup} was invoked immediately)
   */
  public boolean onClose(AutoCloseable cleanup) {
    return scope.add(cleanup);
  }

  /**
   * Registers a Bukkit {@link Listener} and tracks its unregistration in this hook's {@link
   * ResourceScope}. If registration fails partway through, unregisters any handlers already added
   * before rethrowing the original failure.
   */
  public void registerListener(Listener listener) {
    Objects.requireNonNull(listener, "listener");
    try {
      listenerRegistrar.accept(listener, plugin);
    } catch (Throwable failure) {
      try {
        listenerUnregistrar.accept(listener);
      } catch (Throwable cleanupFailure) {
        failure.addSuppressed(cleanupFailure);
      }
      throw failure;
    }
    scope.add(() -> listenerUnregistrar.accept(listener));
  }

  /** Registers a typed capability implementation provided by this hook. */
  public <T> void provide(Class<T> capabilityType, T implementation) {
    Objects.requireNonNull(capabilityType, "capabilityType");
    Objects.requireNonNull(implementation, "implementation");
    capabilities.computeIfAbsent(capabilityType, k -> new ArrayList<>()).add(implementation);
  }

  /**
   * Registers a fault-isolated parameterless player-list filter for {@code key}. The viewer may be
   * on another server. {@link CacheFilter#matcher} says on which threads it runs.
   */
  public void provideFilter(FilterKey.Simple key, Function<Viewer, Predicate<Player>> matcher) {
    provideFilter(key, matcher, null);
  }

  /**
   * As {@link #provideFilter(FilterKey.Simple, Function)}, for a filter that asks something about
   * the viewer that only their own server knows.
   *
   * @param elsewhere writes the filter so that other servers can answer it for this viewer, or
   *     returns null if there is no such way
   */
  public void provideFilter(
      FilterKey.Simple key,
      Function<Viewer, Predicate<Player>> matcher,
      Function<Viewer, String> elsewhere) {
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(matcher, "matcher");
    filters.add(new SimpleHookFilter(key, matcher, elsewhere, hookId, this::logger));
  }

  /**
   * Registers a fault-isolated parameterized player-list filter for {@code key}. Capture group 1 of
   * {@code key.pattern()} is extracted automatically and passed as the first argument to {@code
   * matcher}. The viewer may be on another server, as in the parameterless variant.
   */
  public void provideFilter(
      FilterKey.Parameterized key, BiFunction<String, Viewer, Predicate<Player>> matcher) {
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(matcher, "matcher");
    filters.add(new ParameterizedHookFilter(key, "", matcher, hookId, this::logger));
  }

  /**
   * Updates {@code HeadCache} (if it is available) and the proxy when a player's vanish visibility
   * state changes.
   */
  public void vanishStateChanged(Player player, boolean goingInvisible) {
    if (player == null || plugin == null) return;
    var cache = plugin.getHeadCache();
    if (cache != null) {
      if (goingInvisible) cache.invalidate(player);
      else cache.getHeadFor(player);
    }
    plugin.network().refresh(player);
  }

  /**
   * Detaches this hook from {@link HookManager} and closes its {@link ResourceScope} immediately.
   * Useful for hooks that fail asynchronously after activation.
   */
  public void deactivateSelf() {
    manager.deactivate(hookId);
    scope.close();
  }

  Map<Class<?>, List<Object>> capabilities() {
    return capabilities;
  }

  List<CacheFilter> filters() {
    return filters;
  }

  private static final class SimpleHookFilter extends CacheFilter {
    private final FilterKey.Simple key;
    private final Function<Viewer, Predicate<Player>> delegate;
    private final Function<Viewer, String> elsewhere;
    private final String hookId;
    private final Supplier<PluginLogger> loggerSupplier;

    SimpleHookFilter(
        FilterKey.Simple key,
        Function<Viewer, Predicate<Player>> delegate,
        Function<Viewer, String> elsewhere,
        String hookId,
        Supplier<PluginLogger> loggerSupplier) {
      super(key.pattern(), key.configKey());
      this.key = key;
      this.delegate = delegate;
      this.elsewhere = elsewhere;
      this.hookId = hookId;
      this.loggerSupplier = loggerSupplier;
    }

    @Override
    public CacheFilter reConstruct(String promptKey) {
      return this;
    }

    @Override
    public boolean onlyHere() {
      return key.onlyHere();
    }

    @Override
    public String elsewhere(String token, Viewer viewer) {
      if (elsewhere == null) return token;
      try {
        var written = elsewhere.apply(viewer);
        return written != null ? written : token;
      } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
        logFilterFailure(loggerSupplier.get(), hookId, getConfigKey(), e);
        return token;
      }
    }

    @Override
    public Predicate<Player> matcher(Viewer viewer) {
      return isolated(() -> delegate.apply(viewer), loggerSupplier, hookId, getConfigKey());
    }
  }

  /** Parameterized hook filter carrying its extracted token parameter. */
  public static final class ParameterizedHookFilter extends CacheFilter {
    private final FilterKey.Parameterized key;
    private final String parameter;
    private final BiFunction<String, Viewer, Predicate<Player>> delegate;
    private final String hookId;
    private final Supplier<PluginLogger> loggerSupplier;

    ParameterizedHookFilter(
        FilterKey.Parameterized key,
        String parameter,
        BiFunction<String, Viewer, Predicate<Player>> delegate,
        String hookId,
        Supplier<PluginLogger> loggerSupplier) {
      super(key.pattern(), key.configKey(), 1);
      this.key = key;
      this.parameter = parameter;
      this.delegate = delegate;
      this.hookId = hookId;
      this.loggerSupplier = loggerSupplier;
    }

    /** Returns the extracted capture-group parameter (empty on the prototype instance). */
    public String parameter() {
      return parameter;
    }

    @Override
    public CacheFilter reConstruct(String promptKey) {
      var matcher = getRegexKey().matcher(promptKey);
      var extracted = matcher.find() ? matcher.group(1) : "";
      return new ParameterizedHookFilter(key, extracted, delegate, hookId, loggerSupplier);
    }

    @Override
    public Predicate<Player> matcher(Viewer viewer) {
      return isolated(
          () -> delegate.apply(parameter, viewer), loggerSupplier, hookId, getConfigKey());
    }
  }

  /** The matcher of a hook, which matches nobody where the hook fails. */
  private static Predicate<Player> isolated(
      Supplier<Predicate<Player>> hook,
      Supplier<PluginLogger> logger,
      String hookId,
      String configKey) {
    try {
      var matcher = hook.get();
      return player -> {
        try {
          return matcher.test(player);
        } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
          logFilterFailure(logger.get(), hookId, configKey, e);
          return false;
        }
      };
    } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
      logFilterFailure(logger.get(), hookId, configKey, e);
      return player -> false;
    }
  }

  private static void logFilterFailure(
      PluginLogger logger, String hookId, String configKey, Throwable failure) {
    if (logger != null) {
      logger.debug(
          "Hook filter '"
              + configKey
              + "' from '"
              + hookId
              + "' failed: "
              + failure.getClass().getSimpleName());
    }
  }
}

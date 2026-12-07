package dev.cyr1en.promptpaper.hook;

import dev.cyr1en.promptpaper.CommandPrompter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Pure-JDK declarative descriptor for an integration managed by {@link HookManager}. Holding only
 * metadata and a lazy {@link HookActivator} lambda ensures optional plugin classes are never loaded
 * unless the target plugin is actually enabled on the server.
 */
public record HookDescriptor(
    String id,
    Optional<String> targetPlugin,
    Predicate<CommandPrompter> precondition,
    Set<String> skipIfActive,
    List<FilterKey> reservedFilters,
    HookActivator activator) {

  public HookDescriptor {
    Objects.requireNonNull(id, "id");
    if (id.isBlank()) throw new IllegalArgumentException("Hook id must not be blank");
    Objects.requireNonNull(targetPlugin, "targetPlugin");
    Objects.requireNonNull(precondition, "precondition");
    skipIfActive = Set.copyOf(Objects.requireNonNull(skipIfActive, "skipIfActive"));
    reservedFilters = List.copyOf(Objects.requireNonNull(reservedFilters, "reservedFilters"));
    Objects.requireNonNull(activator, "activator");
  }

  /** Starts a builder for a hook targeting an external Bukkit/Paper plugin. */
  public static Builder builder(String id, String targetPlugin) {
    Objects.requireNonNull(targetPlugin, "targetPlugin");
    if (targetPlugin.isBlank()) {
      throw new IllegalArgumentException("Target plugin name must not be blank");
    }
    return new Builder(id, Optional.of(targetPlugin));
  }

  /** Starts a builder for a built-in/standalone integration with no external plugin dependency. */
  public static Builder standalone(String id) {
    return new Builder(id, Optional.empty());
  }

  public static final class Builder {
    private final String id;
    private final Optional<String> targetPlugin;
    private Predicate<CommandPrompter> precondition = plugin -> true;
    private final Set<String> skipIfActive = new LinkedHashSet<>();
    private final List<FilterKey> reservedFilters = new ArrayList<>();
    private HookActivator activator;

    private Builder(String id, Optional<String> targetPlugin) {
      this.id = id;
      this.targetPlugin = targetPlugin;
    }

    /** Adds an opt-in or runtime precondition evaluated before invoking {@link #activate}. */
    public Builder when(Predicate<CommandPrompter> condition) {
      Objects.requireNonNull(condition, "condition");
      var existing = this.precondition;
      this.precondition = plugin -> existing.test(plugin) && condition.test(plugin);
      return this;
    }

    /** Skips this hook when any of the given higher-priority hook IDs are already active. */
    public Builder skipIfActive(String... hookIds) {
      skipIfActive.addAll(Arrays.asList(hookIds));
      return this;
    }

    /** Declares player-filter keys owned by this hook (reserved even when the hook is inactive). */
    public Builder reserves(FilterKey... keys) {
      reservedFilters.addAll(Arrays.asList(keys));
      return this;
    }

    /** Sets the lazy activation lambda for this hook. */
    public Builder activate(HookActivator activator) {
      this.activator = Objects.requireNonNull(activator, "activator");
      return this;
    }

    public HookDescriptor build() {
      return new HookDescriptor(
          id, targetPlugin, precondition, skipIfActive, reservedFilters, activator);
    }
  }
}

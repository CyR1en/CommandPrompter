package dev.cyr1en.promptpaper.custom;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.screen.CustomScreenTeardown;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptui.InputScreen;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Coordinates graceful teardown of custom screen providers during plugin disable.
 *
 * <p>Enforces atomic registry detachment before player scheduling, cancel-before-close ordering,
 * zero provider delegate calls after teardown, best-effort platform UI closure, and audit logging.
 *
 * <h2>Platform UI Closure &amp; Provider Limitations</h2>
 *
 * <p>CommandPrompter performs a best-effort {@link Player#closeInventory()} attempt for online
 * players whose entity scheduler accepts work. It does NOT guarantee closure of Paper dialogs,
 * signs, protocol UIs, arbitrary non-inventory UI, offline players, or retired schedulers.
 * Providers own non-inventory/critical external cleanup and must not depend on {@link
 * InputScreen#close()} during disable, as third-party delegate methods are strictly NOT called once
 * provider teardown has commenced.
 */
public class ProviderLifecycleCoordinator {

  private final CustomScreenRegistry registry;
  private final CustomScreenTeardown teardown;
  private final CustomScreenAuditLogger auditLogger;

  /**
   * Constructs a new {@link ProviderLifecycleCoordinator} with an injected player executor factory.
   *
   * @param registry the custom screen registry
   * @param screenManager the screen manager tracking active sessions and handles
   * @param auditLogger consumer for lifecycle audit events
   * @param playerExecutorFactory factory creating {@link PlayerExecutor} for a player
   */
  public ProviderLifecycleCoordinator(
      CustomScreenRegistry registry,
      ScreenManager screenManager,
      CustomScreenAuditLogger auditLogger,
      Function<Player, PlayerExecutor> playerExecutorFactory) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.auditLogger = auditLogger != null ? auditLogger : CustomScreenAuditLogger.noop();
    this.teardown =
        new CustomScreenTeardown(
            Objects.requireNonNull(screenManager, "screenManager"),
            playerExecutorFactory != null
                ? playerExecutorFactory
                : player -> PlayerExecutor.forPlayer(null, player));
  }

  /**
   * Constructs a {@link ProviderLifecycleCoordinator} backed by Paper's entity scheduler and host
   * plugin audit logger if available.
   *
   * @param registry the custom screen registry
   * @param screenManager the screen manager
   * @param hostPlugin the CommandPrompter plugin instance
   */
  public ProviderLifecycleCoordinator(
      CustomScreenRegistry registry, ScreenManager screenManager, Plugin hostPlugin) {
    this(
        registry,
        screenManager,
        (hostPlugin instanceof CommandPrompter cp && cp.getCustomScreenAuditLogger() != null)
            ? cp.getCustomScreenAuditLogger()
            : CustomScreenAuditLogger.noop(),
        player -> PlayerExecutor.forPlayer(hostPlugin, player));
  }

  /**
   * Constructs a {@link ProviderLifecycleCoordinator} with an explicit audit logger backed by
   * Paper's entity scheduler.
   *
   * @param registry the custom screen registry
   * @param screenManager the screen manager
   * @param hostPlugin the CommandPrompter plugin instance
   * @param auditLogger consumer for lifecycle audit events
   */
  public ProviderLifecycleCoordinator(
      CustomScreenRegistry registry,
      ScreenManager screenManager,
      Plugin hostPlugin,
      CustomScreenAuditLogger auditLogger) {
    this(
        registry,
        screenManager,
        auditLogger,
        player -> PlayerExecutor.forPlayer(hostPlugin, player));
  }

  /**
   * Handles provider teardown when an owner plugin is disabled.
   *
   * <p>Idempotent: if the plugin has no active registrations, this is a safe no-op. When active
   * registrations exist:
   *
   * <ol>
   *   <li>Atomically unregisters and detaches all screen factories for the provider.
   *   <li>Snapshots the exact active screen attempts owned by those registrations.
   *   <li>Schedules teardown tasks on each active player's entity scheduler.
   *   <li>On player scheduler: re-checks active handle ownership, cancels session with {@link
   *       CancelReason#MANUAL}, unlinks state, calls {@link CustomScreenAdapter#teardownDetach()},
   *       and makes a best-effort {@link Player#closeInventory()} attempt for online players whose
   *       entity scheduler accepts work. It does NOT guarantee closure of Paper dialogs, signs,
   *       protocol UIs, arbitrary non-inventory UI, offline players, or retired schedulers.
   *       Providers own non-inventory/critical external cleanup and must not depend on {@link
   *       InputScreen#close()} during disable.
   *   <li>If player scheduler is retired, performs map-only discard without invoking provider or
   *       player APIs.
   * </ol>
   *
   * @param ownerPlugin the plugin being disabled
   */
  public void onProviderDisable(Plugin ownerPlugin) {
    if (ownerPlugin == null) {
      return;
    }

    List<CustomScreenRegistration> unregistered = registry.unregisterScreensAndGet(ownerPlugin);
    if (unregistered.isEmpty()) {
      return;
    }

    Set<Long> providerIds = new HashSet<>();
    for (var registration : unregistered) providerIds.add(registration.providerId());
    var affected = teardown.forProviders(providerIds);

    String safeOwnerName = CustomScreenAuditLogger.sanitize(ownerPlugin.getName());
    auditLogger.onAuditEvent(
        new CustomScreenAuditEvent(
            CustomScreenAuditEvent.Type.TEARDOWN,
            "",
            safeOwnerName,
            -1L,
            "Teardown started: "
                + unregistered.size()
                + " screen(s), "
                + affected.size()
                + " active player(s)"));

    affected.forEach(teardown::schedule);
  }
}

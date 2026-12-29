package dev.cyr1en.promptpaper.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptcore.parser.CommandLineParser;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionPlanInstance;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionStage;
import dev.cyr1en.promptpaper.item.catalog.CatalogSnapshot;
import dev.cyr1en.promptpaper.item.catalog.ItemCatalogRegistry;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /commandprompter reload} — cancels every active session across every online player,
 * reloads the configuration from disk, and rebuilds the command-line parser (so {@code
 * Argument-Regex} and {@code Ignore-MiniMessage} take effect without a restart). The cancel pass
 * prevents stale sessions from holding references to the previous config values.
 */
public class ReloadCommand extends PromptCommand implements Command<CommandSourceStack> {

  public ReloadCommand(CommandPrompter plugin) {
    super(plugin, "reload", "promptpaper.reload", null, "Reload configuration", List.of());
  }

  @Override
  public LiteralCommandNode<CommandSourceStack> build() {
    return Commands.literal(name())
        .requires(src -> allowed(src.getSender()))
        .executes(this)
        .build();
  }

  @Override
  public int run(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
    executeReload(context.getSource().getSender());
    return Command.SINGLE_SUCCESS;
  }

  /**
   * Cancels all active sessions and reloads the configuration from disk. Extracted from the
   * Brigadier executor so it can be unit-tested directly with a mock {@link CommandSender}.
   */
  public void executeReload(CommandSender sender) {
    plugin.getPluginLogger().info("Reload requested by " + sender.getName());
    plugin.getPluginLogger().debug("Reload: cancelling all active sessions before config reload");
    var feedbackLocation = captureBlockLocation(sender);
    var gateOwner = plugin.getEngine();
    if (gateOwner != null) {
      boolean acquired;
      try {
        acquired = gateOwner.beginReload();
      } catch (Exception e) {
        plugin.getPluginLogger().err("Unable to acquire reload barrier: " + e.getMessage());
        sendResult(sender, feedbackLocation, "command.reload.failed", reloadError(e.getMessage()));
        return;
      }
      if (!acquired) {
        plugin.getPluginLogger().debug("Reload already in progress; rejecting reload request");
        sendResult(
            sender,
            feedbackLocation,
            "command.reload.failed",
            reloadError("another reload is already in progress"));
        return;
      }
    }
    // No Studio commit may overlap a staged configuration or outlive its template syntax.
    if (plugin.getStudio() != null) plugin.getStudio().stop();
    // Read and validate everything before tearing anything down, so a typo in a file rejects the
    // reload while every session, approval and delayed post-command is still intact.
    PreparedGeneration prepared;
    try {
      prepared = prepareGeneration();
    } catch (Exception e) {
      try {
        sendResult(sender, feedbackLocation, "command.reload.failed", reloadError(e.getMessage()));
      } finally {
        releaseReloadGate(gateOwner);
      }
      return;
    }
    var interrupted = new Interrupted();
    ArrayList<Player> players;
    try {
      players = new ArrayList<>(plugin.getServer().getOnlinePlayers());
    } catch (Throwable t) {
      plugin.getPluginLogger().err("Unable to enumerate players for reload: " + t.getMessage());
      try {
        sendResult(sender, feedbackLocation, "command.reload.failed", reloadError(t.getMessage()));
      } finally {
        releaseReloadGate(gateOwner);
      }
      return;
    }
    if (plugin.getScreenManager() == null || plugin.getEngine() == null || players.isEmpty()) {
      scheduleReload(sender, feedbackLocation, gateOwner, prepared, interrupted);
      return;
    }

    var remaining = new AtomicInteger(players.size());
    var reloadScheduled = new AtomicBoolean();
    for (var player : players) {
      var uuid = player.getUniqueId();
      var completed = new AtomicBoolean();
      Runnable finish =
          () -> {
            if (completed.compareAndSet(false, true)
                && remaining.decrementAndGet() == 0
                && reloadScheduled.compareAndSet(false, true)) {
              scheduleReload(sender, feedbackLocation, gateOwner, prepared, interrupted);
            }
          };
      try {
        var task =
            player
                .getScheduler()
                .run(
                    plugin,
                    scheduledTask -> {
                      try {
                        noteInterrupted(uuid, interrupted);
                        plugin
                            .getScreenManager()
                            .cancelAll(
                                player,
                                dev.cyr1en.promptpaper.engine.CancellationMode.DISCARD_ONLY,
                                true);
                      } finally {
                        finish.run();
                      }
                    },
                    () -> discardPlayerState(uuid, interrupted, finish));
        if (task == null) {
          discardPlayerState(uuid, interrupted, finish);
        }
      } catch (Throwable t) {
        plugin
            .getPluginLogger()
            .debug("Player teardown scheduling failed for " + uuid + ": " + t.getMessage());
        discardPlayerState(uuid, interrupted, finish);
      }
    }
  }

  /**
   * Every file and the parser, read and validated but not yet visible to the rest of the plugin.
   */
  private record PreparedGeneration(
      PaperConfigLoader loader,
      PaperConfigLoader.PreparedReload config,
      PromptEngine engine,
      CommandLineParser parser,
      PresetRegistry registry,
      PresetSnapshot presets,
      ItemCatalogRegistry catalogRegistry,
      CatalogSnapshot catalog) {}

  private PreparedGeneration prepareGeneration() {
    var loader = plugin.getConfigLoader();
    var registry = plugin.getPresetRegistry();
    PreparedGeneration prepared;
    synchronized (registry != null ? registry : loader) {
      var preparedConfig = loader.prepareReload();
      var engine = plugin.getEngine();
      var preparedParser = engine != null ? engine.prepareParser(preparedConfig.config()) : null;

      var preparedPresets =
          registry != null
              ? registry.prepareReload(preparedConfig.config().templateSyntax())
              : null;

      var catalogRegistry = plugin.getItemCatalogRegistry();
      var preparedCatalog = catalogRegistry != null ? catalogRegistry.prepareReload() : null;

      loader.validateMappings(preparedConfig);
      prepared =
          new PreparedGeneration(
              loader,
              preparedConfig,
              engine,
              preparedParser,
              registry,
              preparedPresets,
              catalogRegistry,
              preparedCatalog);
    }
    // The compile waits while the shared engine answers a script. Another answer may run a preset
    // command meanwhile, which needs the registry, so the registry is released first.
    loader.compileValidators(prepared.config());
    // Whether the engine is missing is known only after the first compile.
    loader.validateScriptEngine(prepared.config());
    return prepared;
  }

  private void scheduleReload(
      CommandSender sender,
      Location feedbackLocation,
      PromptEngine gateOwner,
      PreparedGeneration prepared,
      Interrupted interrupted) {
    try {
      plugin
          .getScheduler()
          .runSync(
              () ->
                  reloadAfterTeardown(sender, feedbackLocation, gateOwner, prepared, interrupted));
    } catch (Throwable t) {
      plugin.getPluginLogger().err("Unable to schedule configuration reload: " + t.getMessage());
      try {
        sendResult(sender, feedbackLocation, "command.reload.failed", reloadError(t.getMessage()));
      } finally {
        releaseReloadGate(gateOwner);
      }
    }
  }

  private void reloadAfterTeardown(
      CommandSender sender,
      Location feedbackLocation,
      PromptEngine gateOwner,
      PreparedGeneration prepared,
      Interrupted interrupted) {
    try {
      noteInterrupted(interrupted);
      if (plugin.getExecutionCoordinator() != null) plugin.getExecutionCoordinator().cancelAll();
      if (plugin.getEngine() != null) plugin.getEngine().discardAll();
      notifyInterrupted(interrupted.initiators, "command.reload.execution_cancelled");
      notifyInterrupted(interrupted.waitedForMore, "command.reload.post_cancelled");
      notifyInterrupted(interrupted.atProxy, "network.command.unconfirmed");
      notifyInterrupted(interrupted.approvers, "command.reload.approval_cancelled");
      var loader = prepared.loader();
      var registry = prepared.registry();
      synchronized (registry != null ? registry : loader) {
        var preparedConfig = prepared.config();
        var engine = prepared.engine();
        var preparedParser = prepared.parser();
        var preparedPresets = prepared.presets();
        var catalogRegistry = prepared.catalogRegistry();
        var preparedCatalog = prepared.catalog();

        // Nothing becomes visible until every file and parser has been validated.
        loader.publishReload(
            preparedConfig,
            () -> {
              if (registry != null) registry.publishReload(preparedPresets);
              if (catalogRegistry != null) catalogRegistry.publishReload(preparedCatalog);
              if (engine != null) engine.publishParser(preparedParser);
            });
        // Whether the shared presets can be used depends on the syntax that was just published.
        if (registry != null) registry.mergeShared();

        plugin.refreshChatListenerPriority();
        if (plugin.getProxyLink() != null) plugin.getProxyLink().reload();

        try {
          plugin.getPluginLogger().reload(preparedConfig.config());
        } catch (Throwable t) {
          plugin
              .getLogger()
              .warning("Configuration published but logger refresh failed: " + t.getMessage());
        }

        if (registry != null) {
          var presetMsg =
              "Loaded presets: <green>%s prompts</green>, <gold>%s post commands</gold>";
          plugin
              .getPluginLogger()
              .info(presetMsg, registry.promptCount(), registry.postCommandCount());
          plugin
              .getPluginLogger()
              .debug("Loaded prompt IDs: " + String.join(", ", registry.getPromptIds()));
          plugin
              .getPluginLogger()
              .debug("Loaded post-command IDs: " + String.join(", ", registry.getPostCommandIds()));
        }
        if (catalogRegistry != null) {
          var catSnapshot = catalogRegistry.getSnapshot();
          var catalogMsg =
              "Loaded item catalogs: <green>%s categories</green>, <gold>%s items</gold>";
          plugin
              .getPluginLogger()
              .info(catalogMsg, catSnapshot.categoryCount(), catSnapshot.totalEntryCount());
          plugin
              .getPluginLogger()
              .debug("Loaded catalog categories: " + String.join(", ", catSnapshot.categories()));
        }
        sendResult(sender, feedbackLocation, "command.reload.success");
      }
    } catch (Exception e) {
      sendResult(sender, feedbackLocation, "command.reload.failed", reloadError(e.getMessage()));
    } finally {
      releaseReloadGate(gateOwner);
    }
  }

  /**
   * Routes a localized reload message to the sender.
   *
   * <p>Player senders localize <em>inside</em> the player scheduler task with the player as the
   * i18n context (so PaperI18n/PapiExpander can expand {@code %...%} for that player); console and
   * block senders use context-free formatting. The message key and placeholders are passed through
   * so no pre-localized {@link Component} ever loses the sender context.
   */
  void sendResult(
      CommandSender sender, Location feedbackLocation, String key, Placeholder... placeholders) {
    if (sender instanceof Player player) {
      try {
        var task =
            player
                .getScheduler()
                .run(
                    plugin,
                    scheduledTask -> player.sendMessage(localize(player, key, placeholders)),
                    () -> {});
        if (task == null) {
          plugin.getPluginLogger().debug("Reload result sender retired; omitting feedback");
        }
      } catch (Exception e) {
        plugin.getPluginLogger().debug("Reload result sender retired: " + e.getMessage());
      }
      return;
    }

    var message = localize(null, key, placeholders);
    if (sender instanceof BlockCommandSender blockSender) {
      if (feedbackLocation == null) {
        plugin
            .getPluginLogger()
            .debug("Unable to route reload result: block sender has no captured location");
        return;
      }
      try {
        Bukkit.getRegionScheduler()
            .run(plugin, feedbackLocation, scheduledTask -> blockSender.sendMessage(message));
      } catch (Exception e) {
        plugin
            .getPluginLogger()
            .debug("Unable to route reload result to block sender: " + e.getMessage());
      }
      return;
    }

    try {
      // PaperScheduler maps runSync to the global-region scheduler.
      plugin.getScheduler().runSync(() -> sender.sendMessage(message));
    } catch (Exception e) {
      plugin.getPluginLogger().debug("Unable to send reload result: " + e.getMessage());
    }
  }

  /**
   * Localizes a reload message with the sender as the i18n context when the sender is a player;
   * console/block senders (and a {@code null} sender) keep context-free formatting.
   */
  private Component localize(CommandSender sender, String key, Placeholder... placeholders) {
    var context = sender instanceof Player player ? player : null;
    return plugin.getConfigLoader().getI18n().get(key, context, placeholders);
  }

  /**
   * Builds the {@code command.reload.failed} error placeholder for the given detail string. The
   * detail often quotes config content, so its tags are escaped before MiniMessage parses the
   * message.
   */
  static Placeholder reloadError(String detail) {
    return Placeholder.of(
        "error", MiniMessage.miniMessage().escapeTags(detail != null ? detail : ""));
  }

  /**
   * Notes that this player's execution is about to be cancelled. Call this just before that, on
   * their thread: until then it can still go on, and nobody may be told that it did not.
   */
  private void noteInterrupted(UUID initiator, Interrupted interrupted) {
    try {
      var registry = plugin.getExecutionRegistry();
      if (registry != null) {
        registry.getByInitiator(initiator).ifPresent(instance -> note(instance, interrupted));
      }
    } catch (Exception e) {
      plugin.getPluginLogger().debug("Unable to look up an execution: " + e.getMessage());
    }
  }

  /** Notes what is still there once every player's own state has been cleared. */
  private void noteInterrupted(Interrupted interrupted) {
    try {
      var registry = plugin.getExecutionRegistry();
      if (registry != null) {
        registry.getAllActive().forEach(instance -> note(instance, interrupted));
      }
      var approvals = plugin.getApprovalCoordinator();
      if (approvals != null) interrupted.approvers.addAll(approvals.pendingApprovalTargets());
    } catch (Exception e) {
      plugin.getPluginLogger().debug("Unable to list in-flight executions: " + e.getMessage());
    }
  }

  /** Executions wait for an approval, a delayed post-command or the proxy. */
  private void note(ExecutionPlanInstance instance, Interrupted interrupted) {
    var players =
        isAtProxy(instance)
            ? interrupted.atProxy
            : instance.getStage() == ExecutionStage.POST_ACTIONS
                ? interrupted.waitedForMore
                : interrupted.initiators;
    players.add(instance.getInitiatorUuid());
    var approvals = plugin.getApprovalCoordinator();
    if (approvals != null) {
      approvals
          .pendingApprovalTarget(instance.getExecutionId())
          .ifPresent(interrupted.approvers::add);
    }
  }

  /**
   * Whether the proxy has the command and may run it, or take the player along for it. For a moment
   * this is also true for one that the proxy has not accepted yet, and that will not run. A command
   * that runs on this server leaves this stage at once.
   */
  private boolean isAtProxy(ExecutionPlanInstance instance) {
    return instance.getStage() == ExecutionStage.PRIMARY_DISPATCH
        && plugin.network().standing(instance.getInitiatorUuid()) != Network.Standing.ABSENT;
  }

  /** Whom the reload interrupted. Every player's own thread adds to it. */
  private static final class Interrupted {
    /** Their command was cancelled before it ran. */
    final Set<UUID> initiators = ConcurrentHashMap.newKeySet();

    /** Their command was over, but commands that belong to it were still to come. */
    final Set<UUID> waitedForMore = ConcurrentHashMap.newKeySet();

    /** The proxy has their command and can still run it. */
    final Set<UUID> atProxy = ConcurrentHashMap.newKeySet();

    /** They were asked to approve somebody's command, and the request ends without an outcome. */
    final Set<UUID> approvers = ConcurrentHashMap.newKeySet();
  }

  /** Tells each online player that the reload cancelled something they were waiting on. */
  private void notifyInterrupted(Set<UUID> players, String messageKey) {
    for (var uuid : players) {
      try {
        var player = plugin.getServer().getPlayer(uuid);
        if (player == null) continue;
        player
            .getScheduler()
            .run(plugin, task -> player.sendMessage(localize(player, messageKey)), () -> {});
      } catch (Exception e) {
        plugin.getPluginLogger().debug("Unable to notify " + uuid + ": " + e.getMessage());
      }
    }
  }

  private Location captureBlockLocation(CommandSender sender) {
    if (!(sender instanceof BlockCommandSender blockSender)) return null;
    try {
      return blockSender.getBlock().getLocation().clone();
    } catch (Exception e) {
      plugin.getPluginLogger().debug("Unable to capture block sender location: " + e.getMessage());
      return null;
    }
  }

  private void releaseReloadGate(PromptEngine gateOwner) {
    if (gateOwner == null) return;
    try {
      gateOwner.endReload();
    } catch (Exception e) {
      plugin.getPluginLogger().debug("Unable to release reload barrier: " + e.getMessage());
    }
  }

  private void discardPlayerState(UUID uuid, Interrupted interrupted, Runnable finish) {
    try {
      noteInterrupted(uuid, interrupted);
      plugin.getScreenManager().discardState(uuid);
      plugin.getEngine().discard(uuid);
    } catch (Throwable t) {
      plugin
          .getPluginLogger()
          .debug("Unable to discard player state for " + uuid + ": " + t.getMessage());
    } finally {
      finish.run();
    }
  }
}

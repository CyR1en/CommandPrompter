package dev.cyr1en.promptpaper.execution.dispatch;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.util.Scheduler;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachment;

/**
 * Paper/Folia-compliant implementation of {@link PrimaryCommandDispatcher}.
 *
 * <p>It also decides whether a command runs here or on the proxy. The proxy runs one only after it
 * has accepted it and was then told to go. So a command that was given up here never runs there.
 * The proxy answers that word as well, just before it runs the command, because a client can hold
 * it back until the proxy does not take it any more.
 */
public class PaperPrimaryCommandDispatcher implements PrimaryCommandDispatcher {

  private final CommandPrompter plugin;
  private final Scheduler scheduler;

  public PaperPrimaryCommandDispatcher(CommandPrompter plugin, Scheduler scheduler) {
    this.plugin = Objects.requireNonNull(plugin, "plugin must not be null");
    this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
  }

  @Override
  public void dispatch(PrimaryDispatchRequest request, PrimaryDispatchCallback callback) {
    if (callback == null) {
      return;
    }
    if (request == null) {
      callback.onComplete(
          DispatchOutcome.failure(DispatchErrorKind.INVALID_REQUEST, "request is null"));
      return;
    }

    Player player = request.player();
    if (player == null) {
      callback.onComplete(
          DispatchOutcome.failure(DispatchErrorKind.INVALID_REQUEST, "player is null"));
      return;
    }

    PlayerExecutor initiator =
        request.initiatorExecutor() != null
            ? request.initiatorExecutor()
            : PlayerExecutor.forPlayer(plugin, player);

    AtomicBoolean completed = new AtomicBoolean(false);
    PrimaryDispatchCallback safeCallback =
        outcome -> {
          if (completed.compareAndSet(false, true)) {
            callback.onComplete(outcome);
          }
        };

    String rawCommand = request.command();
    if (rawCommand == null || rawCommand.isBlank()) {
      initiator.execute(
          () ->
              safeCallback.onComplete(
                  DispatchOutcome.failure(DispatchErrorKind.INVALID_REQUEST, "command is blank")),
          () ->
              safeCallback.onComplete(
                  DispatchOutcome.failure(
                      DispatchErrorKind.SCHEDULER_RETIRED, "player scheduler retired")));
      return;
    }

    // The typed or authored slash was removed where the command entered the plugin. A slash left
    // here belongs to the label (WorldEdit's //set is the command "/set"), so it is kept.
    String commandToExecute = rawCommand.strip();

    switch (request.mode()) {
      case PLAYER -> chooseServer(request, initiator, commandToExecute, safeCallback);
      case CONSOLE -> dispatchConsole(commandToExecute, request.canDispatch(), safeCallback);
      case ATTACHMENT ->
          dispatchAttachment(
              initiator, player, commandToExecute, request.attachmentContext(), safeCallback);
    }
  }

  /** Runs the command here or on the proxy. A command from the console always runs here. */
  private void chooseServer(
      PrimaryDispatchRequest request,
      PlayerExecutor initiator,
      String command,
      PrimaryDispatchCallback callback) {
    var player = request.player();
    var network = plugin.network();
    if (request.origin() == CommandOrigin.PROXY) {
      askProxy(request, initiator, command, callback);
    } else if (request.origin() == CommandOrigin.DELEGATE) {
      dispatchPlayer(initiator, player, command, () -> true, callback);
    } else if (network.standing(player.getUniqueId()) == Network.Standing.JOINING) {
      // The greeting says which commands a menu may start on the proxy. Any question waits for it,
      // and one about the player themself is harmless.
      network
          .ask(
              player,
              Network.REPLY,
              Message.ConfirmResult.class,
              n -> new Message.Confirm(n, player.getUniqueId().toString(), List.of(), ""))
          .thenRun(
              () -> {
                if (request.canDispatch().getAsBoolean() && mayRunOnProxy(player, command)) {
                  askProxy(request, initiator, command, callback);
                } else {
                  dispatchPlayer(initiator, player, command, request.canDispatch(), callback);
                }
              });
    } else if (mayRunOnProxy(player, command)) {
      askProxy(request, initiator, command, callback);
    } else {
      dispatchPlayer(initiator, player, command, () -> true, callback);
    }
  }

  /** Whether to ask the proxy about a command that a menu started and nobody typed. */
  private boolean mayRunOnProxy(Player player, String command) {
    var greeting = plugin.network().greeting(player.getUniqueId());
    var label = label(command);
    return greeting.isPresent()
        && (greeting.get().menuCommands().contains(label)
            || Bukkit.getCommandMap().getCommand(label) == null);
  }

  private static String label(String command) {
    return command.split(" ", 2)[0].toLowerCase(Locale.ROOT);
  }

  private void askProxy(
      PrimaryDispatchRequest request,
      PlayerExecutor initiator,
      String command,
      PrimaryDispatchCallback callback) {
    var player = request.player();
    plugin
        .network()
        .ask(
            player,
            Network.COMMAND,
            Message.RunResult.class,
            n -> new Message.Run(n, command, request.orders()))
        .thenAccept(
            answer -> {
              if (answer.isEmpty()) {
                callback.onComplete(
                    DispatchOutcome.failure(
                        DispatchErrorKind.PROXY_SILENT,
                        "the proxy did not answer, so the command did not run"));
                return;
              }
              switch (answer.get().outcome()) {
                case ACCEPTED -> go(request, answer.get().request(), callback);
                case NOT_MINE ->
                    dispatchPlayer(initiator, player, command, request.canDispatch(), callback);
                case REFUSED, CANCELLED -> {
                  explainRefusal(request, label(command), answer.get().reason());
                  callback.onComplete(
                      DispatchOutcome.failure(
                          DispatchErrorKind.PROXY_REFUSED, "the proxy refused the command"));
                }
              }
            });
  }

  /** Has the proxy run a command it accepted, unless nobody waits for that any more. */
  private void go(PrimaryDispatchRequest request, long run, PrimaryDispatchCallback callback) {
    if (!request.canDispatch().getAsBoolean()) {
      callback.onComplete(
          DispatchOutcome.failure(
              DispatchErrorKind.EXECUTION_CANCELLED, "execution cancelled before dispatch"));
      return;
    }
    // Even a command that takes the player to another server waits for this before they leave.
    Runnable mayLeave = () -> plugin.network().tell(request.player(), new Message.MayLeave(run));
    plugin
        .network()
        .ask(request.player(), Network.GO, Message.RunResult.class, n -> new Message.Go(n, run))
        .thenAccept(answer -> callback.onComplete(went(answer, mayLeave)));
  }

  private static DispatchOutcome went(Optional<Message.RunResult> answer, Runnable mayLeave) {
    if (answer.isEmpty()) {
      return DispatchOutcome.failure(
          DispatchErrorKind.UNCONFIRMED, "the proxy did not say whether it ran the command");
    }
    return switch (answer.get().outcome()) {
      case ACCEPTED -> DispatchOutcome.successElsewhere(mayLeave);
      // Another plugin on the proxy did, which counts as much as one on this server.
      case CANCELLED -> DispatchOutcome.cancelledByListener();
      case REFUSED ->
          DispatchOutcome.failure(
              DispatchErrorKind.PROXY_SILENT,
              "the proxy did not run the command: " + answer.get().reason());
      case NOT_MINE ->
          DispatchOutcome.failure(
              DispatchErrorKind.PROXY_REFUSED,
              "another plugin on the proxy changed the command to one that the proxy does not have");
    };
  }

  private void explainRefusal(PrimaryDispatchRequest request, String label, String reason) {
    var player = request.player();
    var listed =
        plugin
            .network()
            .greeting(player.getUniqueId())
            .map(hello -> hello.menuCommands().contains(label))
            .orElse(false);
    if (request.origin() == CommandOrigin.PROXY || listed) {
      plugin
          .getPluginLogger()
          .warn(
              "The proxy refused to run /%s for %s: %s",
              label, player.getName(), DispatchSanitizer.sanitizeDetail(reason));
      return;
    }
    plugin
        .getPluginLogger()
        .warn(
            "/%s did not run for %s: it belongs to the proxy, and the player did not type it. To"
                + " let menus start it, add %s to menu-commands in the proxy's config.yml.",
            label, player.getName(), label);
  }

  private void dispatchPlayer(
      PlayerExecutor initiator,
      Player player,
      String command,
      BooleanSupplier canDispatch,
      PrimaryDispatchCallback callback) {
    initiator.execute(
        () -> {
          DispatchOutcome outcome;
          try {
            outcome =
                canDispatch.getAsBoolean()
                    ? fireAndDispatch(player, command, () -> runAsPlayer(player, command))
                    : DispatchOutcome.failure(
                        DispatchErrorKind.EXECUTION_CANCELLED,
                        "execution cancelled before dispatch");
          } catch (Throwable t) {
            outcome = DispatchOutcome.failure(DispatchErrorKind.EXCEPTION_THROWN, t);
          }
          callback.onComplete(outcome);
        },
        () ->
            callback.onComplete(
                DispatchOutcome.failure(
                    DispatchErrorKind.SCHEDULER_RETIRED, "player scheduler retired")));
  }

  /**
   * Fires the command event, then runs the command. An unchanged command goes to {@code
   * runUnchanged}; a command a listener replaced always runs as the plain player, because any
   * temporary permissions were granted for the original command only.
   */
  private DispatchOutcome fireAndDispatch(
      Player player, String command, Supplier<DispatchOutcome> runUnchanged) {
    String finalCommand = CommandEventBridge.fire(player, command);
    if (finalCommand == null) {
      return DispatchOutcome.cancelledByListener();
    }
    if (finalCommand.equals(command)) {
      return runUnchanged.get();
    }
    DispatchOutcome outcome = runAsPlayer(player, finalCommand);
    return outcome.isSuccess() ? DispatchOutcome.success(finalCommand) : outcome;
  }

  private DispatchOutcome runAsPlayer(Player player, String command) {
    if (Bukkit.dispatchCommand(player, command)) {
      return DispatchOutcome.success();
    }
    return DispatchOutcome.failure(
        DispatchErrorKind.DISPATCH_RETURNED_FALSE, "dispatch returned false");
  }

  private void dispatchConsole(
      String command, BooleanSupplier canDispatch, PrimaryDispatchCallback callback) {
    try {
      scheduler.runSync(
          () -> {
            DispatchOutcome outcome;
            try {
              var consoleSender = Bukkit.getConsoleSender();
              if (!canDispatch.getAsBoolean()) {
                outcome =
                    DispatchOutcome.failure(
                        DispatchErrorKind.EXECUTION_CANCELLED,
                        "execution cancelled before dispatch");
              } else if (Bukkit.dispatchCommand(consoleSender, command)) {
                outcome = DispatchOutcome.success();
              } else {
                outcome =
                    DispatchOutcome.failure(
                        DispatchErrorKind.DISPATCH_RETURNED_FALSE, "dispatch returned false");
              }
            } catch (Throwable t) {
              outcome = DispatchOutcome.failure(DispatchErrorKind.EXCEPTION_THROWN, t);
            }

            callback.onComplete(outcome);
          });
    } catch (Throwable t) {
      callback.onComplete(DispatchOutcome.failure(DispatchErrorKind.EXCEPTION_THROWN, t));
    }
  }

  private void dispatchAttachment(
      PlayerExecutor initiator,
      Player player,
      String command,
      PermissionAttachmentContext context,
      PrimaryDispatchCallback callback) {
    if (context == null || !context.isValid()) {
      initiator.execute(
          () ->
              callback.onComplete(
                  DispatchOutcome.failure(
                      DispatchErrorKind.INVALID_ATTACHMENT,
                      "invalid permission attachment context")),
          () ->
              callback.onComplete(
                  DispatchOutcome.failure(
                      DispatchErrorKind.SCHEDULER_RETIRED, "player scheduler retired")));
      return;
    }

    initiator.execute(
        () -> {
          DispatchOutcome outcome;
          try {
            // The event fires before the grant so listeners see the player's real permissions.
            outcome =
                fireAndDispatch(player, command, () -> runWithAttachment(player, command, context));
          } catch (Throwable t) {
            outcome = DispatchOutcome.failure(DispatchErrorKind.EXCEPTION_THROWN, t);
          }
          callback.onComplete(outcome);
        },
        () ->
            callback.onComplete(
                DispatchOutcome.failure(
                    DispatchErrorKind.SCHEDULER_RETIRED, "player scheduler retired")));
  }

  private DispatchOutcome runWithAttachment(
      Player player, String command, PermissionAttachmentContext context) {
    PermissionAttachment attachment;
    try {
      attachment = player.addAttachment(plugin);
    } catch (Throwable t) {
      return DispatchOutcome.failure(DispatchErrorKind.ATTACHMENT_CREATION_FAILED, t);
    }

    if (attachment == null) {
      return DispatchOutcome.failure(
          DispatchErrorKind.ATTACHMENT_CREATION_FAILED, "unable to create permission attachment");
    }

    // The attachment exists only for the synchronous dispatch call. Completion is
    // never published while elevated permissions remain attached.
    try {
      for (String perm : context.permissionSnapshot()) {
        attachment.setPermission(perm, true);
      }
      attachment.getPermissible().recalculatePermissions();
      return runAsPlayer(player, command);
    } catch (Throwable t) {
      return DispatchOutcome.failure(DispatchErrorKind.EXCEPTION_THROWN, t);
    } finally {
      try {
        player.removeAttachment(attachment);
      } catch (Throwable ignored) {
      }
    }
  }
}

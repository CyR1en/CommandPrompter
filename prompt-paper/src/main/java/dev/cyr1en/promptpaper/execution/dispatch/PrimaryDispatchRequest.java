package dev.cyr1en.promptpaper.execution.dispatch;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.bukkit.entity.Player;

/**
 * Immutable request parameters for executing a primary prompt command.
 *
 * @param canDispatch a last check for a command that runs later than the request was made: a
 *     console command, which runs from a queued task, a command that waited for the proxy first,
 *     and one that follows a player. The dispatcher asks this immediately before the command, and
 *     does not run the command on {@code false}. Any other command run as the player is dispatched
 *     without asking.
 * @param origin who wrote the command line, which decides where it runs
 * @param orders the {@code run_on} commands that belong to this one. They travel with a command
 *     that runs somewhere else.
 * @param follow the player whose server the command runs on, or null if it does not matter
 * @param sensitive the command contains an answer that must not be shown when it has run
 */
public record PrimaryDispatchRequest(
    Player player,
    String command,
    DispatchMode mode,
    PermissionAttachmentContext attachmentContext,
    PlayerExecutor initiatorExecutor,
    String sourceId,
    BooleanSupplier canDispatch,
    CommandOrigin origin,
    Message.Orders orders,
    PickedPlayer follow,
    boolean sensitive) {

  public PrimaryDispatchRequest(
      Player player,
      String command,
      DispatchMode mode,
      PermissionAttachmentContext attachmentContext,
      PlayerExecutor initiatorExecutor,
      String sourceId,
      BooleanSupplier canDispatch) {
    this(
        player,
        command,
        mode,
        attachmentContext,
        initiatorExecutor,
        sourceId,
        canDispatch,
        CommandOrigin.SERVER,
        Message.Orders.NONE,
        null,
        false);
  }

  public PrimaryDispatchRequest(
      Player player,
      String command,
      DispatchMode mode,
      PermissionAttachmentContext attachmentContext,
      PlayerExecutor initiatorExecutor,
      String sourceId) {
    this(player, command, mode, attachmentContext, initiatorExecutor, sourceId, () -> true);
  }

  public PrimaryDispatchRequest {
    Objects.requireNonNull(player, "player must not be null");
    Objects.requireNonNull(command, "command must not be null");
    Objects.requireNonNull(canDispatch, "canDispatch must not be null");
    Objects.requireNonNull(origin, "origin must not be null");
    Objects.requireNonNull(orders, "orders must not be null");
    if (mode == null) {
      mode = DispatchMode.PLAYER;
    }
    if (attachmentContext == null) {
      attachmentContext = PermissionAttachmentContext.empty();
    }
    sourceId = sourceId != null ? DispatchSanitizer.sanitizeDetail(sourceId) : null;
  }

  public static PrimaryDispatchRequest player(Player player, String command) {
    return new PrimaryDispatchRequest(player, command, DispatchMode.PLAYER, null, null, null);
  }

  public static PrimaryDispatchRequest player(
      Player player, String command, PlayerExecutor initiatorExecutor) {
    return new PrimaryDispatchRequest(
        player, command, DispatchMode.PLAYER, null, initiatorExecutor, null);
  }

  public static PrimaryDispatchRequest console(Player player, String command) {
    return new PrimaryDispatchRequest(player, command, DispatchMode.CONSOLE, null, null, null);
  }

  public static PrimaryDispatchRequest console(
      Player player, String command, PlayerExecutor initiatorExecutor) {
    return new PrimaryDispatchRequest(
        player, command, DispatchMode.CONSOLE, null, initiatorExecutor, null);
  }

  public static PrimaryDispatchRequest attachment(
      Player player, String command, PermissionAttachmentContext attachmentContext) {
    return new PrimaryDispatchRequest(
        player, command, DispatchMode.ATTACHMENT, attachmentContext, null, null);
  }

  public static PrimaryDispatchRequest attachment(
      Player player,
      String command,
      PermissionAttachmentContext attachmentContext,
      PlayerExecutor initiatorExecutor) {
    return new PrimaryDispatchRequest(
        player, command, DispatchMode.ATTACHMENT, attachmentContext, initiatorExecutor, null);
  }
}

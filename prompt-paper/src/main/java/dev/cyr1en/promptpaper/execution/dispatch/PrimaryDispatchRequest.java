package dev.cyr1en.promptpaper.execution.dispatch;

import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.bukkit.entity.Player;

/**
 * Immutable request parameters for executing a primary prompt command.
 *
 * @param canDispatch a last check for a console command. A console command runs from a task that is
 *     queued when the request is made, so the dispatcher asks this inside that task, immediately
 *     before the command, and does not run the command on {@code false}. A command run as the
 *     player is dispatched without asking.
 */
public record PrimaryDispatchRequest(
    Player player,
    String command,
    DispatchMode mode,
    PermissionAttachmentContext attachmentContext,
    PlayerExecutor initiatorExecutor,
    String sourceId,
    BooleanSupplier canDispatch) {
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

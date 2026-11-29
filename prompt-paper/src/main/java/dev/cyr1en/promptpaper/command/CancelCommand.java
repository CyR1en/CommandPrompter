package dev.cyr1en.promptpaper.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.approval.ApprovalNotices;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.List;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /commandprompter cancel} — cancels the executing player's own active prompt session, or
 * withdraws their own command while it waits for approval. Console senders get an error message. A
 * player reserved as an approver is told so: cancel does not release a reservation, {@code
 * /commandprompter deny} answers the request once it is shown. Players with nothing to cancel get a
 * polite notice.
 */
public class CancelCommand extends PromptCommand implements Command<CommandSourceStack> {

  public CancelCommand(CommandPrompter plugin) {
    super(plugin, "cancel", "promptpaper.cancel", null, "Cancel your active prompt", List.of());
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
    executeCancel(context.getSource().getSender());
    return Command.SINGLE_SUCCESS;
  }

  /**
   * Cancels the sender's active prompt, when the sender is a player with a live session, or
   * withdraws the sender's command that is waiting for approval. Non-player senders and players
   * with nothing to cancel get a polite message. Extracted for direct unit testing.
   */
  public void executeCancel(CommandSender sender) {
    var i18n = plugin.getConfigLoader().getI18n();
    if (!(sender instanceof Player player)) {
      sender.sendMessage(i18n.get("command.error.players_only"));
      return;
    }
    if (!plugin.getEngine().hasActiveSession(player)) {
      if (withdrawAwaitingApproval(player)) {
        player.sendMessage(i18n.get("command.cancel.approval_withdrawn", player));
        return;
      }
      player.sendMessage(
          ApprovalNotices.reservedMessage(plugin, player)
              .orElseGet(() -> i18n.get("command.cancel.no_active_prompt", player)));
      return;
    }
    plugin.getScreenManager().cancelAll(player);
    if (plugin.getConfigLoader().getConfig().showCancelled()) {
      player.sendMessage(i18n.get("prompt.cancelled", player));
    }
  }

  /**
   * Withdraws the player's own command while it waits for approval. The approval coordinator ends
   * the pending request, releases every reserved approver and tells an approver who was shown the
   * request; the execution coordinator then runs the on-cancel post-actions and ends it.
   */
  private boolean withdrawAwaitingApproval(Player player) {
    var executionCoordinator = plugin.getExecutionCoordinator();
    var waiting = ApprovalNotices.awaitingApproval(plugin, player);
    if (executionCoordinator == null || waiting.isEmpty()) {
      return false;
    }
    var approvalCoordinator = plugin.getApprovalCoordinator();
    if (approvalCoordinator != null) {
      approvalCoordinator.withdraw(player, waiting.get().getExecutionId());
    }
    return executionCoordinator.withdrawAwaitingApproval(player);
  }
}

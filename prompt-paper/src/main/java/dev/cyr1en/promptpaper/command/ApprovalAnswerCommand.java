package dev.cyr1en.promptpaper.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.approval.ChatApprovalPresenter;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.List;
import java.util.Optional;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /commandprompter approve} and {@code /commandprompter deny} — answer the approval request
 * currently shown to the sender, for players who cannot click the chat buttons (Bedrock) or who
 * lost the message. A player has at most one presented request, so the sender's identity picks it
 * and no nonce is typed. The answer goes through {@link ResponseCommand#executeResponse}, the path
 * the buttons use, with the same rate limit and the same responder, expiry and replay checks.
 *
 * <p>No permission is required: anyone who has been asked to approve must be able to answer.
 */
public class ApprovalAnswerCommand extends PromptCommand implements Command<CommandSourceStack> {

  private final String action;
  private final ResponseCommand responses;

  private ApprovalAnswerCommand(
      CommandPrompter plugin, String name, String description, String action) {
    super(plugin, name, null, null, description, List.of());
    this.action = action;
    this.responses = new ResponseCommand(plugin);
  }

  /** {@code /commandprompter approve}: the same as clicking Approve. */
  public static ApprovalAnswerCommand approve(CommandPrompter plugin) {
    return new ApprovalAnswerCommand(
        plugin, "approve", "Approve your approval request", ChatApprovalPresenter.ACTION_CONFIRM);
  }

  /** {@code /commandprompter deny}: the same as clicking Deny. */
  public static ApprovalAnswerCommand deny(CommandPrompter plugin) {
    return new ApprovalAnswerCommand(
        plugin, "deny", "Deny your approval request", ChatApprovalPresenter.ACTION_DECLINE);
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
    executeAnswer(context.getSource().getSender());
    return Command.SINGLE_SUCCESS;
  }

  /**
   * Answers the sender's presented approval request. Extracted for direct unit testing.
   *
   * @param sender the command sender
   */
  public void executeAnswer(CommandSender sender) {
    var i18n = plugin.getConfigLoader().getI18n();
    if (!(sender instanceof Player player)) {
      sender.sendMessage(i18n.get("command.error.players_only"));
      return;
    }
    var coordinator = plugin.getApprovalCoordinator();
    Optional<String> nonce =
        coordinator != null ? coordinator.presentedNonce(player.getUniqueId()) : Optional.empty();
    if (nonce.isEmpty()) {
      player.sendMessage(i18n.get("command.approval.none_pending", player));
      return;
    }
    responses.executeResponse(player, nonce.get(), action);
  }
}

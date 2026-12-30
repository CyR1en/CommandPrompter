package dev.cyr1en.promptpaper.approval;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionPlanInstance;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionStage;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Tells a player why they cannot start a prompt while an approval is pending. When a command with
 * approval gates reaches its first gate, its initiator waits and every gate's approver is reserved
 * until their last gate is answered. Both are refused new prompt commands; these messages say which
 * of the two they are instead of reporting an active prompt session.
 */
public final class ApprovalNotices {

  private ApprovalNotices() {}

  /**
   * The player's own command that is waiting for approval, if any.
   *
   * @param plugin the plugin
   * @param player the initiator
   * @return the execution waiting at an approval gate
   */
  public static Optional<ExecutionPlanInstance> awaitingApproval(
      CommandPrompter plugin, Player player) {
    if (plugin == null || player == null || plugin.getExecutionRegistry() == null) {
      return Optional.empty();
    }
    return plugin
        .getExecutionRegistry()
        .getByInitiator(player.getUniqueId())
        .filter(instance -> instance.getStage() == ExecutionStage.PRE_DISPATCH_GATES);
  }

  /**
   * The message for a player refused a prompt command because of a pending approval: their own
   * command is waiting for approval, or they are reserved as an approver for someone else's.
   *
   * @param plugin the plugin
   * @param player the refused player
   * @return the message, or empty when no approval is why the player is busy
   */
  public static Optional<Component> busyMessage(CommandPrompter plugin, Player player) {
    if (plugin == null
        || player == null
        || plugin.getConfigLoader() == null
        || plugin.getConfigLoader().getI18n() == null) {
      return Optional.empty();
    }
    var i18n = plugin.getConfigLoader().getI18n();
    if (awaitingApproval(plugin, player).isPresent()) {
      return Optional.of(i18n.get("prompt.error.approval_waiting", player));
    }
    return reservedMessage(plugin, player);
  }

  /**
   * The message for a player reserved as an approver for another player's command.
   *
   * @param plugin the plugin
   * @param player the player
   * @return the message naming the initiator, or empty when the player is not reserved
   */
  public static Optional<Component> reservedMessage(CommandPrompter plugin, Player player) {
    if (plugin == null
        || player == null
        || plugin.getApprovalCoordinator() == null
        || plugin.getConfigLoader() == null
        || plugin.getConfigLoader().getI18n() == null) {
      return Optional.empty();
    }
    var i18n = plugin.getConfigLoader().getI18n();
    var approvals = plugin.getApprovalCoordinator();
    var uuid = player.getUniqueId();
    return approvals
        .askerElsewhere(uuid)
        .or(() -> approvals.reservingInitiator(uuid).flatMap(ApprovalNotices::playerName))
        .map(
            name ->
                i18n.get(
                    "prompt.error.approval_reserved", player, Placeholder.of("initiator", name)));
  }

  private static Optional<String> playerName(UUID uuid) {
    Player online = Bukkit.getPlayer(uuid);
    if (online != null) {
      return Optional.ofNullable(online.getName());
    }
    return Optional.ofNullable(Bukkit.getOfflinePlayer(uuid).getName());
  }
}

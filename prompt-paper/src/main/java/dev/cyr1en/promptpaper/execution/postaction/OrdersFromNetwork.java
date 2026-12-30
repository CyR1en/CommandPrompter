package dev.cyr1en.promptpaper.execution.postaction;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchSanitizer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Runs commands of the shared presets for a prompt on another server, as this server's console.
 *
 * <p>The other server says only which command it is and what goes into the gaps. Any server with
 * the key can send anything, so the command comes from this server's own copy of the file and each
 * value stays the text it is.
 */
public final class OrdersFromNetwork {
  private final CommandPrompter plugin;

  public OrdersFromNetwork(CommandPrompter plugin) {
    this.plugin = plugin;
  }

  public void register() {
    plugin.network().on(Message.ActionsHere.class, this::received);
  }

  private void received(Player picked, Message.ActionsHere order) {
    var action = plugin.getPresetRegistry().shared().elsewhere().get(order.path());
    if (action == null || action.runOn().onProxy()) {
      refuse(order, "this server's copy of presets.json has no such command for a picked player");
      return;
    }
    var command = action.command().source();
    boolean guarded = !action.allowArgs();
    var hash = action.runOn().hash(action.executeAs(), guarded, action.delayTicks(), command);
    if (!hash.equals(order.hash())) {
      refuse(order, "this server's copy of presets.json says something else there");
      return;
    }
    var problem = SharedCommand.problem(command, guarded, order.values());
    if (problem != null) {
      refuse(order, problem);
      return;
    }
    var line = SharedCommand.line(command, order.values());
    plugin
        .getPluginLogger()
        .info(
            "Running the shared command "
                + order.path()
                + ", started by "
                + DispatchSanitizer.sanitizeDetail(order.startedBy()));
    // The proxy has waited for the delay, because the player may have moved here meanwhile.
    plugin.getScheduler().runSync(() -> run(picked, order, line));
  }

  private void run(Player picked, Message.ActionsHere order, String line) {
    if (!plugin.isPluginActive()) return;
    if (!picked.isOnline()) {
      refuse(order, "the picked player has just left this server");
      return;
    }
    try {
      if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line)) {
        refuse(order, "this server does not know the command");
      }
    } catch (RuntimeException e) {
      refuse(order, String.valueOf(e.getMessage()));
    }
  }

  private void refuse(Message.ActionsHere order, String reason) {
    plugin
        .getPluginLogger()
        .warn(
            "The shared command "
                + DispatchSanitizer.sanitizeDetail(order.path())
                + ", started by "
                + DispatchSanitizer.sanitizeDetail(order.startedBy())
                + ", did not run: "
                + DispatchSanitizer.sanitizeDetail(reason));
  }
}

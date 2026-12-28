package dev.cyr1en.promptpaper.execution.postaction;

import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptnetwork.Holes;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchSanitizer;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateLimits;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import java.util.List;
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
    var shared = plugin.getPresetRegistry().shared();
    if (!shared.hash().equals(order.presets())) {
      refuse(order, "this server uses another presets.json");
      return;
    }
    var action = shared.elsewhere().get(order.path());
    if (action == null || action.runOn().onProxy()) {
      refuse(order, "it does not run on the server of a picked player");
      return;
    }
    var problem = problem(action, order.values());
    if (problem != null) {
      refuse(order, problem);
      return;
    }
    var line =
        DispatchSanitizer.stripLeadingSlash(
            Holes.fill(Holes.split(action.command().source()), order.values()));
    if (line.length() > ActionTemplateLimits.MAX_OUTPUT_LENGTH) {
      refuse(order, "the command is too long");
      return;
    }
    plugin
        .getPluginLogger()
        .info(
            "Running the shared command "
                + order.path()
                + ", started by "
                + DispatchSanitizer.sanitizeDetail(order.startedBy()));
    if (action.delayTicks() == 0) plugin.getScheduler().runSync(() -> run(order, line));
    else plugin.getScheduler().runLater(() -> run(order, line), action.delayTicks());
  }

  /** Why these values cannot go into this command, or null. */
  private static String problem(TrustedPresetAction action, List<String> values) {
    var gaps =
        RunOnOrders.gaps(
            ActionTemplateCompiler.compile(
                action.command().source(),
                TemplateSyntax.DEFAULT,
                ActionTrustLevel.TRUSTED_PRESET));
    if (values.size() != gaps.size()) {
      return "it has " + gaps.size() + " placeholders, not " + values.size();
    }
    for (int i = 0; i < gaps.size(); i++) {
      if (values.get(i).chars().anyMatch(c -> c < 0x20 || c == 0x7F)) {
        return "a value has control characters";
      }
      if (!action.allowArgs()
          && ConsoleAnswerRule.takesAnswer(gaps.get(i))
          && ConsoleAnswerRule.isUnsafe(values.get(i), false)) {
        return "an answer is not a single argument";
      }
    }
    return null;
  }

  private void run(Message.ActionsHere order, String line) {
    if (!plugin.isPluginActive()) return;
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

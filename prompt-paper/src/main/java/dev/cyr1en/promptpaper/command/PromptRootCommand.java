package dev.cyr1en.promptpaper.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.cyr1en.promptpaper.CommandPrompter;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.List;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /commandprompter} — composite root command. Owns the administrative and session
 * subcommands and prints help text when invoked with no arguments. The root itself has no
 * permission gate; each subcommand applies its own permission inside its own {@link #build()}
 * method, so a non-admin can run individual subcommands they have permission for.
 */
public class PromptRootCommand extends PromptCommand implements Command<CommandSourceStack> {

  private final List<PromptCommand> children;
  private final DoctorCommand doctor;

  public PromptRootCommand(CommandPrompter plugin) {
    super(plugin, "commandprompter", null, null, "Main CommandPrompter command", List.of("cmdp"));
    doctor = new DoctorCommand(plugin);
    this.children =
        List.of(
            new ReloadCommand(plugin),
            new CancelCommand(plugin),
            ApprovalAnswerCommand.approve(plugin),
            ApprovalAnswerCommand.deny(plugin),
            new VersionCommand(plugin),
            new MigrateCommand(plugin),
            new PresetCommand(plugin),
            new StudioCommand(plugin),
            doctor);
  }

  @Override
  public LiteralCommandNode<CommandSourceStack> build() {
    var literal = Commands.literal(name()).requires(src -> allowed(src.getSender())).executes(this);
    for (var child : children) {
      literal.then(child.build());
    }
    return literal.build();
  }

  @Override
  public int run(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
    sendHelp(context.getSource().getSender());
    return Command.SINGLE_SUCCESS;
  }

  /**
   * Sends the help text. Extracted from the Brigadier executor for direct unit testing with a mock
   * {@link CommandSender}.
   */
  public void sendHelp(CommandSender sender) {
    Player context = sender instanceof Player p ? p : null;
    var available =
        children.stream().filter(child -> child.allowed(sender)).map(PromptCommand::name).toList();
    var i18n = plugin.getConfigLoader().getI18n();
    var message = i18n.get("command.help.header", context);
    // These commands accept console calls to explain why only players can use them.
    if (context != null && available.contains("cancel")) {
      message = message.appendNewline().append(i18n.get("command.cancel.help", context));
    }
    if (context != null && available.contains("approve") && available.contains("deny")) {
      message = message.appendNewline().append(i18n.get("command.approval.help", context));
    }
    if (available.contains("reload")) {
      message = message.appendNewline().append(i18n.get("command.reload.help", context));
    }
    if (available.contains("version")) {
      message = message.appendNewline().append(i18n.get("command.version.help", context));
    }
    if (available.contains("migrate")) {
      message =
          message
              .appendNewline()
              .append(plugin.getConfigLoader().getI18n().get("command.migrate.help", context));
    }
    if (available.contains("preset")) {
      message =
          message
              .appendNewline()
              .append(plugin.getConfigLoader().getI18n().get("command.preset.help", context));
    }
    if (doctor.allowed(sender)) {
      message =
          message
              .appendNewline()
              .append(plugin.getConfigLoader().getI18n().get("command.doctor.help", context));
    }
    if (available.contains("studio")) {
      message = message.appendNewline().append(i18n.get("command.studio.help", context));
    }
    sender.sendMessage(message);
  }
}

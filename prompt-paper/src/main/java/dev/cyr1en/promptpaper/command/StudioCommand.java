package dev.cyr1en.promptpaper.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.studio.StudioBridge;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.List;
import java.util.function.Consumer;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;

/** No permission node or in-game administrator override grants Studio access. */
public final class StudioCommand extends PromptCommand {
  public StudioCommand(CommandPrompter plugin) {
    super(plugin, "studio", null, ConsoleCommandSender.class, "Pair Preset Studio", List.of());
  }

  private boolean local(CommandSourceStack source) {
    var sender = source.getSender();
    return allowed(sender)
        && !(sender instanceof RemoteConsoleCommandSender)
        && source.getExecutor() == null
        && sender == plugin.getServer().getConsoleSender();
  }

  @Override
  public LiteralCommandNode<CommandSourceStack> build() {
    return Commands.literal(name())
        .requires(this::local)
        .executes(ctx -> execute(ctx.getSource(), StudioBridge::start))
        .then(
            Commands.literal("status")
                .executes(ctx -> execute(ctx.getSource(), StudioBridge::status)))
        .then(
            Commands.literal("stop").executes(ctx -> execute(ctx.getSource(), StudioBridge::stop)))
        .then(
            Commands.literal("approve")
                .then(
                    Commands.argument("code", StringArgumentType.word())
                        .executes(
                            ctx ->
                                execute(
                                    ctx.getSource(),
                                    studio ->
                                        studio.approve(
                                            StringArgumentType.getString(ctx, "code"))))))
        .then(
            Commands.literal("apply")
                .then(
                    Commands.argument("code", StringArgumentType.word())
                        .executes(
                            ctx ->
                                execute(
                                    ctx.getSource(),
                                    studio ->
                                        studio.apply(StringArgumentType.getString(ctx, "code"))))))
        .build();
  }

  private int execute(CommandSourceStack source, Consumer<StudioBridge> action) {
    if (!local(source) || plugin.getStudio() == null) return 0;
    action.accept(plugin.getStudio());
    return 1;
  }
}

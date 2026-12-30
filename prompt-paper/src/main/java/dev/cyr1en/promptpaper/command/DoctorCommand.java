package dev.cyr1en.promptpaper.command;

import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Entity;

/** Read-only diagnostics for the active plugin, with an optional local JSON export. */
public final class DoctorCommand extends PromptCommand {
  public DoctorCommand(CommandPrompter plugin) {
    super(
        plugin, "doctor", "promptpaper.doctor", null, "Inspect CommandPrompter health", List.of());
  }

  @Override
  public LiteralCommandNode<CommandSourceStack> build() {
    return Commands.literal(name())
        .requires(src -> allowed(src.getSender()))
        .executes(ctx -> execute(ctx.getSource().getSender(), false))
        .then(
            Commands.literal("export")
                .requires(src -> allowed(src.getSender()))
                .executes(ctx -> execute(ctx.getSource().getSender(), true)))
        .build();
  }

  int execute(CommandSender sender, boolean export) {
    if (!allowed(sender)) return 0;
    var i18n = plugin.getConfigLoader().getI18n();
    var report = DoctorReport.capture(plugin);
    sender.sendMessage(render(i18n, report));
    if (!export) return 1;

    var folder = plugin.getDataFolder().toPath();
    try {
      var reply = exportReply(sender);
      plugin
          .getScheduler()
          .runAsync(
              () -> {
                Component result;
                try {
                  var name = report.export(folder);
                  result = i18n.get("command.doctor.export.saved", Placeholder.of("file", name));
                } catch (IOException | RuntimeException failure) {
                  result = i18n.get("command.doctor.export.failed");
                }
                try {
                  reply.accept(result);
                } catch (RuntimeException retired) {
                  // The sender or plugin may have retired during the write.
                }
              });
    } catch (RuntimeException unavailable) {
      sender.sendMessage(i18n.get("command.doctor.export.failed"));
      return 0;
    }
    return 1;
  }

  /** Capture the sender's scheduler or location before leaving the command thread. */
  private Consumer<Component> exportReply(CommandSender sender) {
    if (sender instanceof Entity entity) {
      var scheduler = entity.getScheduler();
      return message -> scheduler.run(plugin, task -> sender.sendMessage(message), () -> {});
    }
    if (sender instanceof BlockCommandSender block) {
      var location = block.getBlock().getLocation().clone();
      var scheduler = plugin.getServer().getRegionScheduler();
      return message -> scheduler.run(plugin, location, task -> sender.sendMessage(message));
    }
    // RCON collects only messages sent before the command returns.
    var destination =
        sender instanceof RemoteConsoleCommandSender
            ? plugin.getServer().getConsoleSender()
            : sender;
    return message -> plugin.getScheduler().runSync(() -> destination.sendMessage(message));
  }

  // Deliberately context-free. Displaying diagnostics must never run a PlaceholderAPI expansion.
  static Component render(PaperI18n i18n, DoctorReport report) {
    var lines = new ArrayList<Component>();
    lines.add(
        i18n.get(
            "command.doctor.versions",
            value("plugin", report.pluginVersion()),
            value("minecraft", report.minecraftVersion()),
            value("build", report.serverBuild())));
    var ui = report.uiProvider();
    if (ui == null) {
      lines.add(i18n.get("command.doctor.ui.unavailable"));
    } else if (ui.selected()) {
      lines.add(i18n.get("command.doctor.ui", value("target", ui.target())));
    } else {
      lines.add(i18n.get("command.doctor.ui.missing"));
    }

    var hooks = report.activeHooks();
    lines.add(
        i18n.get(
            "command.doctor.hooks",
            value("count", hooks == null ? null : hooks.size()),
            value("names", hooks == null || hooks.isEmpty() ? "—" : String.join(", ", hooks))));
    var placeholders =
        report.placeholderApi() == null
            ? Component.text("PlaceholderAPI ?")
            : i18n.get(
                report.placeholderApi()
                    ? "command.doctor.papi.ready"
                    : "command.doctor.papi.inactive");
    var forms =
        switch (report.bedrockForms()) {
          case DISABLED -> i18n.get("command.doctor.bedrock.disabled");
          case READY -> i18n.get("command.doctor.bedrock.ready");
          case FALLBACK -> i18n.get("command.doctor.bedrock.fallback");
          case null -> Component.text("Bedrock ?");
        };
    lines.add(placeholders.append(Component.text(" · ")).append(forms));

    var presets = report.presets();
    lines.add(
        i18n.get(
            "command.doctor.presets",
            value("prompts", presets == null ? null : presets.prompts()),
            value("posts", presets == null ? null : presets.postCommands()),
            value("gates", presets == null ? null : presets.approvalGates()),
            value("conditional", presets == null ? null : presets.conditionalPostCommands())));
    switch (presets == null ? null : presets.shared()) {
      case USED -> {
        lines.add(i18n.get("command.doctor.shared.used"));
        warning(lines, i18n, "shared.replaced", presets.sharedReplaced());
      }
      case OWN_SYNTAX -> lines.add(i18n.get("command.doctor.shared.syntax"));
      case MISSING -> lines.add(i18n.get("command.doctor.shared.missing"));
      case REFUSED -> lines.add(i18n.get("command.doctor.shared.refused"));
      case NONE -> {}
      case null -> {}
    }
    lines.add(
        i18n.get(
            "command.doctor.activity",
            value("sessions", report.activeSessions()),
            value("approvals", report.pendingApprovals())));
    var network =
        switch (report.network()) {
          case LINKED -> "linked";
          case SILENT -> "silent";
          case WRONG_KEY -> "key";
          case OTHER_VERSION -> "version";
          case OTHER_ID -> "forwarding";
          case SWITCHED_OFF -> "off";
          case NOBODY -> "nobody";
          case null -> null;
        };
    lines.add(
        network == null
            ? Component.text("Network ?")
            : i18n.get("command.doctor.network." + network));

    var checks = report.activeConfiguration();
    var statusKey =
        switch (report.validation()) {
          case PASSED -> "command.doctor.config.ok";
          case WARNINGS -> "command.doctor.config.warning";
          case INCOMPLETE -> "command.doctor.config.incomplete";
        };
    lines.add(
        i18n.get(statusKey, value("validators", checks == null ? null : checks.validators())));
    if (checks != null) {
      if (checks.syntaxWarning()) lines.add(i18n.get("command.doctor.syntax"));
      warning(lines, i18n, "clamped", checks.clampedValues());
      warning(lines, i18n, "models", checks.ignoredItemModels());
      warning(lines, i18n, "validators", checks.incompleteValidators());
      warning(lines, i18n, "ids", checks.unusablePresetIds());
      warning(lines, i18n, "references.validators", checks.unresolvedValidators());
      warning(lines, i18n, "references.categories", checks.unresolvedCategories());
      if (checks.unresolvedValidators() == null || checks.unresolvedCategories() == null) {
        lines.add(i18n.get("command.doctor.references.incomplete"));
      } else if (checks.unresolvedValidators() == 0 && checks.unresolvedCategories() == 0) {
        lines.add(i18n.get("command.doctor.references.ok"));
      }
    }
    return Component.join(JoinConfiguration.newlines(), lines);
  }

  private static void warning(List<Component> lines, PaperI18n i18n, String key, Integer count) {
    if (count != null && count > 0) {
      lines.add(i18n.get("command.doctor." + key, value("count", count)));
    }
  }

  private static Placeholder value(String name, Object value) {
    return Placeholder.of(name, value == null ? "?" : value.toString());
  }
}

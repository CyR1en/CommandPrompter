package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PromptRootCommandTest {

  private CommandPrompter plugin;
  private PaperConfigLoader configLoader;

  @BeforeEach
  void setUp() {
    plugin = mock(CommandPrompter.class);
    configLoader = mock(PaperConfigLoader.class);
    var i18n = mock(PaperI18n.class);
    when(i18n.get(anyString())).thenReturn(Component.empty());
    when(i18n.get(anyString(), nullable(Player.class))).thenReturn(Component.empty());
    when(configLoader.getI18n()).thenReturn(i18n);
    when(plugin.getConfigLoader()).thenReturn(configLoader);
  }

  @Test
  void buildReturnsLiteralWithSubcommands() {
    var root = new PromptRootCommand(plugin);
    var node = root.build();
    assertNotNull(node);
    assertEquals(9, node.getChildren().size());
    assertNotNull(node.getChild("studio"));
    assertNotNull(node.getChild("doctor"));
    assertNotNull(node.getChild("approve"));
    assertNotNull(node.getChild("deny"));
    assertNull(node.getChild("patch"));
    assertNotNull(node.getChild("preset"));
  }

  @Test
  void studioHelpIsExclusiveToTheConsole() {
    var player = mock(Player.class);
    when(player.hasPermission("promptpaper.admin")).thenReturn(true);
    assertFalse(helpKeys(player).contains("command.studio.help"));
    assertTrue(helpKeys(mock(ConsoleCommandSender.class)).contains("command.studio.help"));
  }

  @Test
  void sendHelpSendsMessage() {
    var root = new PromptRootCommand(plugin);
    var sender = mock(CommandSender.class);
    root.sendHelp(sender);
    verify(sender, times(1)).sendMessage(any(Component.class));
  }

  @Test
  void sendHelpLooksUpSubcommandsWithThePlayerContext() {
    var player = mock(org.bukkit.entity.Player.class);
    when(player.hasPermission("promptpaper.admin")).thenReturn(true);

    new PromptRootCommand(plugin).sendHelp(player);

    for (var command : List.of("migrate", "preset")) {
      verify(configLoader.getI18n()).get("command." + command + ".help", player);
    }
  }

  @Test
  void ordinaryPlayerSeesOnlyPermittedActionsAndLocalizedHeader() {
    var player = mock(Player.class);
    when(player.hasPermission("promptpaper.cancel")).thenReturn(true);
    when(player.hasPermission("promptpaper.version")).thenReturn(true);
    assertEquals(
        List.of(
            "command.help.header",
            "command.cancel.help",
            "command.approval.help",
            "command.version.help"),
        helpKeys(player));
  }

  @Test
  void permissionlessPlayerCanStillAnswerAnApproval() {
    assertEquals(
        List.of("command.help.header", "command.approval.help"), helpKeys(mock(Player.class)));
  }

  @Test
  void consoleDoesNotSeePlayerOnlyActionsEvenWithAdmin() {
    var console = mock(CommandSender.class);
    when(console.hasPermission("promptpaper.admin")).thenReturn(true);
    var keys = helpKeys(console);
    assertTrue(
        keys.containsAll(
            List.of(
                "command.help.header",
                "command.reload.help",
                "command.version.help",
                "command.migrate.help",
                "command.preset.help")));
    assertFalse(keys.contains("command.cancel.help"));
    assertFalse(keys.contains("command.approval.help"));
    verify(configLoader.getI18n()).get("command.help.header", (Player) null);
  }

  @Test
  void individualAdminCommandsDoNotGrantOtherHelpEntries() {
    var sender = mock(CommandSender.class);
    when(sender.hasPermission("promptpaper.preset")).thenReturn(true);
    when(sender.hasPermission("promptpaper.reload")).thenReturn(true);
    assertEquals(
        List.of("command.help.header", "command.reload.help", "command.preset.help"),
        helpKeys(sender));
  }

  private List<String> helpKeys(CommandSender sender) {
    when(configLoader.getI18n().get(anyString(), nullable(Player.class)))
        .thenAnswer(call -> Component.text(call.<String>getArgument(0)));
    new PromptRootCommand(plugin).sendHelp(sender);
    var message = ArgumentCaptor.forClass(Component.class);
    verify(sender).sendMessage(message.capture());
    return PlainTextComponentSerializer.plainText().serialize(message.getValue()).lines().toList();
  }

  @Test
  void allowedHasNoPermissionOrFilter() {
    var root = new PromptRootCommand(plugin);
    var sender = mock(CommandSender.class);
    assertTrue(root.allowed(sender));
  }

  @Test
  void buildAttachesCancelSubcommandWithoutAdminGate() {
    var root = new PromptRootCommand(plugin);
    var node = root.build();
    var cancelLiteral =
        node.getChildren().stream()
            .filter(c -> "cancel".equals(c.getName()))
            .findFirst()
            .orElseThrow();
    var cancelCommand = (CancelCommand) cancelLiteral.getCommand();
    var nonAdmin = mock(CommandSender.class);
    when(nonAdmin.hasPermission("promptpaper.cancel")).thenReturn(true);
    assertTrue(cancelCommand.allowed(nonAdmin));
  }

  @Test
  void buildAttachesApproveAndDenyWithoutPermission() {
    var root = new PromptRootCommand(plugin);
    var node = root.build();
    var ordinary = mock(CommandSender.class);
    for (var name : List.of("approve", "deny")) {
      var child = node.getChild(name);
      assertNotNull(child, name);
      assertTrue(child.canUse(sourceOf(ordinary)), name + " must be usable without permissions");
    }
  }

  private static io.papermc.paper.command.brigadier.CommandSourceStack sourceOf(
      CommandSender sender) {
    var source = mock(io.papermc.paper.command.brigadier.CommandSourceStack.class);
    when(source.getSender()).thenReturn(sender);
    return source;
  }
}

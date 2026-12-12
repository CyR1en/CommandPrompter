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
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
    assertEquals(8, node.getChildren().size());
    assertNotNull(node.getChild("doctor"));
    assertNotNull(node.getChild("approve"));
    assertNotNull(node.getChild("deny"));
    assertNull(node.getChild("patch"));
    assertNotNull(node.getChild("preset"));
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

    for (var command : java.util.List.of("migrate", "preset")) {
      verify(configLoader.getI18n()).get("command." + command + ".help", player);
    }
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
    for (var name : java.util.List.of("approve", "deny")) {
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

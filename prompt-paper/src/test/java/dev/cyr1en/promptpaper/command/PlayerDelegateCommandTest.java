package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.CommandPrompterConfig;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.ScreenManager.DispatchMode;
import net.kyori.adventure.text.Component;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class PlayerDelegateCommandTest extends MockBukkitTest {

  private PlayerDelegateCommand cmd;
  private ScreenManager screenManager;
  private CommandPrompterConfig config;

  @BeforeEach
  void setUp() {
    pluginLogger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(pluginLogger);
    screenManager = mock(ScreenManager.class);
    var loader = mock(PaperConfigLoader.class);
    config = mock(CommandPrompterConfig.class);

    when(config.getPermissionAttachment("GAMEMODE"))
        .thenReturn(new String[] {"bukkit.command.gamemode"});
    when(config.getPermissionKeys()).thenReturn(new String[] {"GAMEMODE"});

    var delegateI18n = mock(PaperI18n.class);
    when(delegateI18n.get(
            eq("command.delegate.unknown_permission"), isNull(), any(Placeholder[].class)))
        .thenReturn(Component.text("Unknown permission key."));
    when(delegateI18n.get(
            eq("command.delegate.unknown_permission"), any(Player.class), any(Placeholder[].class)))
        .thenReturn(Component.text("Unknown permission key."));
    when(loader.getI18n()).thenReturn(delegateI18n);
    when(loader.getConfig()).thenReturn(config);

    var engine = mock(dev.cyr1en.promptpaper.engine.PromptEngine.class);
    when(plugin.getEngine()).thenReturn(engine);

    when(plugin.getScreenManager()).thenReturn(screenManager);
    when(plugin.getConfigLoader()).thenReturn(loader);

    cmd = new PlayerDelegateCommand(plugin);
  }

  @Test
  void stripsLeadingSlashAndReplacesTargetPlayer() {
    PlayerMock target = createPlayer("Alice");
    var sender = mock(ConsoleCommandSender.class);
    when(sender.getName()).thenReturn("Console");

    var result = cmd.executeDispatch(sender, target, "GAMEMODE", "/msg %target_player% hi");

    assertEquals(com.mojang.brigadier.Command.SINGLE_SUCCESS, result);
    verify(screenManager, times(1))
        .startDelegatedSession(
            target, "msg %target_player% hi", DispatchMode.ATTACHMENT, "GAMEMODE");
    verify(pluginLogger).info("Console used /playerdelegate permKey=GAMEMODE");
  }

  @Test
  void unknownPermissionKeySendsErrorAndDoesNotStartSession() {
    PlayerMock target = createPlayer("Bob");
    var sender = mock(ConsoleCommandSender.class);

    when(config.getPermissionAttachment("NOPE")).thenReturn(new String[0]);

    var result = cmd.executeDispatch(sender, target, "NOPE", "some command");

    assertEquals(com.mojang.brigadier.Command.SINGLE_SUCCESS, result);
    verify(sender, times(1)).sendMessage(any(net.kyori.adventure.text.Component.class));
    verify(screenManager, never()).startDelegatedSession(any(), any(), any(), any());
  }

  @Test
  @SuppressWarnings("unchecked")
  void buildTakesAMultiPlayerSelectorTarget() {
    var playersType =
        (com.mojang.brigadier.arguments.ArgumentType<
                io.papermc.paper.command.brigadier.argument.resolvers.selector
                    .PlayerSelectorArgumentResolver>)
            mock(com.mojang.brigadier.arguments.ArgumentType.class);
    try (var types =
        org.mockito.Mockito.mockStatic(
            io.papermc.paper.command.brigadier.argument.ArgumentTypes.class)) {
      types
          .when(io.papermc.paper.command.brigadier.argument.ArgumentTypes::players)
          .thenReturn(playersType);

      var node = cmd.build();

      assertEquals("playerdelegate", node.getLiteral());
      var target = (com.mojang.brigadier.tree.ArgumentCommandNode<?, ?>) node.getChild("target");
      assertSame(playersType, target.getType());
      assertNotNull(target.getChild("permissionKey").getChild("command").getCommand());
      types.verify(io.papermc.paper.command.brigadier.argument.ArgumentTypes::player, never());
    }
  }

  @Test
  void allowedRequiresConsoleAndPermission() {
    var console = mock(ConsoleCommandSender.class);
    when(console.hasPermission("promptpaper.playerdelegate")).thenReturn(true);
    assertTrue(cmd.allowed(console));

    var noPerm = mock(ConsoleCommandSender.class);
    when(noPerm.hasPermission("promptpaper.playerdelegate")).thenReturn(false);
    assertFalse(cmd.allowed(noPerm));
  }
}

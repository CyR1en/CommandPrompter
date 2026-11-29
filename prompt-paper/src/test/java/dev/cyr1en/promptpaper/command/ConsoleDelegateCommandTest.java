package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.ScreenManager.DispatchMode;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class ConsoleDelegateCommandTest extends MockBukkitTest {

  private ConsoleDelegateCommand cmd;
  private ScreenManager screenManager;

  @BeforeEach
  void setUp() {
    pluginLogger = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(pluginLogger);
    screenManager = mock(ScreenManager.class);
    var loader = mock(PaperConfigLoader.class);
    var engine = mock(dev.cyr1en.promptpaper.engine.PromptEngine.class);
    when(plugin.getScreenManager()).thenReturn(screenManager);
    when(plugin.getConfigLoader()).thenReturn(loader);
    when(plugin.getEngine()).thenReturn(engine);
    cmd = new ConsoleDelegateCommand(plugin);
  }

  @Test
  void stripsLeadingSlash() {
    PlayerMock target = createPlayer("Target");
    cmd.startSession("Console", target, "/mycommand foo");
    verify(screenManager, times(1))
        .startDelegatedSession(target, "mycommand foo", DispatchMode.CONSOLE, null);
    verify(pluginLogger).info("Console used /consoledelegate");
  }

  @Test
  void replacesTargetPlayerPlaceholder() {
    PlayerMock target = createPlayer("Alice");
    cmd.startSession("Console", target, "msg %target_player% hi");
    verify(screenManager, times(1))
        .startDelegatedSession(target, "msg %target_player% hi", DispatchMode.CONSOLE, null);
  }

  @Test
  void noLeadingSlashNoReplacement() {
    PlayerMock target = createPlayer("Bob");
    cmd.startSession("Console", target, "plain command");
    verify(screenManager, times(1))
        .startDelegatedSession(target, "plain command", DispatchMode.CONSOLE, null);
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

      assertEquals("consoledelegate", node.getLiteral());
      var target = (com.mojang.brigadier.tree.ArgumentCommandNode<?, ?>) node.getChild("target");
      assertSame(playersType, target.getType());
      assertNotNull(target.getChild("command").getCommand());
      types.verify(
          io.papermc.paper.command.brigadier.argument.ArgumentTypes::player,
          org.mockito.Mockito.never());
    }
  }

  @Test
  void runStartsASessionForEveryResolvedTarget() throws Exception {
    PlayerMock first = createPlayer("First");
    PlayerMock second = createPlayer("Second");
    var resolver =
        mock(
            io.papermc.paper.command.brigadier.argument.resolvers.selector
                .PlayerSelectorArgumentResolver.class);
    var source = mock(io.papermc.paper.command.brigadier.CommandSourceStack.class);
    when(source.getSender()).thenReturn(mock(ConsoleCommandSender.class));
    when(resolver.resolve(source)).thenReturn(java.util.List.of(first, second));
    @SuppressWarnings("unchecked")
    com.mojang.brigadier.context.CommandContext<
            io.papermc.paper.command.brigadier.CommandSourceStack>
        context = mock(com.mojang.brigadier.context.CommandContext.class);
    when(context.getSource()).thenReturn(source);
    when(context.getArgument(
            "target",
            io.papermc.paper.command.brigadier.argument.resolvers.selector
                .PlayerSelectorArgumentResolver.class))
        .thenReturn(resolver);
    when(context.getArgument("command", String.class)).thenReturn("say hi");

    cmd.run(context);

    verify(screenManager).startDelegatedSession(first, "say hi", DispatchMode.CONSOLE, null);
    verify(screenManager).startDelegatedSession(second, "say hi", DispatchMode.CONSOLE, null);
  }

  @Test
  void allowedRequiresConsoleAndPermission() {
    var console = mock(ConsoleCommandSender.class);
    when(console.hasPermission("promptpaper.consoledelegate")).thenReturn(true);
    assertTrue(cmd.allowed(console));

    var fakeConsole = mock(ConsoleCommandSender.class);
    when(fakeConsole.hasPermission("promptpaper.consoledelegate")).thenReturn(false);
    assertFalse(cmd.allowed(fakeConsole));
  }
}

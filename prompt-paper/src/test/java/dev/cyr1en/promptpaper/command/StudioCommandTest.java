package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.mojang.brigadier.CommandDispatcher;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.studio.StudioBridge;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class StudioCommandTest extends MockBukkitTest {
  @Test
  void onlyTheActualConsoleMayApproveOrStartASession() throws Exception {
    var bridge = mock(StudioBridge.class);
    when(plugin.getStudio()).thenReturn(bridge);
    var source = mock(CommandSourceStack.class);
    var dispatcher = new CommandDispatcher<CommandSourceStack>();
    var root = new PromptRootCommand(plugin).build();
    dispatcher.getRoot().addChild(root);
    var studio = root.getChild("studio");
    for (var sender :
        java.util.List.of(
            mock(Player.class),
            mock(ConsoleCommandSender.class),
            mock(RemoteConsoleCommandSender.class),
            mock(BlockCommandSender.class))) {
      when(sender.hasPermission("promptpaper.admin")).thenReturn(true);
      when(source.getSender()).thenReturn(sender);
      assertFalse(studio.canUse(source));
    }
    when(source.getSender()).thenReturn(server.getConsoleSender());
    when(source.getExecutor()).thenReturn(mock(Player.class));
    assertFalse(studio.canUse(source));
    when(source.getExecutor()).thenReturn(null);
    assertTrue(studio.canUse(source));
    verifyNoInteractions(bridge);
    for (var command :
        java.util.List.of("", " status", " approve 01234567", " apply 123456789abc", " stop")) {
      assertEquals(1, dispatcher.execute("commandprompter studio" + command, source));
    }
    verify(bridge).start();
    verify(bridge).status();
    verify(bridge).approve("01234567");
    verify(bridge).apply("123456789abc");
    verify(bridge).stop();
  }
}

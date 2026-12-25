package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.command.ConsoleDelegateCommand;
import dev.cyr1en.promptpaper.command.PlayerDelegateCommand;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.listener.PlayerCommandListener;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The typed or authored leading slash is removed once, where a command enters the plugin. A slash
 * left after that is part of the label: WorldEdit registers {@code //set} as the Bukkit command
 * {@code /set}, and a plugin may own a separate {@code set}.
 */
class LeadingSlashIntegrationTest extends MockBukkitTest {

  private PromptEngine engine;
  private ScreenManager screenManager;
  private PlayerCommandListener listener;
  private List<String> slashSet;
  private List<String> plainSet;

  @BeforeEach
  void init() {
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    engine = new PromptEngine(plugin, scheduler);
    var factory = new PromptFactory(plugin);
    screenManager = new ScreenManager(plugin, engine, factory, scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    when(plugin.getPromptFactory()).thenReturn(factory);
    when(plugin.getScreenManager()).thenReturn(screenManager);
    listener = new PlayerCommandListener(plugin, screenManager, engine);
    slashSet = capture("/set");
    plainSet = capture("set");
  }

  private List<String> capture(String name) {
    var dispatched = new CopyOnWriteArrayList<String>();
    server
        .getCommandMap()
        .register(
            "test",
            new Command(name) {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                dispatched.add(sender.getName() + ":" + String.join(" ", args));
                return true;
              }
            });
    return dispatched;
  }

  private void answer(Player player, String answer) {
    assertTrue(screenManager.hasChatScreen(player), "a chat prompt should be open");
    screenManager.handleChatInput(player, answer);
    performTicks(5);
  }

  @Test
  void playerTypedDoubleSlashCommandRunsTheSlashLabel() {
    var player = createPlayer("Builder");
    var event = new PlayerCommandPreprocessEvent(player, "//set <Block?>");

    listener.onPlayerCommand(event);
    assertTrue(event.isCancelled());
    answer(player, "stone");

    assertEquals(List.of("Builder:stone"), slashSet);
    assertTrue(plainSet.isEmpty(), "dispatched as set: " + plainSet);
  }

  @Test
  void playerTypedSingleSlashCommandStillRunsItsLabel() {
    var player = createPlayer("Builder");

    listener.onPlayerCommand(new PlayerCommandPreprocessEvent(player, "/set <Block?>"));
    answer(player, "stone");

    assertEquals(List.of("Builder:stone"), plainSet);
    assertTrue(slashSet.isEmpty());
  }

  @Test
  void consoleDelegatedDoubleSlashCommandRunsTheSlashLabel() {
    var player = createPlayer("Builder");

    new ConsoleDelegateCommand(plugin).startSession("Console", player, "//set <Block?>");
    performTicks(1);
    answer(player, "stone");

    assertEquals(List.of("CONSOLE:stone"), slashSet);
    assertTrue(plainSet.isEmpty(), "dispatched as set: " + plainSet);
  }

  @Test
  void playerDelegatedDoubleSlashCommandRunsTheSlashLabel() {
    when(config.getPermissionAttachment("BUILD")).thenReturn(new String[] {"p.build"});
    var player = createPlayer("Builder");
    var console = mock(ConsoleCommandSender.class);
    when(console.getName()).thenReturn("Console");

    new PlayerDelegateCommand(plugin).executeDispatch(console, player, "BUILD", "//set <Block?>");
    performTicks(1);
    answer(player, "stone");

    assertEquals(List.of("Builder:stone"), slashSet);
    assertTrue(plainSet.isEmpty(), "dispatched as set: " + plainSet);
  }

  @Test
  void doubleSlashPostCommandRunsTheSlashLabel() {
    var player = createPlayer("Builder");
    var said = capture("note");

    listener.onPlayerCommand(
        new PlayerCommandPreprocessEvent(player, "/note <Block?> <!//set {0}>"));
    answer(player, "stone");

    assertEquals(List.of("Builder:stone"), said);
    assertEquals(List.of("Builder:stone"), slashSet);
    assertTrue(plainSet.isEmpty(), "post-command dispatched as set: " + plainSet);
  }
}

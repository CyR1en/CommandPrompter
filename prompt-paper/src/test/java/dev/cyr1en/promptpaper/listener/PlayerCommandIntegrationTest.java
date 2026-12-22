package dev.cyr1en.promptpaper.listener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.config.RecordConfigLoader;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.CommandPrompterConfig;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.custom.CustomScreenRegistry;
import dev.cyr1en.promptpaper.custom.ScreenKeyResolver;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.item.ItemPromptScreen;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import dev.cyr1en.promptui.InputScreen;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Drives the real {@link PlayerCommandListener}, {@link PromptEngine} and {@link ScreenManager}
 * together with a player-typed command.
 */
class PlayerCommandIntegrationTest extends MockBukkitTest {

  @Test
  void commandStaysCancelledWhenItsScreenIsUnregisteredBeforeItOpens() {
    var registry = new CustomScreenRegistry();
    var owner = mock(Plugin.class);
    when(owner.isEnabled()).thenReturn(true);
    when(owner.getName()).thenReturn("ExampleProvider");
    registry.registerScreen(owner, "examplescreen", (p, context) -> mock(InputScreen.class));
    var engine = new PromptEngine(plugin, scheduler, new ScreenKeyResolver(registry, Map::of));
    var unregistered = new AtomicBoolean();
    // The provider unregisters (from another region on Folia) after the screen is resolved and
    // before it is linked; the failed start tears the session down.
    var screenManager =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            null,
            p -> {
              if (unregistered.compareAndSet(false, true)) registry.unregisterScreens(owner);
              return (task, retired) -> task.run();
            });
    var player = createPlayer("Typer");
    var event = new PlayerCommandPreprocessEvent(player, "/say <examplescreen:Choose>");

    new PlayerCommandListener(plugin, screenManager, engine).onPlayerCommand(event);

    assertTrue(unregistered.get(), "the provider must unregister during startup");
    assertFalse(engine.hasActiveSession(player));
    assertTrue(event.isCancelled(), "the raw command with its tag text must not run");
  }

  @Test
  void commandStaysCancelledWhenAFailedScreenStartDiscardsTheSession() {
    var registry = new CustomScreenRegistry();
    var owner = mock(Plugin.class);
    when(owner.isEnabled()).thenReturn(true);
    when(owner.getName()).thenReturn("ExampleProvider");
    registry.registerScreen(owner, "examplescreen", (p, context) -> mock(InputScreen.class));
    var engine = new PromptEngine(plugin, scheduler, new ScreenKeyResolver(registry, Map::of));
    // The player's scheduler retires while the screen opens. The retirement discards the session
    // and with it the engine's per-player record of this command's outcome.
    var screenManager =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            null,
            p ->
                (task, retired) -> {
                  if (retired != null) retired.run();
                });
    var player = createPlayer("Typer");
    var event = new PlayerCommandPreprocessEvent(player, "/say <examplescreen:Choose>");

    new PlayerCommandListener(plugin, screenManager, engine).onPlayerCommand(event);

    assertFalse(engine.hasActiveSession(player));
    assertTrue(engine.lastInterceptResult(player).isEmpty(), "the record must be gone");
    assertTrue(event.isCancelled(), "the raw command with its tag text must not run");
  }

  @TempDir Path dataFolder;

  private PromptEngine engine;
  private ScreenManager screenManager;
  private PlayerCommandListener listener;

  /** Real engine and screen manager over the suite's mocked configuration. */
  private void wire(Map<String, ScreenType> mappings) {
    when(promptConfig.getScreenMappings()).thenReturn(mappings);
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    engine = new PromptEngine(plugin, scheduler);
    var factory = new PromptFactory(plugin);
    screenManager = new ScreenManager(plugin, engine, factory, scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    when(plugin.getPromptFactory()).thenReturn(factory);
    when(plugin.getScreenManager()).thenReturn(screenManager);
    listener = new PlayerCommandListener(plugin, screenManager, engine);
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
                dispatched.add(label + " " + String.join(" ", args));
                return true;
              }
            });
    return dispatched;
  }

  private PlayerCommandPreprocessEvent type(Player player, String message) {
    var event = new PlayerCommandPreprocessEvent(player, message);
    listener.onPlayerCommand(event);
    return event;
  }

  @Test
  void malformedTagIsCancelledNeverDispatchedAndExplained() {
    wire(Map.of("", ScreenType.CHAT));
    var said = capture("say");
    when(i18n.get(eq("prompt.error.malformed_tag"), any(Player.class)))
        .thenReturn(Component.text("malformed"));
    var player = createPlayer("Typer");

    var event = type(player, "/say <c:\"Confirm? | Yes | No>");
    performTicks(5);

    assertTrue(event.isCancelled());
    assertFalse(engine.hasActiveSession(player));
    assertTrue(said.isEmpty(), "dispatched: " + said);
    assertEquals("malformed", plainText(((org.mockbukkit.mockbukkit.entity.PlayerMock) player)));
  }

  @Test
  void bracesAndBackslashesAroundAPromptAreDispatchedExactlyAsAssembled() {
    wire(Map.of("", ScreenType.CHAT, "a", ScreenType.CHAT));
    var told = capture("tellraw");
    var player = createPlayer("Typer");

    var event = type(player, "/tellraw @a {\"text\":\"C:\\dir <a:Msg>\"}");
    assertTrue(event.isCancelled());
    assertTrue(screenManager.hasChatScreen(player), "the prompt must be shown");
    screenManager.handleChatInput(player, "hello");
    performTicks(5);

    assertEquals(List.of("tellraw @a {\"text\":\"C:\\dir hello\"}"), told);
  }

  @Test
  void defaultConfigurationTellsAnItemPromptFromMiniMessageFormatting() {
    var loader = new RecordConfigLoader(dataFolder.toFile());
    when(configLoader.getConfig())
        .thenReturn(
            loader.getConfig(CommandPrompterConfig.class, CommandPrompterConfig.Sections::read));
    var defaults =
        loader.getConfig(
            PromptConfig.class,
            document -> PromptConfig.Sections.read(document, new JsRuntime(), warning -> {}));
    when(configLoader.getPromptConfig()).thenReturn(defaults);
    engine = new PromptEngine(plugin, scheduler);
    var factory = new PromptFactory(plugin);
    screenManager = new ScreenManager(plugin, engine, factory, scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    when(plugin.getPromptFactory()).thenReturn(factory);
    when(plugin.getScreenManager()).thenReturn(screenManager);
    listener = new PlayerCommandListener(plugin, screenManager, engine);
    var player = createPlayer("Typer");
    // Enable-Permission is on by default.
    player.addAttachment(
        org.mockbukkit.mockbukkit.MockBukkit.createMockPlugin(), "promptpaper.use", true);
    player
        .getInventory()
        .setItemInMainHand(new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND));

    try (var bukkit = mockStatic(Bukkit.class, CALLS_REAL_METHODS)) {
      // MockBukkit implements chest creation only for legacy titles.
      bukkit
          .when(
              () ->
                  Bukkit.createInventory(
                      any(InventoryHolder.class), anyInt(), any(Component.class)))
          .thenAnswer(
              call ->
                  server.createInventory(
                      call.<InventoryHolder>getArgument(0), call.<Integer>getArgument(1)));

      var sell = type(player, "/sell <i:hand>");
      assertTrue(sell.isCancelled(), "the item prompt must be intercepted");
      assertInstanceOf(ItemPromptScreen.class, screenManager.getActiveScreen(player));
      screenManager.cancelAll(player);

      var formatted = type(player, "/say <red>hi</red>");
      assertFalse(formatted.isCancelled(), "MiniMessage formatting is not a prompt");
      assertFalse(engine.hasActiveSession(player));
    }
  }

  @Test
  void taggedCommandDuringAReloadIsCancelledAndExplainedButIgnoredCommandsPassThrough() {
    wire(Map.of("", ScreenType.CHAT));
    when(config.ignoredCommands()).thenReturn(List.of("ignoredcmd"));
    when(i18n.get(eq("prompt.error.reload_in_progress"), any(Player.class)))
        .thenReturn(Component.text("reloading"));
    var player = createPlayer("Typer");
    assertTrue(engine.beginReload());
    try {
      var tagged = type(player, "/say <Msg?>");
      assertTrue(tagged.isCancelled());
      assertFalse(engine.hasActiveSession(player));
      assertEquals("reloading", plainText((org.mockbukkit.mockbukkit.entity.PlayerMock) player));

      var ignored = type(player, "/ignoredcmd <Msg?>");
      assertFalse(ignored.isCancelled(), "Ignored-Commands must pass through");
      org.mockito.Mockito.verify(i18n, org.mockito.Mockito.times(1))
          .get(eq("prompt.error.reload_in_progress"), same(player));
    } finally {
      engine.endReload();
    }
  }

  private static String plainText(org.mockbukkit.mockbukkit.entity.PlayerMock player) {
    var message = player.nextComponentMessage();
    return message == null
        ? null
        : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
            .serialize(message);
  }
}

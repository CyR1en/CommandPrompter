package dev.cyr1en.promptpaper.listener;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.custom.CustomScreenRegistry;
import dev.cyr1en.promptpaper.custom.ScreenKeyResolver;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptui.InputScreen;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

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
}

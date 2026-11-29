package dev.cyr1en.promptpaper.listener;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.util.PluginLogger;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlayerCommandListenerTest extends MockBukkitTest {

  private ScreenManager screenManager;
  private PlayerCommandListener listener;
  private CommandPrompter plugin;
  private PluginLogger logger;
  private PromptEngine engine;

  @BeforeEach
  void setUpListener() {
    screenManager = mock(ScreenManager.class);
    plugin = mock(CommandPrompter.class);
    logger = mock(PluginLogger.class);
    engine = mock(PromptEngine.class);
    var loader = mock(PaperConfigLoader.class);
    when(plugin.getConfigLoader()).thenReturn(loader);
    when(plugin.getPluginLogger()).thenReturn(logger);
    when(plugin.getEngine()).thenReturn(engine);
    var config = mock(dev.cyr1en.promptpaper.config.CommandPrompterConfig.class);
    when(loader.getConfig()).thenReturn(config);
    when(config.ignoredCommands()).thenReturn(java.util.List.of());
    when(config.allowedWhileInPrompt()).thenReturn(java.util.List.of());
    when(config.enablePermission()).thenReturn(false);
    when(screenManager.hasActiveScreen(any())).thenReturn(true);
    // Default: command has no tag form.
    when(engine.commandHasTagForm(anyString())).thenReturn(false);
    when(engine.hasPresetReferences(anyString())).thenReturn(false);
    listener = new PlayerCommandListener(plugin, screenManager, engine);
  }

  @Test
  void commandInterceptionCancelsEventWhenScreenActive() {
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/some command");
    listener.onPlayerCommand(event);

    assertTrue(event.isCancelled());
    verify(screenManager).startSession(eq(player), eq("some command"));
  }

  @Test
  void refiredFinishedCommandIsNeverPromptedAgain() {
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    server.getPluginManager().registerEvents(listener, super.plugin);
    var player = createPlayer();

    var result =
        dev.cyr1en.promptpaper.execution.dispatch.CommandEventBridge.fire(
            player, "warn Steve reason <with brackets>");

    assertEquals("warn Steve reason <with brackets>", result);
    org.mockito.Mockito.verify(screenManager, org.mockito.Mockito.never())
        .startSession(any(), anyString());
  }

  @Test
  void commandPrompterCommandIsNotIntercepted() {
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/commandprompter reload");
    listener.onPlayerCommand(event);

    assertFalse(event.isCancelled());
  }

  @Test
  void cmdpAliasIsNotIntercepted() {
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/cmdp cancel");
    listener.onPlayerCommand(event);

    assertFalse(event.isCancelled());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/commandprompter:response nonce confirm",
        "/commandprompterpaper:commandprompter cancel",
        "/commandprompterpaper:cmdp cancel",
        "/commandprompterpaper:commandprompter:response nonce decline"
      })
  void internalResponsesAndNamespacedCommandsWorkDuringPrompts(String command) {
    var event = new PlayerCommandPreprocessEvent(createPlayer(), command);
    listener.onPlayerCommand(event);
    assertFalse(event.isCancelled());
    org.mockito.Mockito.verify(screenManager, org.mockito.Mockito.never())
        .startSession(any(), anyString());
  }

  @Test
  void configuredAllowedCommandRunsWhilePromptRemainsOpen() {
    when(plugin.getConfigLoader().getConfig().allowedWhileInPrompt())
        .thenReturn(java.util.List.of("msg"));
    var event = new PlayerCommandPreprocessEvent(createPlayer(), "/msg Notch hello");
    listener.onPlayerCommand(event);
    assertFalse(event.isCancelled());
    org.mockito.Mockito.verify(screenManager, org.mockito.Mockito.never())
        .startSession(any(), anyString());
  }

  @Test
  void pluginCommandPrefixesAreNotExcluded() {
    when(screenManager.hasActiveScreen(any())).thenReturn(false, true);
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/cmdpfoo <value>");

    listener.onPlayerCommand(event);

    assertTrue(event.isCancelled());
    verify(screenManager).startSession(eq(player), eq("cmdpfoo <value>"));
  }

  @Test
  void cancelledEventIsSkipped() {
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/some command");
    event.setCancelled(true);
    listener.onPlayerCommand(event);

    assertTrue(event.isCancelled());
  }

  @Test
  void normalCommandDoesNotInterceptWhenNoActiveScreen() {
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/some command");
    listener.onPlayerCommand(event);

    assertFalse(event.isCancelled());
  }

  // --- Scope 4: preset tag fail-fast ---

  @Test
  void presetPromptTagCancelsEventEvenWhenNoSessionStarts() {
    // The command has a preset prompt tag. The fail-fast path
    // (engine returns empty) means no screen is started, but the
    // event must STILL be cancelled so the literal <@id> markup is
    // never dispatched.
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    when(engine.hasPresetReferences(anyString())).thenReturn(true);
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/cmd <@missing>");
    listener.onPlayerCommand(event);

    assertTrue(event.isCancelled());
    verify(screenManager).startSession(eq(player), eq("cmd <@missing>"));
  }

  @Test
  void presetPostCommandTagCancelsEvent() {
    // A command with only a preset post-command (no prompt tags) has
    // no session, but the listener must still cancel so the literal
    // <!@id> markup is never dispatched.
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    when(engine.hasPresetReferences(anyString())).thenReturn(true);
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/cmd <!@missing_log>");
    listener.onPlayerCommand(event);

    assertTrue(event.isCancelled());
  }

  @Test
  void legacyInlineTagsDoNotCancelWhenNoScreen() {
    // Legacy inline tags (<a:why>, <!log>) without presets must pass
    // through unchanged — same as the pre-Scope-4 behavior. The
    // listener should NOT cancel when the command has tag form
    // but no preset references AND no session starts.
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    when(engine.hasPresetReferences(anyString())).thenReturn(false);
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/cmd <a:why>");
    listener.onPlayerCommand(event);

    assertFalse(event.isCancelled());
  }

  @Test
  void presetCommandNotCancelledWhenPermissionDenied() {
    // When the player lacks the use permission, the engine returns
    // empty (no fail-fast, no session). The listener must not
    // cancel — the command should dispatch normally so the
    // permission system can surface the right error.
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    when(engine.hasPresetReferences(anyString())).thenReturn(true);
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    var config = plugin.getConfigLoader().getConfig();
    when(config.enablePermission()).thenReturn(true);
    // Use a Mockito mock Player so we can stub hasPermission cleanly.
    var player = mock(org.bukkit.entity.Player.class);
    when(player.getServer()).thenReturn(server);
    when(player.hasPermission("promptpaper.use")).thenReturn(false);
    var event = new PlayerCommandPreprocessEvent(player, "/cmd <@my_prompt>");
    listener.onPlayerCommand(event);

    assertFalse(
        event.isCancelled(), "Permission-denied commands must not be cancelled by the listener");
  }

  @Test
  void taggedCommandIsCancelledWhileReloadBarrierIsActive() {
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    when(engine.isReloadInProgress()).thenReturn(true);
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/cmd <value>");

    listener.onPlayerCommand(event);

    assertTrue(event.isCancelled());
    verify(engine).rejectIfReloading(eq(player));
    verify(screenManager, org.mockito.Mockito.never()).startSession(any(), anyString());
  }

  @Test
  void customScreenKeyStartedCancelsEvent() {
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    var player = createPlayer();
    when(screenManager.startSession(eq(player), anyString()))
        .thenReturn(
            new dev.cyr1en.promptpaper.engine.InterceptResult.Started(
                new dev.cyr1en.promptcore.ParsedCommand(
                    "cmd",
                    java.util.List.of(),
                    java.util.List.of(),
                    dev.cyr1en.promptcore.ParserConfig.ANGLE_BRACKETS,
                    "cmd",
                    java.util.List.of())));

    var event = new PlayerCommandPreprocessEvent(player, "/cmd <custom_screen:value>");
    listener.onPlayerCommand(event);

    assertTrue(event.isCancelled());
    verify(screenManager).startSession(eq(player), eq("cmd <custom_screen:value>"));
  }

  @Test
  void unknownCustomScreenKeyRejectedFailClosedCancelsEvent() {
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    var player = createPlayer();
    when(screenManager.startSession(eq(player), anyString()))
        .thenReturn(
            new dev.cyr1en.promptpaper.engine.InterceptResult.RejectedFailClosed(
                "unknown screen key"));

    var event = new PlayerCommandPreprocessEvent(player, "/cmd <unknown_key:value>");
    listener.onPlayerCommand(event);

    assertTrue(event.isCancelled());
    verify(screenManager).startSession(eq(player), eq("cmd <unknown_key:value>"));
  }

  @Test
  void commandWithApprovalGateAndZeroPromptsCancelsEvent() {
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    when(engine.hasPresetReferences(anyString())).thenReturn(true);
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    var player = createPlayer();
    when(screenManager.startSession(eq(player), anyString()))
        .thenReturn(
            new dev.cyr1en.promptpaper.engine.InterceptResult.RejectedFailClosed(
                "Commands with approval gates but zero prompts are rejected fail-closed"));

    var event = new PlayerCommandPreprocessEvent(player, "/pay Bob 100 <!gate:@admin_gate>");
    listener.onPlayerCommand(event);

    assertTrue(
        event.isCancelled(),
        "Gate command with 0 prompts must cancel PlayerCommandPreprocessEvent to prevent pass-through");
    verify(screenManager).startSession(eq(player), eq("pay Bob 100 <!gate:@admin_gate>"));
  }

  @Test
  void playerWithActiveApprovalLeaseRejectedActiveSessionCancelsEvent() {
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    var player = createPlayer();
    when(screenManager.startSession(eq(player), anyString()))
        .thenReturn(dev.cyr1en.promptpaper.engine.InterceptResult.RejectedActiveSession.INSTANCE);

    var event = new PlayerCommandPreprocessEvent(player, "/cmd <a:prompt>");
    listener.onPlayerCommand(event);

    assertTrue(
        event.isCancelled(),
        "Leased player running tagged command must cancel event to prevent raw tag leakage");
    verify(screenManager).startSession(eq(player), eq("cmd <a:prompt>"));
  }

  @Test
  void malformedTagThatMakesTheScanThrowFailsClosed() {
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    when(engine.commandHasTagForm(anyString()))
        .thenThrow(new IllegalArgumentException("Unclosed tag or unbalanced quotes"));
    when(engine.hasPresetReferences(anyString()))
        .thenThrow(new IllegalArgumentException("Unclosed tag or unbalanced quotes"));
    when(engine.hasStructuralParseError(anyString()))
        .thenThrow(new IllegalArgumentException("Unclosed tag or unbalanced quotes"));
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/say <c:\"Confirm? | Yes | No>");

    assertDoesNotThrow(() -> listener.onPlayerCommand(event));

    assertTrue(event.isCancelled(), "A malformed tag must not reach the command dispatcher");
    verify(screenManager).startSession(eq(player), eq("say <c:\"Confirm? | Yes | No>"));
  }

  @Test
  void malformedTagDuringReloadIsCancelled() {
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    when(engine.isReloadInProgress()).thenReturn(true);
    when(engine.commandHasTagForm(anyString()))
        .thenThrow(new IllegalArgumentException("Unclosed tag or unbalanced quotes"));
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/say <i:unclosed");

    assertDoesNotThrow(() -> listener.onPlayerCommand(event));

    assertTrue(event.isCancelled());
    verify(engine).rejectIfReloading(eq(player));
  }

  @Test
  void ignoredCommandIsNotCancelledByTheReloadBarrier() {
    when(plugin.getConfigLoader().getConfig().ignoredCommands())
        .thenReturn(java.util.List.of("say"));
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    when(engine.isReloadInProgress()).thenReturn(true);
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    var player = createPlayer();
    var event = new PlayerCommandPreprocessEvent(player, "/say <hello>");

    listener.onPlayerCommand(event);

    assertFalse(event.isCancelled());
    verify(engine, org.mockito.Mockito.never()).rejectIfReloading(any());
    verify(screenManager, org.mockito.Mockito.never()).startSession(any(), anyString());
  }

  @Test
  void ignoredCommandIsStillBlockedWhileInPrompt() {
    when(plugin.getConfigLoader().getConfig().ignoredCommands())
        .thenReturn(java.util.List.of("spawn"));
    when(plugin.getConfigLoader().getConfig().allowedWhileInPrompt())
        .thenReturn(java.util.List.of("msg"));
    var event = new PlayerCommandPreprocessEvent(createPlayer(), "/spawn");

    listener.onPlayerCommand(event);

    assertTrue(event.isCancelled());
    verify(screenManager, org.mockito.Mockito.never()).startSession(any(), anyString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"/essentials:msg Bob <3>", "/MSG Bob <3>", "/msg Bob <3>"})
  void ignoredCommandMatchesNamespacedLabel(String command) {
    when(plugin.getConfigLoader().getConfig().ignoredCommands())
        .thenReturn(java.util.List.of("msg"));
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    var event = new PlayerCommandPreprocessEvent(createPlayer(), command);

    listener.onPlayerCommand(event);

    assertFalse(event.isCancelled());
    verify(screenManager, org.mockito.Mockito.never()).startSession(any(), anyString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"msg", "tell"})
  void ignoredCommandCoversEveryAliasOfTheSameCommand(String listed) {
    registerMsgCommand();
    when(plugin.getConfigLoader().getConfig().ignoredCommands())
        .thenReturn(java.util.List.of(listed));
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    when(engine.commandHasTagForm(anyString())).thenReturn(true);

    for (var typed : java.util.List.of("/msg Bob <3>", "/tell Bob <3>", "/testplugin:w Bob <3>")) {
      var event = new PlayerCommandPreprocessEvent(createPlayer(), typed);
      listener.onPlayerCommand(event);
      assertFalse(event.isCancelled(), typed);
    }
    verify(screenManager, org.mockito.Mockito.never()).startSession(any(), anyString());
  }

  @Test
  void ignoredAliasDoesNotCoverADifferentCommand() {
    registerMsgCommand();
    when(plugin.getConfigLoader().getConfig().ignoredCommands())
        .thenReturn(java.util.List.of("tell"));
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    var player = createPlayer();

    listener.onPlayerCommand(new PlayerCommandPreprocessEvent(player, "/spawn <where>"));

    verify(screenManager).startSession(eq(player), eq("spawn <where>"));
  }

  @Test
  void unregisteredLabelIsMatchedLiterally() {
    registerMsgCommand();
    when(plugin.getConfigLoader().getConfig().ignoredCommands())
        .thenReturn(java.util.List.of("nosuchcmd"));
    when(screenManager.hasActiveScreen(any())).thenReturn(false);
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    var player = createPlayer();

    var listed = new PlayerCommandPreprocessEvent(player, "/nosuchcmd <x>");
    listener.onPlayerCommand(listed);
    listener.onPlayerCommand(new PlayerCommandPreprocessEvent(player, "/othercmd <x>"));

    assertFalse(listed.isCancelled());
    verify(screenManager, org.mockito.Mockito.never())
        .startSession(eq(player), eq("nosuchcmd <x>"));
    verify(screenManager).startSession(eq(player), eq("othercmd <x>"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"msg", "tell"})
  void allowedInPromptCoversEveryAliasOfTheSameCommand(String listed) {
    registerMsgCommand();
    when(plugin.getConfigLoader().getConfig().allowedWhileInPrompt())
        .thenReturn(java.util.List.of(listed));
    when(screenManager.startSession(any(), anyString()))
        .thenReturn(dev.cyr1en.promptpaper.engine.InterceptResult.NoPrompts.INSTANCE);

    for (var typed : java.util.List.of("/msg Bob hi", "/tell Bob hi", "/testplugin:w Bob hi")) {
      var event = new PlayerCommandPreprocessEvent(createPlayer(), typed);
      listener.onPlayerCommand(event);
      assertFalse(event.isCancelled(), typed);
    }
    var other = new PlayerCommandPreprocessEvent(createPlayer(), "/spawn");
    listener.onPlayerCommand(other);
    assertTrue(other.isCancelled());
  }

  /** Registers {@code msg} with aliases {@code tell} and {@code w} in the server's command map. */
  private void registerMsgCommand() {
    when(plugin.getServer()).thenReturn(server);
    server
        .getCommandMap()
        .register(
            "testplugin",
            new org.bukkit.command.Command("msg", "", "/msg", java.util.List.of("tell", "w")) {
              @Override
              public boolean execute(
                  org.bukkit.command.CommandSender sender, String label, String[] args) {
                return true;
              }
            });
  }

  @Test
  void earlierScreenDoesNotCancelAnAllowedCommandTheEngineLeavesAlone() {
    when(plugin.getConfigLoader().getConfig().allowedWhileInPrompt())
        .thenReturn(java.util.List.of("msg"));
    when(engine.commandHasTagForm(anyString())).thenReturn(true);
    var player = createPlayer();
    when(screenManager.startSession(eq(player), anyString()))
        .thenReturn(dev.cyr1en.promptpaper.engine.InterceptResult.NoPrompts.INSTANCE);
    var event = new PlayerCommandPreprocessEvent(player, "/msg Bob <!hello>");

    listener.onPlayerCommand(event);

    assertFalse(event.isCancelled());
    verify(screenManager).startSession(eq(player), eq("msg Bob <!hello>"));
  }
}

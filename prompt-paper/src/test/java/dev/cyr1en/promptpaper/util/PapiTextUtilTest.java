package dev.cyr1en.promptpaper.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.hook.HookManager;
import dev.cyr1en.promptpaper.hook.capability.PlaceholderProvider;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class PapiTextUtilTest {

  @Test
  void returnsInputUnchangedOnNullEmptyOrMissingHook() {
    var plugin = mock(CommandPrompter.class);
    var player = mock(Player.class);

    assertEquals(null, PapiTextUtil.expandForPlayer(plugin, player, null));
    assertEquals("", PapiTextUtil.expandForPlayer(plugin, player, ""));
    assertEquals("%x%", PapiTextUtil.expandForPlayer(null, player, "%x%"));
    assertEquals("%x%", PapiTextUtil.expandForPlayer(plugin, null, "%x%"));
    assertEquals("%x%", PapiTextUtil.expandForPlayer(plugin, player, "%x%"));

    when(plugin.hooks()).thenReturn(HookManager.forTesting(plugin));
    assertEquals("%x%", PapiTextUtil.expandForPlayer(plugin, player, "%x%"));
  }

  @Test
  void expandsAndTruncatesOverMaxDisplayLengthWithWarning() {
    var plugin = mock(CommandPrompter.class);
    var logger = mock(PluginLogger.class);
    var player = mock(Player.class);
    when(player.getName()).thenReturn("Alex");
    when(plugin.getPluginLogger()).thenReturn(logger);

    var huge = "A".repeat(PapiTextUtil.MAX_DISPLAY_LENGTH + 50);
    var hooks =
        HookManager.forTesting(plugin)
            .with(
                PlaceholderProvider.class,
                (p, text) ->
                    switch (text) {
                      case "Hello %name%" -> "Hello Alex";
                      case "%huge%" -> huge;
                      default -> text;
                    });
    when(plugin.hooks()).thenReturn(hooks);

    assertEquals("Hello Alex", PapiTextUtil.expandForPlayer(plugin, player, "Hello %name%"));
    verifyNoInteractions(logger);

    var truncated = PapiTextUtil.expandForPlayer(plugin, player, "%huge%");
    assertEquals(PapiTextUtil.MAX_DISPLAY_LENGTH, truncated.length());
    verify(logger)
        .warn(
            contains("truncated"),
            eq("Alex"),
            eq(huge.length()),
            eq(PapiTextUtil.MAX_DISPLAY_LENGTH));
  }

  @Test
  void fallsBackToOriginalTextOnNullResultRuntimeExceptionOrLinkageError() {
    var plugin = mock(CommandPrompter.class);
    var logger = mock(PluginLogger.class);
    var player = mock(Player.class);
    when(player.getName()).thenReturn("Alex");
    when(plugin.getPluginLogger()).thenReturn(logger);

    var hooks =
        HookManager.forTesting(plugin)
            .with(
                PlaceholderProvider.class,
                (p, text) ->
                    switch (text) {
                      case "%null%" -> null;
                      case "%boom%" -> throw new IllegalStateException("fail");
                      case "%link%" -> throw new NoClassDefFoundError("missing");
                      default -> text;
                    });
    when(plugin.hooks()).thenReturn(hooks);

    assertEquals("%null%", PapiTextUtil.expandForPlayer(plugin, player, "%null%"));
    assertEquals("%boom%", PapiTextUtil.expandForPlayer(plugin, player, "%boom%"));
    assertEquals("%link%", PapiTextUtil.expandForPlayer(plugin, player, "%link%"));

    verify(logger, times(2)).warn(contains("failed"), eq("Alex"), anyString());
  }
}

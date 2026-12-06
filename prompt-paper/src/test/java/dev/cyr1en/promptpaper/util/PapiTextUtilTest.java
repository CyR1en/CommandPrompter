package dev.cyr1en.promptpaper.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.hook.HookContainer;
import dev.cyr1en.promptpaper.hook.hooks.PapiHook;
import java.util.Optional;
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

    var hooks = mock(HookContainer.class);
    when(hooks.getHook(PapiHook.class)).thenReturn(Optional.empty());
    when(plugin.getHookContainer()).thenReturn(hooks);
    assertEquals("%x%", PapiTextUtil.expandForPlayer(plugin, player, "%x%"));
  }

  @Test
  void expandsAndTruncatesOverMaxDisplayLengthWithWarning() {
    var plugin = mock(CommandPrompter.class);
    var logger = mock(PluginLogger.class);
    var hooks = mock(HookContainer.class);
    var papi = mock(PapiHook.class);
    var player = mock(Player.class);
    when(player.getName()).thenReturn("Alex");
    when(plugin.getPluginLogger()).thenReturn(logger);
    when(plugin.getHookContainer()).thenReturn(hooks);
    when(hooks.getHook(PapiHook.class)).thenReturn(Optional.of(papi));

    when(papi.setPlaceholder(player, "Hello %name%")).thenReturn("Hello Alex");
    assertEquals("Hello Alex", PapiTextUtil.expandForPlayer(plugin, player, "Hello %name%"));
    verify(logger, never()).warn(anyString(), any());

    var huge = "A".repeat(PapiTextUtil.MAX_DISPLAY_LENGTH + 50);
    when(papi.setPlaceholder(player, "%huge%")).thenReturn(huge);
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
    var hooks = mock(HookContainer.class);
    var papi = mock(PapiHook.class);
    var player = mock(Player.class);
    when(player.getName()).thenReturn("Alex");
    when(plugin.getPluginLogger()).thenReturn(logger);
    when(plugin.getHookContainer()).thenReturn(hooks);
    when(hooks.getHook(PapiHook.class)).thenReturn(Optional.of(papi));

    when(papi.setPlaceholder(player, "%null%")).thenReturn(null);
    assertEquals("%null%", PapiTextUtil.expandForPlayer(plugin, player, "%null%"));

    when(papi.setPlaceholder(player, "%boom%")).thenThrow(new IllegalStateException("fail"));
    assertEquals("%boom%", PapiTextUtil.expandForPlayer(plugin, player, "%boom%"));

    when(papi.setPlaceholder(player, "%link%")).thenThrow(new NoClassDefFoundError("missing"));
    assertEquals("%link%", PapiTextUtil.expandForPlayer(plugin, player, "%link%"));

    verify(logger, times(2)).warn(contains("failed"), eq("Alex"), anyString());
  }
}

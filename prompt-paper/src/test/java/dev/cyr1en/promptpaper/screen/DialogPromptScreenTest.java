package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import dev.cyr1en.promptpaper.preset.ActionButtonConfig;
import org.junit.jupiter.api.Test;

class DialogPromptScreenTest extends MockBukkitTest {

  @Test
  void configFallbacksExpandWithoutReexpandingPresetPresentation() {
    var player = createPlayer();
    var papi = mockPapi();
    when(papi.setPlaceholder(any(), anyString()))
        .thenAnswer(call -> "expanded " + call.getArgument(1));
    var config =
        DialogConfig.legacy(
            "%cfg_title%", "%cfg_ok%", "%cfg_ok_tip%", "%cfg_cancel%", "%cfg_cancel_tip%");
    // MockBukkit's Paper API lacks native dialog builders. Exercise the text the screen gives them.
    var presentation = new DialogPromptScreen.Presentation(plugin, player, config);

    assertEquals("expanded %cfg_title%", presentation.title(null));
    assertEquals("%preset_title%", presentation.title("%preset_title%"));
    assertEquals(
        new DialogPromptScreen.ButtonText("expanded %cfg_ok%", "expanded %cfg_ok_tip%"),
        presentation.confirm(null));
    assertEquals(
        new DialogPromptScreen.ButtonText("expanded %cfg_ok%", "expanded %cfg_ok_tip%"),
        presentation.confirm(mock(ActionButtonConfig.class)));
    assertEquals(
        new DialogPromptScreen.ButtonText("expanded %cfg_cancel%", "expanded %cfg_cancel_tip%"),
        presentation.cancel(null));
    assertEquals(
        new DialogPromptScreen.ButtonText("%preset_ok%", "expanded %cfg_ok_tip%"),
        presentation.confirm(new ActionButtonConfig("%preset_ok%", "", "%raw_return%")));
    assertEquals(
        new DialogPromptScreen.ButtonText("%preset_cancel%", "%preset_cancel_tip%"),
        presentation.cancel(
            new ActionButtonConfig("%preset_cancel%", "%preset_cancel_tip%", null)));
    assertEquals(
        new DialogPromptScreen.ButtonText("expanded %cfg_cancel%", "expanded %cfg_cancel_tip%"),
        presentation.exit(null));
    assertEquals(
        new DialogPromptScreen.ButtonText("%preset_exit%", null),
        presentation.exit(new ActionButtonConfig("%preset_exit%", null, null)));
    verify(papi, never()).setPlaceholder(player, "%preset_title%");
    verify(papi, never()).setPlaceholder(player, "%preset_ok%");
    verify(papi, never()).setPlaceholder(player, "%preset_cancel%");
    verify(papi, never()).setPlaceholder(player, "%preset_cancel_tip%");
    verify(papi, never()).setPlaceholder(player, "%preset_exit%");
    verify(papi, never()).setPlaceholder(player, "%raw_return%");
  }
}

package dev.cyr1en.promptpaper.validation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.hook.HookContainer;
import dev.cyr1en.promptpaper.hook.hooks.VanishHook;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OnlinePlayerValidatorTest extends MockBukkitTest {

  private VanishHook vanishHook;

  @BeforeEach
  void setUpVanishHook() {
    vanishHook = mock(VanishHook.class);
    var hookContainer = mock(HookContainer.class);
    when(hookContainer.getFirstHooked(VanishHook.class)).thenReturn(Optional.of(vanishHook));
    when(plugin.getHookContainer()).thenReturn(hookContainer);
    var headCache = new HeadCache(plugin, scheduler);
    when(plugin.getHeadCache()).thenReturn(headCache);
  }

  /** The player picker hides vanished players, so a typed name must not reach them either. */
  @Test
  void vanishedPlayerFailsLikeAnOfflinePlayer() {
    var hidden = createPlayer("HiddenMod");
    when(vanishHook.isInvisible(hidden)).thenReturn(true);
    var v = new OnlinePlayerValidator("op", "Player not online", createPlayer("Asker"), plugin);

    assertFalse(v.validate("HiddenMod"));
    assertFalse(v.validate("hiddenmod"));

    when(vanishHook.isInvisible(hidden)).thenReturn(false);
    assertTrue(v.validate("HiddenMod"), "an unvanished player is online again");
  }

  @Test
  void onlinePlayerPasses() {
    createPlayer("Notch");
    var v = new OnlinePlayerValidator("op", "Player not online", null, plugin);
    assertTrue(v.validate("Notch"));
  }

  @Test
  void offlinePlayerFails() {
    var v = new OnlinePlayerValidator("op", "Player not online", null, plugin);
    assertFalse(v.validate("NobodyIsOnlineWithThisNameXYZ"));
  }

  @Test
  void playerNameMustBeCompleteButMayIgnoreCase() {
    createPlayer("Notch");
    var v = new OnlinePlayerValidator("op", "Player not online", null, plugin);
    assertFalse(v.validate("Not"));
    assertTrue(v.validate("notch"));
  }

  @Test
  void nullInputReturnsFalse() {
    var v = new OnlinePlayerValidator("op", "msg", null, plugin);
    assertFalse(v.validate(null));
  }

  @Test
  void blankInputReturnsFalse() {
    var v = new OnlinePlayerValidator("op", "msg", null, plugin);
    assertFalse(v.validate(""));
    assertFalse(v.validate("   "));
  }

  @Test
  void aliasReturnsConfiguredValue() {
    var v = new OnlinePlayerValidator("myAlias", "msg", null, plugin);
    assertEquals("myAlias", v.alias());
  }

  @Test
  void inputPlayerReturnsConfiguredValue() {
    var player = createPlayer("Viewer");
    var v = new OnlinePlayerValidator("op", "msg", player, plugin);
    assertEquals(player, v.inputPlayer());
  }
}

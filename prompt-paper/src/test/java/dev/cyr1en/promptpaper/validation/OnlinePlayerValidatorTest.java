package dev.cyr1en.promptpaper.validation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import java.util.HashSet;
import java.util.Set;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OnlinePlayerValidatorTest extends MockBukkitTest {

  private Set<Player> vanishedPlayers;

  @BeforeEach
  void setUpVanishHook() {
    vanishedPlayers = new HashSet<>();
    hooks.replace(VanishProvider.class, vanishedPlayers::contains);
    var headCache = new HeadCache(plugin, scheduler);
    when(plugin.getHeadCache()).thenReturn(headCache);
  }

  /** The player picker hides vanished players, so a typed name must not reach them either. */
  @Test
  void vanishedPlayerFailsLikeAnOfflinePlayer() {
    var hidden = createPlayer("HiddenMod");
    vanishedPlayers.add(hidden);
    var v = new OnlinePlayerValidator("op", "Player not online", createPlayer("Asker"), plugin);

    assertFalse(v.validate("HiddenMod"));
    assertFalse(v.validate("hiddenmod"));

    vanishedPlayers.remove(hidden);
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

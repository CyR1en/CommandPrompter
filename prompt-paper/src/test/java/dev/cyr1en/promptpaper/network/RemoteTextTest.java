package dev.cyr1en.promptpaper.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.cyr1en.promptui.ComponentUtil;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RemoteTextTest {
  @Test
  void colorsAndLegacyCodesAreRead() {
    assertEquals(ComponentUtil.mini("&a<bold>Lobby"), RemoteText.format("&a<bold>Lobby"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<click:run_command:'/op me'>Lobby",
        "<hover:show_text:'<red>free items'>Lobby",
        "<insert:'/op me'>Lobby",
        "<click:open_url:'https://example.com'><hover:show_text:x>Lobby"
      })
  void nothingHappensOnAClickOrOnPointing(String text) {
    assertEquals(Component.text("Lobby"), RemoteText.format(text).compact());
  }

  @Test
  void anActionDeepInsideIsRemovedAndTheRestStays() {
    assertEquals(
        ComponentUtil.mini("<green>The <red>big <blue>Lobby").compact(),
        RemoteText.format("<green>The <red>big <click:run_command:/op><blue>Lobby").compact());
  }

  @Test
  void anActionInAnArgumentOfATranslationIsRemoved() {
    assertEquals(
        ComponentUtil.mini("<lang:chat.type.text:'<red>Ann':'hi'>"),
        RemoteText.format("<lang:chat.type.text:'<click:run_command:/op><red>Ann</click>':'hi'>"));
  }
}

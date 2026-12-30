package dev.cyr1en.promptpaper.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.cyr1en.promptui.ComponentUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentIteratorType;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RemoteTextTest {
  @Test
  void colorsAndLegacyCodesAreRead() {
    assertEquals(ComponentUtil.mini("&a<bold>Lobby"), RemoteText.format("&a<bold>Lobby", "lobby"));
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
    assertEquals(Component.text("Lobby"), RemoteText.format(text, "lobby").compact());
  }

  @Test
  void anActionDeepInsideIsRemovedAndTheRestStays() {
    assertEquals(
        ComponentUtil.mini("<green>The <red>big <blue>Lobby").compact(),
        RemoteText.format("<green>The <red>big <click:run_command:/op><blue>Lobby", "lobby")
            .compact());
  }

  /** Text is the only kind of component that has no other place for a component with an action. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "<sel:@a:'<click:run_command:/op>x'>",
        "<nbt:entity:'@s':Name:'<click:run_command:/op>x'>",
        "<lang:chat.type.text:'<click:run_command:/op>Ann':'hi'>",
        "<lang_or:a.b:Lobby:'<hover:show_text:x>y'>",
        "<score:Ann:kills>",
        "<key:key.jump>",
        "<head:Ann>",
        "§a<click:run_command:/op>Lobby",
        "<gradient:red:blue><click:run_command:/op>Lobby</click></gradient>"
      })
  void onlyTextWithoutActionsIsLeft(String text) {
    for (var part : RemoteText.format(text, "lobby").iterable(ComponentIteratorType.DEPTH_FIRST)) {
      assertInstanceOf(TextComponent.class, part);
      assertNull(part.clickEvent());
      assertNull(part.hoverEvent());
      assertNull(part.insertion());
    }
  }

  @Test
  void aBlankOrTooLongTextIsReplacedByThePlainOneAsItIs() {
    var plain = Component.text("<red>a&b");
    assertEquals(plain, RemoteText.format(" ", "<red>a&b"));
    assertEquals(plain, RemoteText.format("x".repeat(151), "<red>a&b"));
    assertEquals(plain, RemoteText.format("<b>".repeat(10_000), "<red>a&b"));
    assertEquals(Component.text("x".repeat(150)), RemoteText.format("x".repeat(150), "<red>a&b"));
  }
}

package dev.cyr1en.promptnetwork;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.cyr1en.promptnetwork.Holes.Part;
import java.util.List;
import org.junit.jupiter.api.Test;

class HolesTest {
  private static List<String> holes(String text) {
    return Holes.split(text).stream().filter(Part::hole).map(Part::text).toList();
  }

  private static String filled(String text, String... values) {
    return Holes.fill(Holes.split(text), List.of(values));
  }

  @Test
  void findsAnswersNamesAndPlaceholders() {
    assertEquals(
        List.of("{0}", "{1:upper}", "{player}", "%player_name%", "{0.server}"),
        holes("lp user {0} add {1:upper} {player}%player_name% {0.server}"));
    assertEquals(List.of(), holes("say hi"));
    assertEquals(List.of(), Holes.split(""));
  }

  @Test
  void fillsTheGapsInOrderAndLeavesTheRest() {
    assertEquals("send Bob to pvp!", filled("send {0} to {1}!", "Bob", "pvp"));
    assertEquals("ab", filled("{0}{0}", "a", "b"));
  }

  @Test
  void aValueIsNeverReadAsATemplate() {
    assertEquals("say {1} %x% \\{", filled("say {0}", "{1} %x% \\{"));
  }

  @Test
  void bracesQuotesAndPercentSignsCanBeEscaped() {
    assertEquals("a { } \\ % \" b", filled("a \\{ \\} \\\\ \\% \\\" b"));
    assertEquals(List.of(), holes("100\\%x%"), "an escaped percent sign does not open a name");
    assertEquals(List.of("%c%"), holes("%a\\%b%c%b%"));
  }

  @Test
  void aQuotedArgumentMayContainBraces() {
    assertEquals(List.of("{0:default=\"a } \\\" {b\"}"), holes("x {0:default=\"a } \\\" {b\"} y"));
  }

  @Test
  void aPercentSignAloneIsText() {
    for (var text :
        List.of("50%", "50% of 100%", "%%", "%a b%", "%-a%", "%" + "a".repeat(65) + "%")) {
      assertEquals(List.of(), holes(text), text);
      assertEquals(text, filled(text));
    }
    assertEquals(List.of("%b%"), holes("50% %b%"));
    assertEquals(List.of("%" + "a".repeat(64) + "%"), holes("%" + "a".repeat(64) + "%"));
  }

  @Test
  void refusesWhatAServerWouldRefuse() {
    for (var text :
        List.of(
            "a }",
            "a {0",
            "a {0 {1}}",
            "a {0\\}}",
            "a {0:default=\"x}",
            "a {0:default=\"x\\",
            "a {0:default=\"\\n\"}",
            "a {0:default=\"\\\t\"}",
            "a \\",
            "a \\n",
            "a\nb",
            "a {0\n}",
            "a\u007f")) {
      assertThrows(IllegalArgumentException.class, () -> Holes.split(text), text);
    }
  }
}

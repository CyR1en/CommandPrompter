package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class TypedTest {
  private static Typed typed(String line) {
    return Typed.read(line, "<", ">");
  }

  @Test
  void onlyWhatIsBetweenTheFirstAndTheLastTagMayChange() {
    var typed = typed("send <Who?> to <Where?> now please");
    assertTrue(typed.fits("send Bob to pvp now please"));
    assertTrue(typed.fits("send Bob  over there now  please"), "answers may have several words");
    assertTrue(typed.fits("send now please"), "or none");
    for (var other :
        List.of(
            "lp Bob to pvp now please",
            "send Bob to pvp",
            "send Bob to pvp now",
            "send Bob to pvp now please stop",
            "Send Bob to pvp now please",
            "send please",
            "")) {
      assertFalse(typed.fits(other), other);
    }
  }

  @Test
  void theSameWordDoesNotCountTwice() {
    assertFalse(typed("say hi <x> hi").fits("say hi"));
    assertTrue(typed("say hi <x> hi").fits("say hi hi"));
  }

  @Test
  void aWordThatTouchesATagIsPartOfTheAnswer() {
    assertTrue(typed("give minecraft:<What?>! 1").fits("give stone 1"));
    assertFalse(typed("give minecraft:<What?>! 1").fits("take stone 1"));
    assertNull(typed("<Which?> now"), "the label itself has to be typed");
    assertNull(typed("lp:<Which?> now"));
  }

  @Test
  void anEscapedTagIsNotATag() {
    assertEquals(new Typed(List.of("msg", "<a>"), List.of()), typed("msg \\<a\\> <Who?>"));
    assertTrue(typed("msg \\<a\\> <Who?>").fits("msg <a> Bob"), "the server removes the escapes");
    assertFalse(typed("msg \\<a\\> <Who?>").fits("msg Bob"));
    assertNull(typed("alert \\<red>hi"));
    assertEquals(new Typed(List.of("say"), List.of()), typed("say \\\\<Who?>"));
  }

  @Test
  void aLineWithoutAWholeTagIsNoPrompt() {
    for (var line : List.of("server", "server a > b < c", "server <a", "server a>", "")) {
      assertNull(typed(line), line);
    }
    assertNull(Typed.read("a # b", "#", "#"), "one character cannot open and close a tag");
  }

  @Test
  void longTagCharactersWork() {
    assertTrue(Typed.read("warp [[Where?]] now", "[[", "]]").fits("warp spawn now"));
  }

  @Test
  void aLineThatMovesToANewConversationCountsOnlyThere() {
    var earlier = new TypedLines();
    earlier.remember(typed("send <Who?>"));
    var now = new TypedLines();
    now.takeFrom(earlier);
    assertFalse(earlier.finish("send Bob"));
    assertTrue(now.finish("send Bob"));
    assertFalse(now.finish("send Bob"));
  }

  @Test
  void theLabelIsTheFirstWordInLowerCase() {
    assertEquals("server", Typed.label("Server Lobby"));
    assertEquals("server", Typed.label("server"));
    assertEquals("", Typed.label(" server"), "a proxy does not look past the space either");
  }

  @Test
  void tagsNeedACharacterThatCommandsWithoutThemDoNotContain() {
    for (var pair :
        List.of("< >", "[ ]", "( )", "{ }", "<< >>", "$( )", "p< >", "| <", "\u00ab \u00bb")) {
      var tags = pair.split(" ");
      assertTrue(Typed.tags(tags[0], tags[1]), pair);
    }
    for (int c = ' '; c < 0x7F; c++) {
      if ("<>[](){}|$%`\\".indexOf(c) >= 0) continue;
      var tag = Character.toString(c);
      assertFalse(Typed.tags(tag, ">"), tag);
      assertFalse(Typed.tags("<", tag.repeat(3)), tag);
    }
    var never =
        List.of("", "\u00a7", "\u6f22", "< ", "<\"", "<'", "<\t", "<\u00a0", "<".repeat(17));
    for (var tag : never) {
      assertFalse(Typed.tags(tag, "]"), tag);
      assertFalse(Typed.tags("[", tag), tag);
    }
    assertFalse(Typed.tags("<", "<"));
    assertFalse(Typed.tags("<", "<<"), "one starts with the other, which Paper refuses too");
    assertFalse(Typed.tags("<<", "<"));
  }
}

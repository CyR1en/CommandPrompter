package dev.cyr1en.promptpaper.util;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.ParserConfig;
import dev.cyr1en.promptcore.parser.CommandLineParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MiniMessageTagFilterTest {

  private final MiniMessageTagFilter filter = new MiniMessageTagFilter();

  @ParameterizedTest
  @ValueSource(
      strings = {
        "i",
        "/i",
        "b",
        "/b",
        "red",
        "/red",
        "italic",
        "i:false",
        "b:true",
        "!i",
        "gradient:gold:yellow",
        "color:red",
        "newline",
        "br",
        "#ff0000"
      })
  void realMiniMessageIsSkipped(String content) {
    assertTrue(filter.test(content), content);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "i:hand",
        "i:inventory",
        "i:Pick an item -out:slot",
        "I:Which item?",
        "i:Pick item -source:inv -out:key",
        "b:Your bet?",
        "u:Name",
        "newline:Message?",
        "a:Why?",
        "item:Pick an item",
        "p:Who?"
      })
  void promptKeyFollowedByPromptTextIsNotSkipped(String content) {
    assertFalse(filter.test(content), content);
  }

  @Test
  void itemPromptWithShortKeyIsParsedWithTheFilterAttached() {
    var parser = new CommandLineParser(ParserConfig.ANGLE_BRACKETS, filter);

    assertTrue(parser.hasTagForm("sell <i:hand>"));
    assertEquals(2, parser.parse("give <p:Who?> <i:Which item?>").promptTags().size());
    assertEquals(1, parser.parse("say <red>hi</red> <i:Pick an item>").promptTags().size());
    assertFalse(parser.hasTagForm("say <i>hi</i> <b>bold</b>"));
  }
}

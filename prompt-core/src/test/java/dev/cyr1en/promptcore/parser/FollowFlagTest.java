package dev.cyr1en.promptcore.parser;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.BuiltInPromptType;
import dev.cyr1en.promptcore.ParserConfig;
import dev.cyr1en.promptcore.PromptTag;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FollowFlagTest {
  private final CommandLineParser parser =
      new CommandLineParser(
          ParserConfig.ANGLE_BRACKETS,
          null,
          key ->
              switch (key) {
                case "who" -> Optional.of(BuiltInPromptType.PLAYER);
                case "why" -> Optional.of(BuiltInPromptType.CHAT);
                default -> Optional.empty();
              });

  private PromptTag tag(String source) {
    return parser.parse("tpa " + source).promptTags().getFirst();
  }

  @ParameterizedTest
  @ValueSource(strings = {"<p:Who? -follow>", "<player:Who? -follow>", "<who:Who? -follow>"})
  void aPlayerPromptTakesTheFlagOutOfItsTitle(String source) {
    var tag = tag(source);
    assertTrue(tag.follows());
    assertEquals("Who?", tag.displayText());
    assertFalse(tag(source.replace(" -follow", "")).follows());
  }

  @Test
  void otherFlagsStayWhatTheyWere() {
    var tag = tag("<p:Who? -allowargs -follow -sensitive -timeout:10>");
    assertTrue(tag.follows());
    assertTrue(tag.allowsArgs());
    assertTrue(tag.sensitive());
    assertEquals(10, tag.timeout());
    assertEquals("Who?", tag.displayText());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<Who? -follow>",
        "<why:Who? -follow>",
        "<a:Who? -follow>",
        "<s:Who? -follow>",
        "<d:text:Who? -follow>",
        "<d:text:Who? && d:text:Why? -follow>",
        "<c:Sure? -follow>",
        "<i:Which? -follow>",
        "<srv:Where? -follow>"
      })
  void everyOtherPromptRefusesIt(String source) {
    var error = assertThrows(IllegalArgumentException.class, () -> tag(source));
    assertTrue(error.getMessage().contains("-follow only works in a player prompt"));
  }

  @Test
  void quotedTextAndSimilarWordsRemainLiteral() {
    for (var key : new String[] {"p", "a"}) {
      var tag = tag("<" + key + ":Type \"-follow\" or -follow_me>");
      assertFalse(tag.follows());
      assertEquals("Type \"-follow\" or -follow_me", tag.displayText());
    }
  }

  @Test
  void aCustomScreenKeepsItsOwnFlagOfThisName() {
    assertEquals("far", tag("<map:Where? -follow:far>").flags().get("follow"));
  }
}

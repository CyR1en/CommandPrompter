package dev.cyr1en.promptcore.parser;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.PromptTag;
import java.util.List;
import org.junit.jupiter.api.Test;

class DialogFieldValidatorTest {
  private final CommandLineParser parser = new CommandLineParser();

  @Test
  void fieldFlagsAreLocalAndDoNotReplaceTheExistingBlockValidator() {
    var tag =
        parser
            .parse(
                "ticket <d:text:Name -field-iv:name && d:num[1,3]:Count -field-iv:amount && d:text:Other -iv:common -str>")
            .promptTags()
            .getFirst();
    assertEquals("common", tag.validatorAlias());
    assertEquals(PromptTag.AnswerType.STRING, tag.type());
    assertEquals(
        List.of("name", "amount", "common"),
        tag.subTags().stream().map(PromptTag::validatorAlias).toList());
    assertEquals(
        List.of("Name", "Count", "Other"),
        tag.subTags().stream().map(PromptTag::displayText).toList());
  }

  @Test
  void quotedFieldFlagsStayLiteral() {
    var tag =
        parser
            .parse("ticket <d:text:\"Keep -field-iv:example here\" && d:text:Other>")
            .promptTags()
            .getFirst();
    assertNull(tag.subTags().getFirst().validatorAlias());
    assertTrue(tag.subTags().getFirst().displayText().contains("-field-iv:example"));
  }

  @Test
  void invalidOrMisplacedFieldFlagsFailClosed() {
    for (var tag :
        List.of(
            "<d:text:Single -field-iv:name>",
            "<d:text:Name -field-iv: && d:text:Age>",
            "<d:text:Name -field-iv && d:text:Age>",
            "<d:body[item]:STONE -field-iv:item && d:text:Age>",
            "<d:title:Form -field-iv:title && d:text:Age>",
            "<d:text:Name -field-iv:name -field-iv:other && d:text:Age>")) {
      assertThrows(IllegalArgumentException.class, () -> parser.parse("ticket " + tag), tag);
    }
  }
}

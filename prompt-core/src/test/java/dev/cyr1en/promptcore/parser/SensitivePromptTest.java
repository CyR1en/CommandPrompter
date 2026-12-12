package dev.cyr1en.promptcore.parser;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.plan.ExecutionPlanAdapter;
import org.junit.jupiter.api.Test;

class SensitivePromptTest {
  private final CommandLineParser parser = new CommandLineParser();

  @Test
  void oneSensitivePromptProtectsTheWholeCommandAndKeepsOtherFlags() {
    var parsed = parser.parse("login <name> <a:PIN -allowargs -sensitive -iv:pin -timeout:10>");
    assertFalse(parsed.promptTags().getFirst().sensitive());
    var pin = parsed.promptTags().getLast();
    assertTrue(pin.sensitive());
    assertTrue(pin.allowsArgs());
    assertEquals("PIN", pin.displayText());
    assertEquals("pin", pin.validatorAlias());
    assertEquals(10, pin.timeout());
    assertTrue(ExecutionPlanAdapter.fromParsedCommand(parsed).hasSensitiveInput());
  }

  @Test
  void compoundFlagAppliesToTheWholeDialog() {
    var parsed = parser.parse("login <d:text:Name && d:text:PIN -sensitive -str>");
    var dialog = parsed.promptTags().getFirst();
    assertTrue(dialog.sensitive());
    assertEquals("PIN", dialog.subTags().getLast().displayText());
    assertTrue(ExecutionPlanAdapter.fromParsedCommand(parsed).hasSensitiveInput());
  }

  @Test
  void quotedTextAndSimilarWordsRemainLiteral() {
    var parsed = parser.parse("say <a:Enter \"-sensitive\" or -sensitive_mode>");
    assertFalse(ExecutionPlanAdapter.fromParsedCommand(parsed).hasSensitiveInput());
    assertEquals(
        "Enter \"-sensitive\" or -sensitive_mode", parsed.promptTags().getFirst().displayText());
  }
}

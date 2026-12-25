package dev.cyr1en.promptpaper.screen.dialog;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.cyr1en.promptpaper.preset.ActionButtonConfig;
import org.junit.jupiter.api.Test;

class ActionButtonAnswersTest {

  @Test
  void returnValueWins() {
    assertEquals(
        "survival",
        ActionButtonAnswers.answerFor(
            new ActionButtonConfig("<green>Survival</green>", null, "survival")));
  }

  @Test
  void styledLabelFallsBackToItsVisibleText() {
    assertEquals(
        "Survival",
        ActionButtonAnswers.answerFor(
            new ActionButtonConfig("<green>Survival</green>", null, null)));
    assertEquals(
        "7 days",
        ActionButtonAnswers.answerFor(new ActionButtonConfig("<b>7 days</b>", null, null)));
    assertEquals(
        "Creative",
        ActionButtonAnswers.answerFor(
            new ActionButtonConfig("<gradient:red:blue>Creative</gradient>", null, null)));
    assertEquals(
        "Adventure",
        ActionButtonAnswers.answerFor(new ActionButtonConfig("&aAdventure", null, null)));
  }

  @Test
  void plainLabelIsUnchanged() {
    assertEquals("Yes", ActionButtonAnswers.answerFor(new ActionButtonConfig("Yes", null, null)));
  }
}

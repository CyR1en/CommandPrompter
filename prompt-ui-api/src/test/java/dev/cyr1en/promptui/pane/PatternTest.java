package dev.cyr1en.promptui.pane;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PatternTest {

  @Test
  void repeatsThePatternAcrossTheTarget() {
    var mask = new Pattern("10", "01").generateMask(3, 3);

    assertTrue(mask.isEnabled(0, 0));
    assertFalse(mask.isEnabled(1, 0));
    assertTrue(mask.isEnabled(2, 0));
    assertFalse(mask.isEnabled(0, 1));
    assertTrue(mask.isEnabled(1, 1));
    assertTrue(mask.isEnabled(0, 2));
  }

  @Test
  void rejectsPatternsThatCannotFormAGrid() {
    assertThrows(IllegalArgumentException.class, Pattern::new);
    assertThrows(IllegalArgumentException.class, () -> new Pattern(""));
    assertThrows(
        IllegalArgumentException.class, () -> new Pattern("111111111", "1", "111111111"));
  }
}

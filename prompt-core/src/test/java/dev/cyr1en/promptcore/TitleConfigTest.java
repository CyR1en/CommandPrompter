package dev.cyr1en.promptcore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class TitleConfigTest {

  @Test
  void acceptsNullAndPositiveTicks() {
    assertNull(new TitleConfig("Main", null, null).ticks());
    assertEquals(1, new TitleConfig("Main", null, 1).ticks());
  }

  @Test
  void rejectsZeroAndNegativeTicks() {
    // The prompt behind a title is opened on a delayed scheduler task, which refuses delays <= 0.
    assertThrows(IllegalArgumentException.class, () -> new TitleConfig("Main", null, 0));
    assertThrows(IllegalArgumentException.class, () -> new TitleConfig("Main", "Sub", -5));
  }
}

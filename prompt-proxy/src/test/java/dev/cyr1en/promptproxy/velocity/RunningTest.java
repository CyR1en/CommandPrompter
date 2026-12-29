package dev.cyr1en.promptproxy.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RunningTest {
  private static final Object ANN = new Object();

  private final Running now = new Running(ANN, "Level A b");

  /** What Velocity says about a command that runs at the same moment. */
  private void ranElsewhere(Object player, String line, boolean misread) {
    CompletableFuture.runAsync(() -> now.ran(player, line, misread)).join();
  }

  @Test
  void theThreadThatRanItKnowsHowItWent() {
    ranElsewhere(ANN, "level A b", true);
    now.ran(ANN, "level A b", false);
    assertFalse(now.wasMisread(), "only the other one with this line failed");

    ranElsewhere(ANN, "level A b", false);
    now.ran(ANN, "level A b", true);
    assertTrue(now.wasMisread(), "only this one failed");
  }

  @Test
  void anotherThreadKnowsItFromTheLine() {
    ranElsewhere(ANN, "level A b", false);
    assertFalse(now.wasMisread());

    var quick = new Running(ANN, "level A b");
    CompletableFuture.runAsync(() -> quick.ran(ANN, "level A b", true)).join();
    assertTrue(quick.wasMisread());
  }

  /** Velocity writes the name of a command in lower case, and nothing else. */
  @ParameterizedTest
  @CsvSource({"level A b, true", "LEVEL A b, true", "level a b, false", "level A, false"})
  void onlyTheSameLineCounts(String line, boolean counts) {
    now.ran(ANN, line, true);
    assertEquals(counts, now.wasMisread());
  }

  @Test
  void nobodyElseCounts() {
    now.ran(new Object(), "level A b", true);
    assertFalse(now.wasMisread());
  }
}

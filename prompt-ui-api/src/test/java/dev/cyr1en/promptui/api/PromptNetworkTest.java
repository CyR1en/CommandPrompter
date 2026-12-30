package dev.cyr1en.promptui.api;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptui.api.PromptNetwork.Query;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PromptNetworkTest {

  @ParameterizedTest
  @CsvSource({"-1, 45", "0, 0", "0, -1", "0, 46"})
  void aQueryOutOfRangeIsRefusedAtOnce(int offset, int limit) {
    assertThrows(IllegalArgumentException.class, () -> new Query("", "", offset, limit));
  }

  @ParameterizedTest
  @CsvSource({"0, 1", "0, 45", "2147483647, 45"})
  void aQueryInRangeIsAccepted(int offset, int limit) {
    assertDoesNotThrow(() -> new Query("", "", offset, limit));
  }

  @Test
  void aQueryWithoutATextIsRefusedAtOnce() {
    assertThrows(NullPointerException.class, () -> new Query(null, "", 0, 45));
    assertThrows(NullPointerException.class, () -> new Query("", null, 0, 45));
  }
}

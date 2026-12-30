package dev.cyr1en.promptcore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BuiltInPromptTypeTest {

  @Test
  void resolvesEveryAliasCaseInsensitivelyFromOneRegistry() {
    for (var type : BuiltInPromptType.values()) {
      for (var alias : type.aliases()) {
        assertEquals(type, BuiltInPromptType.resolve(alias.toUpperCase(Locale.ROOT)).orElseThrow());
        assertTrue(BuiltInPromptType.allAliases().contains(alias));
      }
    }
  }

  /** Every built-in key can clash with a custom screen, so this one has no long form. */
  @Test
  void theServerPickerReservesOneKeyOnly() {
    assertEquals(Set.of("srv"), BuiltInPromptType.SERVER.aliases());
    assertTrue(BuiltInPromptType.resolve("server").isEmpty());
  }
}

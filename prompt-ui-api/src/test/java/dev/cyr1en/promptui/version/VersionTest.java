package dev.cyr1en.promptui.version;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class VersionTest {

  @Test
  void parsesComponentsOrderingAndFormatting() {
    var v26 = Version.of("26.1");
    var v260 = Version.of("26.1.0");
    var v261 = Version.of("26.1.1");
    var pre1 = Version.of("26.1.1-pre1");
    var pre2 = Version.of("26.1.1-pre2");

    assertEquals(v26, v260);
    assertEquals(v26.hashCode(), v260.hashCode());
    assertEquals("26.1", v260.toString());
    assertEquals("26.1.1", v261.toString());
    assertEquals("26.1.1-pre1", pre1.toString());

    assertTrue(v26.compareTo(pre1) < 0);
    assertTrue(pre1.compareTo(pre2) < 0);
    assertTrue(pre2.compareTo(v261) < 0);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "abc", "1.2.3.4", "1.21-rc1", "v1.21.0"})
  void rejectsInvalidVersionStrings(String raw) {
    assertThrows(IllegalArgumentException.class, () -> Version.of(raw));
  }

  @ParameterizedTest
  @CsvSource({
    ">=1.21.0 <1.22.0, 1.21.0, true",
    ">=1.21.0 <1.22.0, 1.21.4, true",
    ">=1.21.0 <1.22.0, 1.22.0, false",
    ">=99.0.0 <2.0.0, 1.21.0, false",
    ">26.1.0 <=26.2.0, 26.1.0, false",
    ">26.1.0 <=26.2.0, 26.2.0, true",
    "=26.1.2-pre1, 26.1.2-pre1, true",
    "=26.1.2-pre1, 26.1.2, false"
  })
  void versionMatcherEvaluatesSingleAndCompoundRanges(
      String expr, String version, boolean expected) {
    assertEquals(expected, new VersionMatcher(expr).matches(Version.of(version)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "   ",
        "garbage",
        "1.21.0",
        ">=1.21.0 garbage",
        ">=1.0.0 garbage <2.0.0",
        ">=1.0.0 <",
        ">=99.0.0 garbage",
        ">=99.0.0 <1.2.3.4",
        "!=1.21.0"
      })
  void versionMatcherRejectsUnparseableExpressions(String expr) {
    var version = Version.of("26.1.2");
    assertThrows(IllegalArgumentException.class, () -> new VersionMatcher(expr).matches(version));
  }

  @Test
  void versionMatcherRejectsDeeplyDottedVersionsWithoutStackOverflow() {
    var version = Version.of("26.1.2");
    String manyComponents = ".0".repeat(10_000);
    assertThrows(
        IllegalArgumentException.class,
        () -> new VersionMatcher(">=1" + manyComponents).matches(version));
    assertThrows(
        IllegalArgumentException.class,
        () -> new VersionMatcher(">=99.0.0 <1" + manyComponents).matches(version));
  }
}

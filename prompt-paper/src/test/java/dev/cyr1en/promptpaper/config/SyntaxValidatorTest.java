package dev.cyr1en.promptpaper.config;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SyntaxValidatorTest {

  @Test
  void validateTokenAcceptsBoundaryLengthAndRejectsNullEmptyOverlongAndForbiddenChars() {
    assertDoesNotThrow(
        () -> SyntaxValidator.validateToken("a".repeat(SyntaxValidator.MAX_TOKEN_LENGTH), "tok"));

    assertThrows(NullPointerException.class, () -> SyntaxValidator.validateToken(null, "tok"));
    assertThrows(IllegalArgumentException.class, () -> SyntaxValidator.validateToken("", "tok"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            SyntaxValidator.validateToken("a".repeat(SyntaxValidator.MAX_TOKEN_LENGTH + 1), "tok"));
    assertThrows(
        IllegalArgumentException.class, () -> SyntaxValidator.validateToken("\u007F", "tok"));
    assertThrows(
        IllegalArgumentException.class, () -> SyntaxValidator.validateToken("\u0007", "tok"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"< ", " >", "\t", "\"", "'", "a'b"})
  void validateTokenRejectsWhitespaceAndQuotes(String bad) {
    assertThrows(IllegalArgumentException.class, () -> SyntaxValidator.validateToken(bad, "tok"));
  }

  @Test
  void validateCrossSyntaxRejectsEqualAndPrefixOverlappingDelimiters() {
    assertDoesNotThrow(() -> SyntaxValidator.validateCrossSyntax("<", ">", "{", "}", ":", "\\"));
    assertThrows(
        IllegalArgumentException.class,
        () -> SyntaxValidator.validateCrossSyntax("<", "<", "{", "}", ":", "\\"));
    assertThrows(
        IllegalArgumentException.class,
        () -> SyntaxValidator.validateCrossSyntax("{{", "}}", "{", "}", ":", "\\"));
    assertThrows(
        IllegalArgumentException.class,
        () -> SyntaxValidator.validateCrossSyntax("<", ">", "{", "}", ":", ":"));
  }

  @Test
  void collisionWarningsFlagParenthesesAndSlashEscapeOnly() {
    assertEquals(List.of(), SyntaxValidator.collisionWarnings("<", ">", "\\"));

    var parenWarnings = SyntaxValidator.collisionWarnings("(", ")", "\\");
    assertEquals(1, parenWarnings.size());
    assertTrue(parenWarnings.getFirst().contains("math(...)"));

    var slashWarnings = SyntaxValidator.collisionWarnings("<", ">", "/");
    assertEquals(1, slashWarnings.size());
    assertTrue(slashWarnings.getFirst().contains("https://example.com"));

    assertEquals(2, SyntaxValidator.collisionWarnings("(", ")", "/").size());
  }
}

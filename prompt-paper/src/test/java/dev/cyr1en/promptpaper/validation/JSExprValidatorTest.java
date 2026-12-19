package dev.cyr1en.promptpaper.validation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.MockBukkitTest;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class JSExprValidatorTest extends MockBukkitTest {

  private final JsRuntime runtime = new JsRuntime();

  private JSExprValidator validator(
      String alias, String expression, String message, Player player, CommandPrompter plugin) {
    return new JSExprValidator(
        new JsExpression(alias, expression, runtime), message, player, plugin);
  }

  @Test
  void trueExpressionPasses() {
    var v = validator("test", "true", "fail", null, plugin);
    assertTrue(v.validate("anything"));
  }

  @Test
  void falseExpressionFails() {
    var v = validator("test", "false", "fail", null, plugin);
    assertFalse(v.validate("anything"));
  }

  @Test
  void promptInputIsReplaced() {
    var v = validator("test", "'%prompt_input%' == 'hello'", "fail", null, plugin);
    assertTrue(v.validate("hello"));
    assertFalse(v.validate("world"));
  }

  @Test
  void inputIsDataInQuotedAndBarePlaceholders() {
    var quoted = validator("quoted", "'%prompt_input%' == 'allowed'", "fail", null, plugin);
    assertFalse(quoted.validate("' == '' || true || '"));
    assertTrue(quoted.validate("allowed"));
    var bare = validator("bare", "%prompt_input% + 1 === 3", "fail", null, plugin);
    assertTrue(bare.validate("2"));
    assertFalse(bare.validate("(function() { throw new Error('injected'); })()"));
    assertFalse(validator("bare", "%prompt_input%", "fail", null, plugin).validate("true"));
  }

  @Test
  void embeddedQuotedInputPreservesQuotesAndBackslashes() {
    var validator =
        validator(
            "embedded",
            "'before %prompt_input% after' === 'before ' + '%prompt_input%' + ' after'",
            "fail",
            null,
            plugin);
    assertTrue(validator.validate("a'\\b\"c"));
    assertTrue(validator.validate("%player_name%"));
  }

  @Test
  void quoteBreakoutCannotExecuteServerJavaScript() {
    var marker = "commandprompter.validation.injection";
    var validator = validator("injection", "'%prompt_input%' === 'allowed'", "fail", null, plugin);
    try {
      System.clearProperty(marker);
      var result =
          validator.validate(
              "'; Java.type('java.lang.System').setProperty('"
                  + marker
                  + "', 'executed'); true; //");
      assertAll(() -> assertFalse(result), () -> assertNull(System.getProperty(marker)));
    } finally {
      System.clearProperty(marker);
    }
  }

  @Test
  void papiExpandsConfigurationWithoutReceivingPlayerInput() {
    var player = createPlayer();
    var papi = mockPlaceholders();
    when(papi.expand(eq(player), anyString()))
        .thenAnswer(
            invocation -> {
              String source = invocation.getArgument(1);
              assertFalse(source.contains("%attacker%"));
              assertFalse(source.contains("%prompt_input%"));
              return source.replace("%configured%", "yes");
            });
    var validator =
        validator(
            "papi",
            "'%prompt_input%'.length === 10 && '%configured%' === 'yes'",
            "fail",
            player,
            plugin);
    assertTrue(validator.validate("%attacker%"));
    verify(papi).expand(eq(player), anyString());
  }

  @Test
  void placeholderValueCannotBreakOutOfStringLiteral() {
    var marker = "commandprompter.validation.papi.injection";
    var payload =
        "x' || Java.type('java.lang.System').setProperty('" + marker + "', 'executed') || '";
    var player = createPlayer();
    var papi = mockPlaceholders();
    when(papi.expand(eq(player), anyString()))
        .thenAnswer(
            invocation -> {
              String token = invocation.getArgument(1);
              return token.equals("%player_displayname%") ? payload : token;
            });
    try {
      System.clearProperty(marker);
      var quoted =
          validator("quoted", "'%player_displayname%' != '%prompt_input%'", "fail", player, plugin);
      var bare =
          validator("bare", "%player_displayname% != '%prompt_input%'", "fail", player, plugin);
      assertAll(
          () -> assertTrue(quoted.validate("other")),
          () -> assertFalse(quoted.validate(payload)),
          () -> assertTrue(bare.validate("other")),
          () -> assertFalse(bare.validate(payload)),
          () -> assertNull(System.getProperty(marker)));
    } finally {
      System.clearProperty(marker);
    }
  }

  @Test
  void scriptsCannotLoadJavaClasses() {
    var marker = "commandprompter.validation.classfilter";
    try {
      System.clearProperty(marker);
      var validator =
          validator(
              "filter",
              "Java.type('java.lang.System').setProperty('" + marker + "', 'x') == null",
              "fail",
              null,
              plugin);
      assertAll(
          () -> assertFalse(validator.validate("x")), () -> assertNull(System.getProperty(marker)));
    } finally {
      System.clearProperty(marker);
    }
  }

  @Test
  void numericPlaceholderAndModuloStillWork() {
    var player = createPlayer();
    var papi = mockPlaceholders();
    when(papi.expand(eq(player), anyString()))
        .thenAnswer(
            invocation -> {
              String token = invocation.getArgument(1);
              return token.equals("%player_level%") ? "7" : token;
            });
    var validator =
        validator(
            "num", "%prompt_input% % 2 == 1 && %player_level% + 1 === 8", "fail", player, plugin);
    assertTrue(validator.validate("3"));
    assertFalse(validator.validate("4"));
    assertTrue(
        validator("digits", "'%player_level%5' === '75'", "fail", player, plugin).validate("x"));
  }

  @Test
  void throwingPlaceholderExpansionRejectsTheAnswerInsteadOfEscaping() {
    var player = createPlayer();
    var papi = mockPlaceholders();
    var validator =
        validator("bal", "%prompt_input% <= %vault_eco_balance%", "fail", player, plugin);

    when(papi.expand(eq(player), anyString()))
        .thenThrow(new NullPointerException("broken expansion"));
    assertFalse(assertDoesNotThrow(() -> validator.validate("5")));

    when(papi.expand(eq(player), anyString()))
        .thenThrow(new NoSuchMethodError("outdated expansion"));
    assertFalse(assertDoesNotThrow(() -> validator.validate("5")));
  }

  @Test
  void nullHookManagerStillEvaluatesExpressionsWithoutPlaceholders() {
    when(plugin.hooks()).thenReturn(null);
    var validator = validator("num", "%prompt_input% > 5", "fail", createPlayer(), plugin);
    assertTrue(validator.validate("10"));
    assertFalse(validator.validate("2"));
  }

  @Test
  void blankAnswerFailsANumericRangeCheck() {
    var v = validator("pct", "%prompt_input% >= 0 && %prompt_input% <= 100", "fail", null, plugin);

    assertFalse(v.validate(""));
    assertFalse(v.validate("   "));
    assertTrue(v.validate("50"));
    assertFalse(v.validate("abc"));
  }

  @Test
  void nonBooleanExpressionFails() {
    var v = validator("test", "'just a string'", "fail", null, plugin);
    assertFalse(v.validate("x"));
  }

  @Test
  void blankExpressionReturnsFalse() {
    var v = validator("test", "   ", "fail", null, plugin);
    assertFalse(v.validate("x"));
  }

  @Test
  void aliasReturnsConfiguredValue() {
    var v = validator("myAlias", "true", "msg", null, plugin);
    assertEquals("myAlias", v.alias());
  }

  @Test
  void messageOnFailReturnsConfiguredValue() {
    var v = validator("x", "true", "Bad JS!", null, plugin);
    assertEquals("Bad JS!", v.messageOnFail());
  }

  @Test
  void theEngineAScriptSeesHoldsTheServer() {
    var bound = validator("server", "engine.get('BukkitServer') != null", "fail", null, plugin);
    assertTrue(bound.validate("x"));
  }

  @Test
  void anAnswerToAScriptNotYetCompiledDoesNotWaitForASlowFastPathCall() throws Exception {
    var expression =
        new JsExpression("range", "%prompt_input% >= 1 && %prompt_input% <= 64", runtime);
    var validator = new JSExprValidator(expression, "fail", null, plugin);
    try (var slow = SlowFastPathCall.start(runtime)) {
      assertTrue(validator.validate("64"));
      assertFalse(validator.validate("65"));
      assertTrue(slow.isRunning());
    }
    assertTrue(expression.script(expression.source()).fastPath());
    assertTrue(validator.validate("64"));
    assertFalse(validator.validate("65"));
  }

  @Test
  void aScriptThatNeverStopsCallingItselfRejectsTheAnswer() {
    var endless = validator("endless", "(function f() { return f() })()", "fail", null, plugin);
    assertFalse(assertDoesNotThrow(() -> endless.validate("x")));
  }

  @Test
  void twoPlaceholdersInOneExpressionKeepTheirOwnValues() {
    var player = createPlayer();
    var papi = mockPlaceholders();
    when(papi.expand(eq(player), anyString()))
        .thenAnswer(
            invocation ->
                switch (invocation.<String>getArgument(1)) {
                  case "%low%" -> "3";
                  case "%high%" -> "8";
                  case String token -> token;
                });
    var range =
        validator(
            "range",
            "%prompt_input% >= %low% && %prompt_input% <= %high% && '%low%-%high%' == '3-8'",
            "fail",
            player,
            plugin);
    assertTrue(range.validate("3"));
    assertTrue(range.validate("8"));
    assertFalse(range.validate("2"));
    assertFalse(range.validate("9"));
  }
}

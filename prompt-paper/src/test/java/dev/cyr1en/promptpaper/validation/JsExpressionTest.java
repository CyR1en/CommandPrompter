package dev.cyr1en.promptpaper.validation;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class JsExpressionTest {

  private final JsExpression expression =
      new JsExpression("range", "%prompt_input% > 0", new JsRuntime());

  @Test
  void aScriptIsCompiledOnceForTheLoadAndEveryAnswer() {
    var source = expression.source();
    var loaded = expression.script(source);
    assertTrue(loaded.fastPath());
    assertSame(loaded, expression.script(source));
    assertSame(loaded, expression.scriptForAnswer(source));
    assertSame(loaded, expression.scriptForAnswer(source));
  }

  @Test
  void aTextFirstSeenInAnAnswerIsCompiledOnce() {
    var text = expression.source() + " + 1";
    var first = expression.scriptForAnswer(text);
    assertTrue(first.fastPath());
    assertSame(first, expression.scriptForAnswer(text));
    assertSame(first, expression.script(text));
  }

  @Test
  void atMostSixteenScriptsAreKeptAndTheLeastRecentlyUsedGoesFirst() {
    var first = expression.scriptForAnswer("0");
    var second = expression.scriptForAnswer("1");
    for (int i = 2; i < 16; i++) expression.scriptForAnswer("" + i);
    assertSame(first, expression.scriptForAnswer("0"));

    expression.scriptForAnswer("16");

    assertSame(first, expression.scriptForAnswer("0"));
    assertNotSame(second, expression.scriptForAnswer("1"));
  }
}

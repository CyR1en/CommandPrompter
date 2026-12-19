package dev.cyr1en.promptpaper.validation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One configured {@code JS-Expression} and its compiled scripts. {@code %prompt_input%} is already
 * written as a binding name in {@link #source()}. An expression with PlaceholderAPI tokens has one
 * script per distinct set of tokens that resolved, because each resolved token becomes a binding
 * name in the text.
 */
final class JsExpression {

  /** Nearly every server needs one or two, with the tokens resolved and without. */
  private static final int MAX_SCRIPTS = 16;

  private final String alias;
  private final JsRuntime runtime;
  private final String source;
  private final Map<String, JsScript> scripts =
      Collections.synchronizedMap(
          new LinkedHashMap<>(4, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, JsScript> eldest) {
              return size() > MAX_SCRIPTS;
            }
          });

  JsExpression(String alias, String expression, JsRuntime runtime) {
    this.alias = alias;
    this.runtime = runtime;
    this.source = expression.replace("%prompt_input%", inputName());
  }

  String alias() {
    return alias;
  }

  /** The script text when no PlaceholderAPI token resolves. */
  String source() {
    return source;
  }

  /** The binding name of the player's answer. */
  String inputName() {
    return runtime.bindingPrefix() + "input";
  }

  /** The binding name of the resolved token with the given number. */
  String tokenName(int number) {
    return runtime.bindingPrefix() + "p" + number + "_";
  }

  /**
   * Returns the script for a text, compiled on its first use, or {@code null} when there is no
   * engine. Two threads that need the same new text at once may both compile it. Holding a lock of
   * this object across the compile could deadlock with a running script that asks for a validator.
   */
  JsScript script(String text) {
    var script = scripts.get(text);
    if (script != null) return script;
    script = runtime.compile(alias, text);
    if (script != null) scripts.put(text, script);
    return script;
  }
}

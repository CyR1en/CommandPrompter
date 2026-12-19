package dev.cyr1en.promptpaper.validation;

import java.util.Map;

/** One JS validator script, compiled once by a {@link JsRuntime} and run once per answer. */
public interface JsScript {

  /**
   * Returns whether the script runs as a strict function in a scope that every such script shares.
   * Any other script runs in a new scope per call.
   */
  boolean fastPath();

  /**
   * Runs the script once. A bound value that reads as a decimal number reaches the script as a
   * number and any other as a string. Inside a string literal a binding name becomes the value's
   * raw text.
   *
   * @param values each binding name the script uses, mapped to its raw text
   * @param server the object bound as {@code BukkitServer}
   * @param player the object bound as {@code BukkitPlayer}, or {@code null} to leave it undefined
   * @return what the script returned
   * @throws Exception what the script threw, or why it did not compile
   */
  Object evaluate(Map<String, String> values, Object server, Object player) throws Exception;
}

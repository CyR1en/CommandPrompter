package dev.cyr1en.promptpaper.validation;

import java.util.Map;

/** One JS validator script of a {@link JsRuntime}, run once per answer. */
public interface JsScript {

  /**
   * Returns whether the script was compiled to a strict function on the engine that every such
   * script shares. Any other script runs on a new engine per call. So does one call of a fast-path
   * script while another thread uses the shared engine.
   */
  boolean fastPath();

  /**
   * Runs the script once on the calling thread, which never waits for another script. A bound value
   * that reads as a decimal number reaches the script as a number and any other as a string. Inside
   * a string literal a binding name becomes the value's raw text.
   *
   * @param values each binding name the script uses, mapped to its raw text
   * @param server the object bound as {@code BukkitServer}
   * @param player the object bound as {@code BukkitPlayer}, or {@code null} to leave it undefined
   * @return what the script returned
   * @throws Exception what the script threw, or why it could not run
   */
  Object evaluate(Map<String, String> values, Object server, Object player) throws Exception;
}

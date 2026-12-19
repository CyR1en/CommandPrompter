package dev.cyr1en.promptpaper.validation;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.hook.capability.PlaceholderProvider;
import dev.cyr1en.promptpaper.util.PluginLogger;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Validates user input by evaluating a compiled JavaScript expression. The expression may reference
 * {@code %prompt_input%} (bound as data), {@code BukkitServer}, and {@code BukkitPlayer}.
 * PlaceholderAPI placeholders are resolved one by one when the PapiHook is active and are bound as
 * data as well. Scripts cannot load Java classes. Without a script engine every answer is rejected.
 */
public class JSExprValidator implements InputValidator, CompoundableValidator {

  public static final Type DEFAULT_TYPE = Type.AND;
  private final JsExpression expression;
  private final String messageOnFail;
  private final Player inputPlayer;
  private final CommandPrompter plugin;
  private final PluginLogger logger;
  private Type type = DEFAULT_TYPE;

  JSExprValidator(
      JsExpression expression, String messageOnFail, Player inputPlayer, CommandPrompter plugin) {
    this.expression = expression;
    this.messageOnFail = messageOnFail;
    this.inputPlayer = inputPlayer;
    this.plugin = plugin;
    this.logger = plugin.getPluginLogger();
  }

  /**
   * Evaluates the JavaScript expression. The input and every resolved PlaceholderAPI placeholder
   * are bound as script variables, never pasted into the source. Returns {@code true} only if the
   * expression evaluates to a {@code Boolean} {@code true}.
   */
  @Override
  public boolean validate(String input) {
    // A blank answer would coerce to 0 in a numeric comparison; reject it as
    // CompoundedValidator does.
    if (input == null || input.isBlank()) return false;

    var values = new HashMap<String, String>();
    values.put(expression.inputName(), input);
    String text;
    try {
      var hooks = plugin.hooks();
      text =
          hooks != null && inputPlayer != null
              ? hooks
                  .placeholders()
                  .provider()
                  .map(provider -> bindPlaceholders(provider, values))
                  .orElse(expression.source())
              : expression.source();
    } catch (Exception | LinkageError e) {
      // A third-party PlaceholderAPI expansion threw; the answer cannot be validated, so reject
      // it instead of letting the throwable escape the prompt's answer handling.
      logger.warn("Validator '" + alias() + "' could not resolve a placeholder: " + e);
      return false;
    }

    logger.debug("JS expression: " + text);
    var script = expression.script(text);
    if (script == null) return false;
    try {
      var result = script.evaluate(values, Bukkit.getServer(), inputPlayer);
      if (result instanceof Boolean valid) return valid;
      logger.debug("JS expression did not return a boolean");
      return false;
    } catch (Exception e) {
      logger.debug("JS expression failed to evaluate: " + e.getMessage());
      return false;
    }
  }

  /**
   * Replaces each {@code %...%} token that PlaceholderAPI resolves with a unique binding name and
   * records its value. Tokens are resolved one at a time so a value can never reach the source.
   */
  private String bindPlaceholders(PlaceholderProvider provider, Map<String, String> values) {
    var source = expression.source();
    var out = new StringBuilder();
    int i = 0;
    while (i < source.length()) {
      int end = source.charAt(i) == '%' ? source.indexOf('%', i + 1) : -1;
      if (end > i + 1) {
        var token = source.substring(i, end + 1);
        var value = provider.expand(inputPlayer, token);
        if (value != null && !value.equals(token)) {
          var binding = expression.tokenName(values.size());
          values.put(binding, value);
          out.append(binding);
          i = end + 1;
          continue;
        }
      }
      out.append(source.charAt(i++));
    }
    return out.toString();
  }

  @Override
  public String alias() {
    return expression.alias();
  }

  @Override
  public String messageOnFail() {
    return messageOnFail;
  }

  @Override
  public Player inputPlayer() {
    return inputPlayer;
  }

  @Override
  public Type getType() {
    return type;
  }

  @Override
  public void setType(Type type) {
    this.type = type;
  }
}

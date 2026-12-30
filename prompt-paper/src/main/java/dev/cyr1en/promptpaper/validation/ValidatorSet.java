package dev.cyr1en.promptpaper.validation;

import dev.cyr1en.promptcore.config.ConfigurationException;
import dev.cyr1en.promptcore.config.YamlDocument;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.bukkit.entity.Player;

/**
 * The validators of one configuration generation, read once from {@code Input-Validation}. A lookup
 * reads no YAML and compiles no pattern. A section the configuration spells wrongly does not stop
 * the load: {@link #has} and {@link #bind} throw its error each time the alias is used.
 */
public final class ValidatorSet {

  private static final String SECTION = "Input-Validation";

  private final Map<String, Entry> entries;

  /** The answer for every alias that has no entry of its own. */
  private final Entry others;

  private final int sections;

  private ValidatorSet(Map<String, Entry> entries, Entry others, int sections) {
    this.entries = entries;
    this.others = others;
    this.sections = sections;
  }

  /**
   * Reads every validator of a loaded {@code prompt-config.yml}, whose aliases are known to be
   * unique text. No script is compiled here.
   *
   * @param raw the document to read
   * @param js the runtime that compiles the {@code JS-Expression} texts
   * @param warn receives one message for each section that cannot be used as written
   */
  public static ValidatorSet read(YamlDocument raw, JsRuntime js, Consumer<String> warn) {
    var entries = new HashMap<String, Entry>();
    var sections = raw.getKeys(SECTION);
    for (var section : sections) {
      // The section name comes from the file and may contain a dot.
      var path = YamlDocument.path(SECTION, section);
      try {
        raw.getKeys(path);
      } catch (ConfigurationException e) {
        // Sections are looked up in file order, so nothing past this one can be found either.
        warn.accept(
            "prompt-config.yml: the validators in section '"
                + section
                + "' and in every section after it cannot be used: "
                + e.getMessage());
        return new ValidatorSet(entries, new Unreadable(e), sections.size());
      }
      var alias = raw.getString(path + ".Alias");
      if (!isSet(alias)) continue;
      var entry = readEntry(raw, path, alias, js);
      if (entry instanceof Broken broken) {
        warn.accept(
            "prompt-config.yml: the validator '"
                + alias
                + "' cannot be used: "
                + broken.error().getMessage());
      }
      entries.put(alias, entry);
    }
    return new ValidatorSet(entries, new Unknown(), sections.size());
  }

  private static Entry readEntry(YamlDocument raw, String path, String alias, JsRuntime js) {
    try {
      if (!isConfigured(raw, path)) return new Unknown();
    } catch (RuntimeException e) {
      return new Unreadable(e);
    }
    try {
      return readRules(raw, path, alias, js);
    } catch (RuntimeException e) {
      return new Unbuildable(e);
    }
  }

  /** Stops at the first rule, so an unreadable value after it does not hide that there is one. */
  private static boolean isConfigured(YamlDocument raw, String path) {
    return isSet(raw.getString(path + ".JS-Expression"))
        || isSet(raw.getString(path + ".Regex"))
        || readOnline(raw, path) != Online.NOT_CHECKED;
  }

  /** The order of the reads decides which error a section with several mistakes reports. */
  private static Rules readRules(YamlDocument raw, String path, String alias, JsRuntime js) {
    var message = "";
    JsExpression script = null;
    var expression = raw.getString(path + ".JS-Expression");
    if (isSet(expression)) {
      script = new JsExpression(alias, expression, js);
      message = readMessage(raw, path);
    }
    Pattern pattern = null;
    var regex = raw.getString(path + ".Regex");
    if (isSet(regex)) {
      pattern = Pattern.compile(regex);
      message = readMessage(raw, path);
    }
    var online = readOnline(raw, path);
    if (online != Online.NOT_CHECKED) message = readMessage(raw, path);
    return new Rules(script, pattern, online, message);
  }

  private static String readMessage(YamlDocument raw, String path) {
    var message = raw.getString(path + ".Err-Message");
    return message != null ? message : "";
  }

  /**
   * Reads the typed value, so every YAML spelling of true ({@code true}, {@code yes}, {@code on})
   * counts. A text value counts only when it reads {@code true} or {@code network}.
   */
  private static Online readOnline(YamlDocument raw, String path) {
    var node = path + ".Online-Player";
    if (raw.get(node) instanceof Boolean flag)
      return flag ? Online.LIKE_COMMAND : Online.NOT_CHECKED;
    var text = raw.getString(node);
    if ("network".equalsIgnoreCase(text)) return Online.NETWORK;
    return Boolean.parseBoolean(text) ? Online.LIKE_COMMAND : Online.NOT_CHECKED;
  }

  private static boolean isSet(String value) {
    return value != null && !value.isBlank();
  }

  /**
   * Returns whether a validator is configured for the alias.
   *
   * @param alias the validator alias (e.g. {@code "is"}, {@code "ss"})
   * @return {@code true} if at least one check is configured for the alias, {@code false} otherwise
   * @throws ConfigurationException if the configuration cannot say whether there is one
   */
  public boolean has(String alias) {
    return isSet(alias) && find(alias).has();
  }

  /**
   * Whether a player on another server passes the online-player check of this alias. Then find out
   * who is there, and bind the validator with the names that were found.
   *
   * @param origin who wrote the command line that the answer belongs to
   */
  public boolean checksNetwork(String alias, CommandOrigin origin) {
    return isSet(alias) && find(alias) instanceof Rules rules && rules.checksNetwork(origin);
  }

  /**
   * Returns the validator for the alias, combining its regex, JS expression and online-player
   * checks. The last one knows only the players on this server.
   *
   * @param alias the validator alias (e.g. {@code "is"}, {@code "ss"})
   * @param player the player being validated (used by JS-expression and player validators)
   * @param plugin the plugin instance (needed for JS-expression evaluation)
   * @return a compound or single validator, or a no-op if alias is null/blank
   * @throws IllegalArgumentException if alias is non-blank but no validator is configured
   * @throws ConfigurationException if the validator's section has a value of the wrong kind
   */
  public InputValidator bind(String alias, Player player, CommandPrompter plugin) {
    return bind(alias, player, plugin, Set.of());
  }

  /**
   * Like {@link #bind(String, Player, CommandPrompter)}.
   *
   * @param elsewhere the answers that are names of players on other servers, for an alias that
   *     {@link #checksNetwork}
   */
  public InputValidator bind(
      String alias, Player player, CommandPrompter plugin, Set<String> elsewhere) {
    return isSet(alias) ? find(alias).bind(alias, player, plugin, elsewhere) : new NoopValidator();
  }

  /** Compiles every JS expression that is not compiled yet. The first one builds the engine. */
  public void compileAll() {
    scripts().forEach(script -> script.script(script.source()));
  }

  /** Returns the aliases whose validator evaluates a JS expression. */
  public Set<String> jsAliases() {
    return scripts().map(JsExpression::alias).collect(Collectors.toUnmodifiableSet());
  }

  /** Returns the aliases {@link #has} answers {@code true} for. */
  public Set<String> usableAliases() {
    return entries.entrySet().stream()
        .filter(
            entry -> entry.getValue() instanceof Rules || entry.getValue() instanceof Unbuildable)
        .map(Map.Entry::getKey)
        .collect(Collectors.toUnmodifiableSet());
  }

  /** Returns how many sections of {@code Input-Validation} give no usable alias. */
  public int unusableSections() {
    return sections - usableAliases().size();
  }

  private Stream<JsExpression> scripts() {
    return entries.values().stream()
        .map(entry -> entry instanceof Rules rules ? rules.script() : null)
        .filter(Objects::nonNull);
  }

  private Entry find(String alias) {
    return entries.getOrDefault(alias, others);
  }

  /** What the configuration says about one alias. */
  private sealed interface Entry {
    boolean has();

    InputValidator bind(String alias, Player player, CommandPrompter plugin, Set<String> elsewhere);
  }

  /** What {@code Online-Player} says. */
  private enum Online {
    NOT_CHECKED,
    /** The whole network in a command that belongs to the proxy, otherwise this server. */
    LIKE_COMMAND,
    NETWORK
  }

  /** At least one rule. {@code script} and {@code regex} are null when that rule is not set. */
  private record Rules(JsExpression script, Pattern regex, Online online, String message)
      implements Entry {
    boolean checksNetwork(CommandOrigin origin) {
      return online == Online.NETWORK
          || (online == Online.LIKE_COMMAND && origin == CommandOrigin.PROXY);
    }

    @Override
    public boolean has() {
      return true;
    }

    @Override
    public InputValidator bind(
        String alias, Player player, CommandPrompter plugin, Set<String> elsewhere) {
      var checks = new ArrayList<InputValidator>(3);
      if (script != null) checks.add(new JSExprValidator(script, message, player, plugin));
      if (regex != null) checks.add(new RegexValidator(alias, regex, message, player));
      if (online != Online.NOT_CHECKED) {
        checks.add(new OnlinePlayerValidator(alias, message, player, plugin, elsewhere));
      }
      return checks.size() == 1
          ? checks.getFirst()
          : new CompoundedValidator(alias, message, player, checks.toArray(new InputValidator[0]));
    }
  }

  /** No section has the alias, or its section has no rule. */
  private record Unknown() implements Entry {
    @Override
    public boolean has() {
      return false;
    }

    @Override
    public InputValidator bind(
        String alias, Player player, CommandPrompter plugin, Set<String> elsewhere) {
      throw new IllegalArgumentException("Unknown validator alias: " + alias);
    }
  }

  private sealed interface Broken extends Entry {
    RuntimeException error();

    @Override
    default InputValidator bind(
        String alias, Player player, CommandPrompter plugin, Set<String> elsewhere) {
      throw error();
    }
  }

  /** A section that has a rule but cannot be built into a validator. */
  private record Unbuildable(RuntimeException error) implements Broken {
    @Override
    public boolean has() {
      return true;
    }
  }

  /** A section that cannot say whether it has a rule. */
  private record Unreadable(RuntimeException error) implements Broken {
    @Override
    public boolean has() {
      throw error;
    }
  }
}

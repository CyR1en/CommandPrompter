package dev.cyr1en.promptpaper.config;

import dev.cyr1en.promptcore.config.RecordConfigLoader;
import dev.cyr1en.promptcore.config.SnakeYamlDocument;
import dev.cyr1en.promptcore.config.YamlDocument;
import dev.cyr1en.promptcore.config.annotations.type.ConfigHeader;
import dev.cyr1en.promptcore.config.annotations.type.ConfigPath;
import dev.cyr1en.promptcore.config.annotations.type.SectionComments;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.CustomScreenRegistry;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import dev.cyr1en.promptpaper.validation.ValidatorSet;
import java.io.File;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Convenience facade that loads and caches all plugin config records and the i18n service.
 *
 * <p>Constructed once at plugin enable; call {@link #reload()} to re-read from disk.
 */
public class PaperConfigLoader {

  /**
   * Seed these entries only when creating {@code config.yml}. An administrator can remove them
   * without a later reload adding them back.
   */
  private static final List<Map.Entry<String, Object>> CONFIG_SAMPLES =
      List.of(
          Map.entry("Prompt-Timeout-Warnings", List.of()),
          Map.entry(
              "Permission-Attachment.Permissions.GAMEMODE",
              List.of(
                  "bukkit.command.gamemode",
                  "essentials.gamemode.survival",
                  "essentials.gamemode.creative")));

  /**
   * Example validators written only when {@code prompt-config.yml} is first created, so an admin
   * who removes them does not get them back.
   */
  private static final List<Map.Entry<String, Object>> PROMPT_CONFIG_SAMPLES =
      List.of(
          Map.entry("Input-Validation.Integer-Sample.Alias", "is"),
          Map.entry("Input-Validation.Integer-Sample.Regex", "^\\d+"),
          Map.entry(
              "Input-Validation.Integer-Sample.Err-Message", "&cPlease enter a valid integer!"),
          Map.entry("Input-Validation.Alpha-Sample.Alias", "ss"),
          Map.entry("Input-Validation.Alpha-Sample.Regex", "[A-Za-z ]+"),
          Map.entry(
              "Input-Validation.Alpha-Sample.Err-Message",
              "&cInput must only consist letters of the alphabet!"));

  private final CommandPrompter plugin;
  private final RecordConfigLoader configManager;
  private final JsRuntime js;
  private volatile ConfigSnapshot snapshot;

  /**
   * How long a reload's compile waits for the threads that use the shared engine. The first engine
   * build takes under a second on a quiet machine, so a reload during startup compiles unless the
   * machine is busy.
   */
  private static final Duration COMPILE_WAIT = Duration.ofSeconds(2);

  /** Compiles the JS validators of the first load, or null when it has none. */
  private final Thread firstCompile;

  /**
   * Creates the loader and immediately loads all config files. Values the loader clamps into range
   * are logged as warnings on every load, at startup and on reload. JS validators compile on a
   * background thread, because the first one builds the script engine. An answer never waits for
   * that thread. That thread logs one warning when the engine is missing. See {@link
   * #awaitValidators()}.
   *
   * @param plugin the owning plugin
   */
  public PaperConfigLoader(CommandPrompter plugin) {
    this(plugin, new JsRuntime());
  }

  /**
   * Creates the loader as {@link #PaperConfigLoader(CommandPrompter)} does, with the runtime that
   * compiles the JS validators of every generation it loads.
   */
  public PaperConfigLoader(CommandPrompter plugin, JsRuntime js) {
    this.plugin = plugin;
    this.js = js;
    this.configManager =
        new RecordConfigLoader(
            plugin.getDataFolder(), warning -> plugin.getLogger().warning(warning));
    publishReload(read());
    this.firstCompile = compileInBackground(snapshot.validators());
  }

  private Thread compileInBackground(ValidatorSet validators) {
    if (validators.jsAliases().isEmpty()) return null;
    return Thread.ofPlatform()
        .daemon()
        .name("CommandPrompter validator compiler")
        .start(
            () -> {
              try {
                validators.compileAll();
                warnIfScriptEngineMissing(validators);
              } catch (Throwable t) {
                plugin.getLogger().warning("JS validators will compile on first use: " + t);
              }
            });
  }

  /**
   * Waits until the JS validators of the first load are compiled. Returns at once when there are
   * none, and early when the calling thread is interrupted. Never throws.
   */
  public void awaitValidators() {
    if (firstCompile == null) return;
    try {
      firstCompile.join();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void warnIfScriptEngineMissing(ValidatorSet validators) {
    if (!js.absent()) return;
    plugin
        .getLogger()
        .warning(
            "The JavaScript engine is not loaded, so these JS validators reject every answer: "
                + listed(validators.jsAliases())
                + ". Everything else works. Restart the server with access to Maven Central to"
                + " download the engine. If that does not help, delete the server's"
                + " libraries/org/openjdk and libraries/org/ow2 folders before the restart. A"
                + " server without that access can copy those two folders from a server that has"
                + " the engine. Cause: "
                + js.buildFailure());
  }

  private static String listed(Set<String> aliases) {
    return aliases.stream().sorted().collect(Collectors.joining(", "));
  }

  /** Fully parsed configuration generation that has not yet been published. */
  public record PreparedReload(
      CommandPrompterConfig config,
      PromptConfig promptConfig,
      PaperI18n i18n,
      ValidatorSet validators) {
    public PreparedReload {
      Objects.requireNonNull(config, "config");
      Objects.requireNonNull(promptConfig, "promptConfig");
      Objects.requireNonNull(i18n, "i18n");
      Objects.requireNonNull(validators, "validators");
    }
  }

  /**
   * Re-reads and validates all configuration files without changing the active state. It compiles
   * no JS validator. {@link #compileValidators} does, so that a caller can release its locks first.
   */
  public PreparedReload prepareReload() {
    return read();
  }

  /**
   * Compiles the JS validators of a prepared generation. While other threads use the shared engine
   * it waits, for two seconds at most, so the caller must hold no lock that an answer could need. A
   * validator that this call does not compile is compiled by its first answer.
   */
  public void compileValidators(PreparedReload prepared) {
    Objects.requireNonNull(prepared, "prepared");
    var validators = prepared.validators();
    if (validators.jsAliases().isEmpty()) return;
    if (!js.whenFree(COMPILE_WAIT, validators::compileAll)) {
      plugin
          .getLogger()
          .warning(
              "The JavaScript engine stayed busy, so this reload did not wait for it. Its JS"
                  + " validators compile on first use.");
    }
  }

  private PreparedReload read() {
    var newConfig =
        load(CommandPrompterConfig.class, CommandPrompterConfig.Sections::read, CONFIG_SAMPLES);
    plugin
        .getLogger()
        .fine(
            "config.yml loaded: timeout="
                + newConfig.promptTimeout()
                + " debug="
                + newConfig.debugMode()
                + " fancy="
                + newConfig.fancyLogger()
                + " locale="
                + newConfig.locale());
    if (newConfig.isUsingDeprecatedArgumentRegex()) {
      plugin
          .getLogger()
          .warning(
              "Argument-Regex is deprecated; using derived delimiters '"
                  + newConfig.parserConfig().opening()
                  + "' and '"
                  + newConfig.parserConfig().closing()
                  + "'. Please migrate to Syntax.Prompt.Open and Syntax.Prompt.Close.");
    } else if (newConfig.hasArgumentRegexDisagreement()) {
      plugin
          .getLogger()
          .warning(
              "Argument-Regex is deprecated and conflicts with Syntax.Prompt; using Syntax.Prompt.");
    }
    var parserConfig = newConfig.parserConfig();
    for (var warning :
        SyntaxValidator.collisionWarnings(
            parserConfig.opening(), parserConfig.closing(), parserConfig.escape())) {
      plugin.getLogger().warning(warning);
    }
    var validatorWarnings = new ArrayList<String>();
    var newPromptConfig =
        load(
            PromptConfig.class,
            document -> PromptConfig.Sections.read(document, js, validatorWarnings::add),
            PROMPT_CONFIG_SAMPLES);
    for (var warning : newPromptConfig.itemModelWarnings()) {
      plugin.getLogger().warning(warning);
    }
    plugin
        .getLogger()
        .fine("prompt-config.yml loaded: mappings=" + newPromptConfig.getScreenMappings().size());

    for (var warning : validatorWarnings) {
      plugin.getLogger().warning(warning);
    }

    var newI18n =
        new PaperI18n(
            newConfig.locale(),
            plugin.getDataFolder(),
            plugin.getClass().getClassLoader(),
            plugin.getLogger(),
            (player, text) -> {
              var hooks = plugin.hooks();
              return hooks != null ? hooks.placeholders().expandLocale(player, text) : text;
            });
    plugin.getLogger().fine("i18n reloaded for locale=" + newConfig.locale());
    return new PreparedReload(
        newConfig, newPromptConfig, newI18n, newPromptConfig.sections().validators());
  }

  /**
   * Loads a config record, adding the example entries to its file only when this load creates the
   * file. The examples are not record nodes, so the loader never restores them once removed.
   */
  private <T> T load(
      Class<T> configClass,
      Function<YamlDocument, ?> sections,
      List<Map.Entry<String, Object>> samples) {
    var file =
        new File(plugin.getDataFolder(), configClass.getAnnotation(ConfigPath.class).value());
    boolean created = !file.exists();
    var config = configManager.getConfig(configClass, sections);
    if (!created) return config;
    var document = new SnakeYamlDocument(file);
    for (var sample : samples) document.set(sample.getKey(), sample.getValue(), null);
    // The loader only writes comments for keys it adds, so register the section comments here for
    // the sample keys being added; a later load of the unchanged file would not write them.
    var sectionComments = configClass.getAnnotation(SectionComments.class);
    if (sectionComments != null) {
      for (var comment : sectionComments.value()) {
        document.setComments(comment.path(), comment.comments());
      }
    }
    document.save(configClass.getAnnotation(ConfigHeader.class).value());
    return configManager.getConfig(configClass, sections);
  }

  /** Publishes a prepared generation after validating custom-screen mapping collisions. */
  public void publishReload(PreparedReload prepared) {
    publishReload(prepared, () -> {});
  }

  /**
   * Publishes a prepared generation and the remaining runtime snapshots under the same custom
   * screen mutation lock. The callback must contain only non-throwing snapshot assignments.
   */
  public void publishReload(PreparedReload prepared, Runnable publishRuntimeSnapshots) {
    Objects.requireNonNull(prepared, "prepared");
    Objects.requireNonNull(publishRuntimeSnapshots, "publishRuntimeSnapshots");

    var published =
        new ConfigSnapshot(
            prepared.config(), prepared.promptConfig(), prepared.i18n(), prepared.validators());
    var customRegistry = customRegistry();
    if (customRegistry != null) {
      customRegistry.validateMappingsAndPublish(
          prepared.promptConfig().getScreenMappings(),
          () -> {
            publishRuntimeSnapshots.run();
            snapshot = published;
          });
    } else {
      publishRuntimeSnapshots.run();
      snapshot = published;
    }
    plugin.getLogger().fine("Configuration reloaded successfully");
  }

  /**
   * Checks a prepared generation's screen mappings against the active custom screens without
   * publishing anything, so a collision can reject a reload before any session is torn down. {@link
   * #publishReload} repeats the check under the same lock when it publishes.
   *
   * @throws IllegalStateException if a configured mapping collides with an active custom screen
   */
  public void validateMappings(PreparedReload prepared) {
    Objects.requireNonNull(prepared, "prepared");
    var customRegistry = customRegistry();
    if (customRegistry != null) {
      customRegistry.validateMappingsAndPublish(
          prepared.promptConfig().getScreenMappings(), () -> {});
    }
  }

  /**
   * Checks that a prepared generation adds no JS validator that could not run. An alias whose live
   * validator already evaluates a JS expression may change its expression, because it rejects every
   * answer either way. A refusal is logged here. Call it after {@link #compileValidators}, because
   * a missing engine is noticed only when something is compiled. When that call gave up waiting for
   * a busy engine, a missing engine may still be unknown. The reload then goes on, and a JS
   * validator it added rejects every answer if the engine turns out to be missing. The warning of
   * the first load does not name that validator.
   *
   * @throws IllegalStateException if there is no script engine and an alias gains its first JS
   *     expression
   */
  public void validateScriptEngine(PreparedReload prepared) {
    Objects.requireNonNull(prepared, "prepared");
    if (!js.absent()) return;
    var added = new HashSet<>(prepared.validators().jsAliases());
    added.removeAll(snapshot.validators().jsAliases());
    if (added.isEmpty()) return;
    var refusal =
        "the JavaScript engine is not loaded, so these new JS validators cannot run: "
            + listed(added)
            + ". Restart the server, because the engine is loaded only when it starts. If JS"
            + " validators still fail after that, the console says what to do.";
    plugin.getLogger().warning("Reload refused: " + refusal + " Cause: " + js.buildFailure());
    throw new IllegalStateException(refusal);
  }

  private CustomScreenRegistry customRegistry() {
    if (plugin == null) return null;
    if (plugin.getCustomScreenRegistry() != null) return plugin.getCustomScreenRegistry();
    return plugin.getScreenKeyResolver() != null
        ? plugin.getScreenKeyResolver().customRegistry()
        : null;
  }

  /** Re-reads, validates, and atomically publishes this loader's configuration state. */
  public void reload() {
    var prepared = prepareReload();
    compileValidators(prepared);
    validateScriptEngine(prepared);
    publishReload(prepared);
  }

  /**
   * Returns the live configuration generation. A reload replaces it as a whole, so two calls may
   * return different generations.
   */
  public ConfigSnapshot snapshot() {
    return snapshot;
  }

  public CommandPrompterConfig getConfig() {
    return snapshot().config();
  }

  public PromptConfig getPromptConfig() {
    return snapshot().promptConfig();
  }

  public PaperI18n getI18n() {
    return snapshot().i18n();
  }
}

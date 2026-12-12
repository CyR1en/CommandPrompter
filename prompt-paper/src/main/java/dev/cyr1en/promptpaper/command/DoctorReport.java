package dev.cyr1en.promptpaper.command;

import com.google.gson.GsonBuilder;
import dev.cyr1en.promptcore.ItemSource;
import dev.cyr1en.promptcore.config.ConfigurationException;
import dev.cyr1en.promptcore.config.YamlDocument;
import dev.cyr1en.promptcore.config.annotations.field.IntegerConstraint;
import dev.cyr1en.promptcore.config.annotations.field.NodeName;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.AliasedSection;
import dev.cyr1en.promptpaper.config.CommandPrompterConfig;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.config.SyntaxValidator;
import dev.cyr1en.promptpaper.hook.HookManager;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import dev.cyr1en.promptpaper.hook.hooks.BuiltInHooks;
import dev.cyr1en.promptpaper.item.catalog.CatalogSnapshot;
import dev.cyr1en.promptpaper.preset.ItemPrompt;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import io.papermc.paper.ServerBuildInfo;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Only aggregate diagnostics belong here. The export serializes this record, never live objects,
 * localized messages, configuration values, or exception text. Null means a check was unavailable.
 */
record DoctorReport(
    String pluginVersion,
    String minecraftVersion,
    Integer serverBuild,
    UiProvider uiProvider,
    List<String> activeHooks,
    Boolean placeholderApi,
    BedrockForms bedrockForms,
    Integer activeSessions,
    Integer pendingApprovals,
    PresetCounts presets,
    Validation validation,
    Configuration activeConfiguration) {

  record UiProvider(boolean selected, String target) {}

  enum BedrockForms {
    DISABLED,
    READY,
    FALLBACK
  }

  enum Validation {
    PASSED,
    WARNINGS,
    INCOMPLETE
  }

  record PresetCounts(
      int prompts, int postCommands, int approvalGates, int conditionalPostCommands) {}

  record Configuration(
      boolean syntaxWarning,
      int clampedValues,
      int ignoredItemModels,
      int validators,
      int incompleteValidators,
      Integer unresolvedValidators,
      Integer unresolvedCategories,
      Integer unusablePresetIds) {
    Validation status() {
      if (unresolvedValidators == null || unresolvedCategories == null)
        return Validation.INCOMPLETE;
      if (syntaxWarning
          || clampedValues > 0
          || ignoredItemModels > 0
          || incompleteValidators > 0
          || unresolvedValidators > 0
          || unresolvedCategories > 0
          || unusablePresetIds > 0) {
        return Validation.WARNINGS;
      }
      return Validation.PASSED;
    }
  }

  // Allow release numbers and common prerelease markers, never a fork's free-form build string.
  private static final Pattern VERSION =
      Pattern.compile(
          "(?i)[0-9]{1,4}(?:\\.[0-9]{1,4}){1,2}(?:-(?:snapshot|dev|test|alpha|beta|pre|rc)(?:[.-]?[0-9]{1,5})?)?");

  private static String version(String value) {
    return value != null && VERSION.matcher(value).matches() ? value : null;
  }

  static DoctorReport capture(CommandPrompter plugin) {
    var factory = plugin.getPromptFactory();
    var hooks = plugin.hooks();
    var engine = plugin.getEngine();
    var approvals = plugin.getApprovalCoordinator();
    var loader = plugin.getConfigLoader();
    var config = read(loader::getConfig);
    var promptConfig = read(loader::getPromptConfig);
    var registry = plugin.getPresetRegistry();
    var catalogs = plugin.getItemCatalogRegistry();
    var presets = registry == null ? null : read(registry::getSnapshot);
    var catalog = catalogs == null ? null : read(catalogs::getSnapshot);

    // Reload publishes several snapshots in sequence. Never compare different generations.
    var checks =
        read(
            () -> {
              if (config == null
                  || promptConfig == null
                  || (engine != null && engine.isReloadInProgress())
                  || config != loader.getConfig()) return null;
              return inspect(config, promptConfig, presets, catalog);
            });

    return new DoctorReport(
        read(() -> version(plugin.getPluginMeta().getVersion())),
        read(() -> version(plugin.getServer().getMinecraftVersion())),
        read(DoctorReport::serverBuildNumber),
        factory == null
            ? null
            : read(
                () ->
                    new UiProvider(
                        factory.providerCount() > 0,
                        factory.selectedProviderTarget().map(DoctorReport::version).orElse(null))),
        hooks == null ? null : read(() -> activeHookNames(hooks)),
        hooks == null ? null : read(() -> hooks.placeholders().isAvailable()),
        config == null ? null : read(() -> bedrockStatus(config, hooks)),
        engine == null ? null : read(engine::activeSessionCount),
        approvals == null ? null : read(approvals::pendingApprovalCount),
        presets == null
            ? null
            : new PresetCounts(
                presets.promptCount(), presets.postCommandCount(),
                presets.approvalGateCount(), presets.conditionalPostCommandCount()),
        checks == null ? Validation.INCOMPLETE : checks.status(),
        checks);
  }

  private static Integer serverBuildNumber() {
    var number = ServerBuildInfo.buildInfo().buildNumber();
    return number.isPresent() ? number.getAsInt() : null;
  }

  private static List<String> activeHookNames(HookManager hooks) {
    var active = hooks.activeHookIds();
    return BuiltInHooks.all().stream()
        .filter(hook -> active.contains(hook.id()))
        .map(hook -> hook.targetPlugin().orElse(hook.id()))
        .toList();
  }

  private static BedrockForms bedrockStatus(CommandPrompterConfig config, HookManager hooks) {
    if (!config.geyserAnvilForms()) return BedrockForms.DISABLED;
    if (hooks == null) return null;
    return hooks.providers(BedrockFormProvider.class).isEmpty()
        ? BedrockForms.FALLBACK
        : BedrockForms.READY;
  }

  private static Configuration inspect(
      CommandPrompterConfig config,
      PromptConfig prompts,
      PresetSnapshot presets,
      CatalogSnapshot catalog) {
    var parser = config.parserConfig();
    var template = config.templateSyntax();
    SyntaxValidator.validateCrossSyntax(
        parser.opening(),
        parser.closing(),
        template.open(),
        template.close(),
        template.transformSeparator(),
        template.escape());
    boolean syntaxWarning =
        config.isUsingDeprecatedArgumentRegex()
            || config.hasArgumentRegexDisagreement()
            || !SyntaxValidator.collisionWarnings(
                    parser.opening(), parser.closing(), parser.escape())
                .isEmpty();

    var raw = prompts.rawConfig();
    var sections = raw.getKeys("Input-Validation");
    var aliases = new HashSet<String>();
    for (var section : sections) {
      var path = YamlDocument.path("Input-Validation", section);
      try {
        var alias = raw.getString(path + ".Alias");
        if (alias != null && !alias.isBlank() && hasRule(raw, path)) aliases.add(alias);
      } catch (ConfigurationException malformed) {
        // A non-scalar rule counts as an unusable section. Keep checking the other aliases.
      }
    }

    int missingValidators = 0;
    int missingCategories = 0;
    int unusableIds = 0;
    if (presets != null) {
      for (var definition : presets.prompts().values()) {
        for (var alias : definition.validatorAliases()) {
          if (!aliases.contains(alias)) missingValidators++;
        }
        if (definition instanceof ItemPrompt item
            && item.source() == ItemSource.CATALOG
            && catalog != null
            && !catalog.hasCategory(item.category())) missingCategories++;
      }
      unusableIds =
          (int)
              Stream.concat(presets.getPromptIds().stream(), presets.getPostCommandIds().stream())
                  .filter(id -> id.codePoints().anyMatch(Character::isWhitespace))
                  .count();
    }
    return new Configuration(
        syntaxWarning,
        clamped(config) + clamped(prompts),
        prompts.itemModelWarnings().size(),
        aliases.size(),
        sections.size() - aliases.size(),
        presets == null ? null : missingValidators,
        presets == null || catalog == null ? null : missingCategories,
        presets == null ? null : unusableIds);
  }

  /** Same rules as PromptConfig.hasValidator, without rescanning all sections for each alias. */
  private static boolean hasRule(YamlDocument raw, String path) {
    var js = raw.getString(path + ".JS-Expression");
    if (js != null && !js.isBlank()) return true;
    var regex = raw.getString(path + ".Regex");
    if (regex != null && !regex.isBlank()) return true;
    var online = path + ".Online-Player";
    if (raw.get(online) instanceof Boolean enabled) return enabled;
    return Boolean.parseBoolean(raw.getString(online));
  }

  /** The loader keeps the original YAML value even when it clamps a record component. */
  private static int clamped(AliasedSection settings) {
    int count = 0;
    for (var field : settings.getClass().getDeclaredFields()) {
      var range = field.getAnnotation(IntegerConstraint.class);
      if (range == null) continue;
      var name = field.getAnnotation(NodeName.class);
      var path = name == null ? field.getName() : name.value();
      if (settings.rawConfig().get(path) == null) continue;
      int raw = settings.rawConfig().getInt(path);
      if (raw < range.min() || raw > range.max()) count++;
    }
    return count;
  }

  private static <T> T read(Supplier<T> check) {
    try {
      return check.get();
    } catch (RuntimeException | LinkageError | ServiceConfigurationError unavailable) {
      // A failed probe must not leak exception details or hide unrelated results.
      return null;
    }
  }

  String export(Path dataFolder) throws IOException {
    if (!Files.isDirectory(dataFolder, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Plugin data directory unavailable");
    }
    var json = new GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(this);
    var name = "doctor-" + System.currentTimeMillis() + ".json";
    Files.writeString(
        dataFolder.resolve(name),
        json + "\n",
        StandardOpenOption.CREATE_NEW,
        StandardOpenOption.WRITE);
    return name;
  }
}

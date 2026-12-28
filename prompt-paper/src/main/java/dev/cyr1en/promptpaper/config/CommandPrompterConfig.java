package dev.cyr1en.promptpaper.config;

import dev.cyr1en.promptcore.ParserConfig;
import dev.cyr1en.promptcore.config.RecordConfigLoader;
import dev.cyr1en.promptcore.config.YamlDocument;
import dev.cyr1en.promptcore.config.annotations.field.ConfigNode;
import dev.cyr1en.promptcore.config.annotations.field.IntegerConstraint;
import dev.cyr1en.promptcore.config.annotations.field.NodeComment;
import dev.cyr1en.promptcore.config.annotations.field.NodeDefault;
import dev.cyr1en.promptcore.config.annotations.field.NodeName;
import dev.cyr1en.promptcore.config.annotations.type.ConfigHeader;
import dev.cyr1en.promptcore.config.annotations.type.ConfigPath;
import dev.cyr1en.promptcore.config.annotations.type.Configuration;
import dev.cyr1en.promptcore.config.annotations.type.SectionComment;
import dev.cyr1en.promptcore.config.annotations.type.SectionComments;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import java.util.List;
import java.util.Objects;

/**
 * Core plugin settings loaded from {@code config.yml}.
 *
 * <p>Controls timeouts, permissions, tab-completion, debug mode, and ignored commands. What the
 * file holds besides these settings, such as the permission attachments, is in {@link #sections()}.
 */
@Configuration
@ConfigPath("config.yml")
@ConfigHeader({"Command PrompterPaper", "Configuration"})
@SectionComments({
  @SectionComment(
      path = "Prompt-Timeout-Warnings",
      comments = {
        "Seconds remaining when a player receives a warning, for example [30, 10, 5].",
        "An empty list disables warnings. Values at or above the prompt timeout are skipped."
      }),
  @SectionComment(
      path = "Syntax",
      comments = {"Syntax Configuration"}),
  @SectionComment(
      path = "Syntax.Prompt",
      comments = {"Prompt tag delimiter configuration"}),
  @SectionComment(
      path = "Syntax.Template",
      comments = {"Template placeholder syntax configuration"}),
  @SectionComment(
      path = "Permission-Attachment",
      comments = {"Permission Attachment Config"}),
  @SectionComment(
      path = "Network",
      comments = {
        "Prompts across the servers behind a Velocity or BungeeCord proxy.",
        "Does nothing until this plugin runs on the proxy as well."
      }),
  @SectionComment(
      path = "Permission-Attachment.Permissions",
      comments = {"Permissions to temporarily attach to the player."}),
  @SectionComment(
      path = "Permission-Attachment.Permissions.GAMEMODE",
      comments = {"Usage - /playerdelegate <player> GAMEMODE <command>"})
})
public record CommandPrompterConfig(
    Sections sections,
    @ConfigNode
        @NodeName("Prompt-Prefix")
        @NodeDefault("<gradient:gold:yellow>[Prompter]</gradient> ")
        @NodeComment({"Set the plugin prefix"})
        String promptPrefix,
    @ConfigNode
        @NodeName("Prompt-Timeout")
        @NodeDefault("300")
        @IntegerConstraint(min = 0, max = 3600)
        @NodeComment({
          "After how many seconds until CommandPrompter cancels a prompt",
          "0 disables the timeout; a dialog prompt still ends after 12 hours, when its buttons",
          "expire"
        })
        int promptTimeout,
    @ConfigNode
        @NodeName("Cancel-Keyword")
        @NodeDefault("cancel")
        @NodeComment({"Word that cancels command prompting."})
        String cancelKeyword,
    @ConfigNode
        @NodeName("Max-Answer-Length")
        @NodeDefault("256")
        @IntegerConstraint(
            min = 1,
            max = dev.cyr1en.promptcore.session.PromptSession.MAX_ANSWER_LENGTH)
        @NodeComment({"Maximum allowed character length for prompt answers."})
        int maxAnswerLength,
    @ConfigNode
        @NodeName("Enable-Permission")
        @NodeDefault("true")
        @NodeComment({
          "Enable permission check before a player can use the prompting feature",
          "",
          "Checking for promptpaper.use"
        })
        boolean enablePermission,
    @ConfigNode
        @NodeName("Debug-Mode")
        @NodeDefault("false")
        @NodeComment({"Enable debug mode for CommandPrompter."})
        boolean debugMode,
    @ConfigNode
        @NodeName("Fancy-Logger")
        @NodeDefault("true")
        @NodeComment({"Enable fancy ANSI colored console output."})
        boolean fancyLogger,
    @ConfigNode
        @NodeName("Show-Complete-Command")
        @NodeDefault("true")
        @NodeComment({
          "Should CommandPrompter send the completed command to the player after it runs?",
          "Commands containing a sensitive prompt always skip this message."
        })
        boolean showCompleted,
    @ConfigNode
        @NodeName("Show-Prompt-Cancelled")
        @NodeDefault("true")
        @NodeComment({"Should CommandPrompter send a prompt cancellation message to the player."})
        boolean showCancelled,
    @ConfigNode
        @NodeName("Argument-Regex")
        @NodeDefault("<.*?>")
        @NodeComment({
          "DEPRECATED: Use Syntax.Prompt instead.",
          "This will determine if a part of a command is a prompt.",
          "",
          "ONLY CHANGE THE FIRST AND LAST. The opening and closing delimiters",
          "must each be a single character (e.g. [.*?]) and must not overlap",
          "Syntax.Template.Open/Close, which default to { and }.",
          "Changes take effect on /commandprompter reload."
        })
        String argumentRegex,
    @ConfigNode
        @NodeName("Syntax.Prompt.Open")
        @NodeDefault("<")
        @NodeComment({"Opening delimiter for prompt tags in commands."})
        String syntaxPromptOpen,
    @ConfigNode
        @NodeName("Syntax.Prompt.Close")
        @NodeDefault(">")
        @NodeComment({"Closing delimiter for prompt tags in commands."})
        String syntaxPromptClose,
    @ConfigNode
        @NodeName("Syntax.Template.Open")
        @NodeDefault("{")
        @NodeComment({"Opening delimiter for template placeholders."})
        String syntaxTemplateOpen,
    @ConfigNode
        @NodeName("Syntax.Template.Close")
        @NodeDefault("}")
        @NodeComment({"Closing delimiter for template placeholders."})
        String syntaxTemplateClose,
    @ConfigNode
        @NodeName("Syntax.Template.Transform-Separator")
        @NodeDefault(":")
        @NodeComment({"Separator between reference key and transformer specification."})
        String syntaxTransformSeparator,
    @ConfigNode
        @NodeName("Syntax.Template.Escape")
        @NodeDefault("\\")
        @NodeComment({"Escape character for template syntax."})
        String syntaxTemplateEscape,
    @ConfigNode
        @NodeName("Ignore-MiniMessage")
        @NodeDefault("true")
        @NodeComment({
          "When the prompt delimiters are angle brackets (< >), MiniMessage",
          "formatting tags (e.g. <red>, </red>, <gradient:gold:yellow>) use the same",
          "syntax. When enabled, CommandPrompter detects and ignores MiniMessage tags",
          "so they are not treated as prompts."
        })
        boolean ignoreMiniMessage,
    @ConfigNode
        @NodeName("Ignored-Commands")
        @NodeDefault("sampleCommand, sampleCommand2")
        @NodeComment({"What commands should CommandPrompter ignore", "", "Do not include the /"})
        List<String> ignoredCommands,
    @ConfigNode
        @NodeName("Allowed-Commands-In-Prompt")
        @NodeDefault("sampleCommand, sampleCommand2")
        @NodeComment({
          "What commands should CommandPrompter allow while a player is completing a prompt.",
          "",
          "Do not include the /"
        })
        List<String> allowedWhileInPrompt,
    @ConfigNode
        @NodeName("Command-Tab-Complete")
        @NodeDefault("true")
        @NodeComment({"Enable command tab complete for CommandPrompter"})
        boolean commandTabComplete,
    @ConfigNode
        @NodeName("Permission-Attachment.ticks")
        @NodeDefault("0")
        @NodeComment({
          "Deprecated and ignored. Temporary permission attachments are always",
          "removed immediately after the delegated command returns."
        })
        int permissionAttachmentTicks,
    @ConfigNode
        @NodeName("Locale")
        @NodeDefault("en_US")
        @NodeComment({
          "Language locale for plugin messages (e.g. en_US, es_ES).",
          "Bundled locales are loaded from the plugin JAR.",
          "Custom overrides go in plugins/CommandPrompterPaper/locales/"
        })
        String locale,
    @ConfigNode
        @NodeName("Geyser-Anvil-Forms")
        @NodeDefault("false")
        @NodeComment({
          "Opt in to substituting Anvil UI prompts (including PlayerUI search) with a native",
          "Bedrock CustomForm for Bedrock players when Geyser or Floodgate is available.",
          "Falls back to the standard Bedrock anvil (or chat) when disabled or unavailable.",
          "Changes take effect on /commandprompter reload."
        })
        boolean geyserAnvilForms,
    @ConfigNode
        @NodeName("Network.Enabled")
        @NodeDefault("true")
        @NodeComment({"Set this to false to keep this server on its own."})
        boolean networkEnabled,
    @ConfigNode
        @NodeName("Network.Follow-Delay")
        @NodeDefault("10")
        @IntegerConstraint(min = 0, max = 100)
        @NodeComment({
          "How many ticks a command with -follow waits after the player arrives here,",
          "so that other plugins have loaded the player."
        })
        int networkFollowDelay) {

  /**
   * What {@code config.yml} holds besides the nodes of the record, read once while the file loads.
   *
   * @param timeoutWarnings the {@code Prompt-Timeout-Warnings}, descending and distinct
   * @param permissionGroups the permissions of each {@code Permission-Attachment} group
   * @param clampedValues how many integers in the file are outside their allowed range
   */
  public record Sections(
      List<Integer> timeoutWarnings,
      SectionEntries<List<String>> permissionGroups,
      int clampedValues) {

    /**
     * Reads the sections of a document that has its defaults.
     *
     * @throws RuntimeException if the timeout warnings are not whole seconds in range
     */
    public static Sections read(YamlDocument document) {
      return new Sections(
          readTimeoutWarnings(document),
          SectionEntries.read(
              document,
              "Permission-Attachment.Permissions",
              path -> document.getList(path).stream().map(Object::toString).toList()),
          RecordConfigLoader.clampedValues(document, CommandPrompterConfig.class));
    }
  }

  /** Validate snapshot constraints and syntax consistency when constructed. */
  public CommandPrompterConfig {
    Objects.requireNonNull(sections, "sections must not be null");
    if (promptTimeout < 0 || promptTimeout > 3600) {
      throw new IllegalArgumentException(
          "Prompt-Timeout must be between 0 and 3600 (0=disabled); got: " + promptTimeout);
    }
    if (maxAnswerLength < 1
        || maxAnswerLength > dev.cyr1en.promptcore.session.PromptSession.MAX_ANSWER_LENGTH) {
      throw new IllegalArgumentException(
          "Max-Answer-Length must be between 1 and "
              + dev.cyr1en.promptcore.session.PromptSession.MAX_ANSWER_LENGTH
              + "; got: "
              + maxAnswerLength);
    }

    String effectivePromptOpen = syntaxPromptOpen;
    String effectivePromptClose = syntaxPromptClose;
    boolean derivedFromArgumentRegex = false;

    if (argumentRegex != null && !argumentRegex.isBlank() && !argumentRegex.equals("<.*?>")) {
      if ("<".equals(syntaxPromptOpen) && ">".equals(syntaxPromptClose)) {
        try {
          var derived = ParserConfig.fromArgumentRegex(argumentRegex);
          effectivePromptOpen = derived.opening();
          effectivePromptClose = derived.closing();
          derivedFromArgumentRegex = true;
        } catch (IllegalArgumentException ignored) {
        }
      }
    }

    try {
      SyntaxValidator.validateCrossSyntax(
          effectivePromptOpen,
          effectivePromptClose,
          syntaxTemplateOpen,
          syntaxTemplateClose,
          syntaxTransformSeparator,
          syntaxTemplateEscape);
    } catch (IllegalArgumentException e) {
      if (!derivedFromArgumentRegex) throw e;
      // The admin never wrote Syntax.Prompt; say where the prompt delimiters came from.
      throw new IllegalArgumentException(
          "Argument-Regex '"
              + argumentRegex
              + "' sets the prompt delimiters to '"
              + effectivePromptOpen
              + "' and '"
              + effectivePromptClose
              + "', which conflict with Syntax.Template. Choose other delimiters, or change"
              + " Syntax.Template.Open/Close. "
              + e.getMessage(),
          e);
    }
  }

  /**
   * Builds the {@link ParserConfig} derived from this configuration.
   *
   * <p>If {@code Argument-Regex} is set to a non-default value while {@code Syntax.Prompt} remains
   * at its defaults, prompt delimiters are derived from {@code Argument-Regex} for backward
   * compatibility. Otherwise, {@code Syntax.Prompt} is authoritative.
   */
  public ParserConfig parserConfig() {
    String effectivePromptOpen = syntaxPromptOpen;
    String effectivePromptClose = syntaxPromptClose;

    if (argumentRegex != null && !argumentRegex.isBlank() && !argumentRegex.equals("<.*?>")) {
      if ("<".equals(syntaxPromptOpen) && ">".equals(syntaxPromptClose)) {
        try {
          var derived = ParserConfig.fromArgumentRegex(argumentRegex);
          effectivePromptOpen = derived.opening();
          effectivePromptClose = derived.closing();
        } catch (IllegalArgumentException ignored) {
        }
      }
    }
    return new ParserConfig(effectivePromptOpen, effectivePromptClose, syntaxTemplateEscape);
  }

  /** Builds the {@link TemplateSyntax} derived from this configuration. */
  public TemplateSyntax templateSyntax() {
    return new TemplateSyntax(
        syntaxTemplateOpen, syntaxTemplateClose, syntaxTransformSeparator, syntaxTemplateEscape);
  }

  /** Returns whether old-only {@code Argument-Regex} was used to derive prompt delimiters. */
  public boolean isUsingDeprecatedArgumentRegex() {
    if (argumentRegex == null || argumentRegex.isBlank() || argumentRegex.equals("<.*?>")) {
      return false;
    }
    return "<".equals(syntaxPromptOpen) && ">".equals(syntaxPromptClose);
  }

  /** Returns whether explicit {@code Syntax.Prompt} and {@code Argument-Regex} disagree. */
  public boolean hasArgumentRegexDisagreement() {
    if (argumentRegex == null || argumentRegex.isBlank() || argumentRegex.equals("<.*?>")) {
      return false;
    }
    if (!("<".equals(syntaxPromptOpen) && ">".equals(syntaxPromptClose))) {
      try {
        var derived = ParserConfig.fromArgumentRegex(argumentRegex);
        return !derived.opening().equals(syntaxPromptOpen)
            || !derived.closing().equals(syntaxPromptClose);
      } catch (IllegalArgumentException e) {
        return true;
      }
    }
    return false;
  }

  /** Descending, distinct warning thresholds. An existing config without the key stays silent. */
  public List<Integer> promptTimeoutWarnings() {
    return sections.timeoutWarnings();
  }

  private static List<Integer> readTimeoutWarnings(YamlDocument rawConfig) {
    var values = rawConfig.getList("Prompt-Timeout-Warnings");
    if (values.isEmpty()) return List.of();
    var warnings = new java.util.TreeSet<Integer>(java.util.Comparator.reverseOrder());
    for (var value : values) {
      if (!(value instanceof Integer seconds) || seconds < 1 || seconds > 3600) {
        throw new IllegalArgumentException(
            "Prompt-Timeout-Warnings must contain whole seconds from 1 to 3600");
      }
      warnings.add(seconds);
    }
    return List.copyOf(warnings);
  }

  /**
   * Returns the permission list for a named permission-attachment group.
   *
   * @param key the group key (e.g. {@code "GAMEMODE"})
   * @return permission strings, or an empty array if the key is absent
   */
  public String[] getPermissionAttachment(String key) {
    var permissions = sections.permissionGroups().get(key);
    return permissions != null ? permissions.toArray(String[]::new) : new String[0];
  }

  /**
   * Returns all group keys under {@code Permission-Attachment.Permissions}.
   *
   * @return key names, or an empty array if none are configured
   */
  public String[] getPermissionKeys() {
    return sections.permissionGroups().keys().toArray(String[]::new);
  }
}

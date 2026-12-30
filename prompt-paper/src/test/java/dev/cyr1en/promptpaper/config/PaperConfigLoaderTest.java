package dev.cyr1en.promptpaper.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.config.ConfigurationException;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.CustomScreenRegistry;
import dev.cyr1en.promptpaper.custom.ScreenKeyResolver;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import dev.cyr1en.promptpaper.validation.RegexValidator;
import dev.cyr1en.promptpaper.validation.SlowFastPathCall;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PaperConfigLoaderTest {

  private CommandPrompter plugin;
  @TempDir Path tempDir;

  @BeforeEach
  void setUpPlugin() {
    plugin = mock(CommandPrompter.class);
    when(plugin.getName()).thenReturn("CommandPrompterPaper");
    when(plugin.getLogger()).thenReturn(Logger.getLogger("CommandPrompterPaper"));
    when(plugin.getComponentLogger()).thenReturn(ComponentLogger.logger("CommandPrompterPaper"));
    when(plugin.getPluginLogger()).thenReturn(new PluginLogger(plugin));
  }

  /** Routes the plugin logger to a list of the warning messages it receives. */
  private List<String> captureWarnings() {
    var warnings = new ArrayList<String>();
    var logger = Logger.getAnonymousLogger();
    logger.setUseParentHandlers(false);
    logger.addHandler(
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            if (record.getLevel() == Level.WARNING) warnings.add(record.getMessage());
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        });
    when(plugin.getLogger()).thenReturn(logger);
    return warnings;
  }

  private static void replaceInFile(Path file, String from, String to) throws Exception {
    var text = Files.readString(file);
    assertTrue(text.contains(from), () -> "missing <" + from + "> in:\n" + text);
    Files.writeString(file, text.replace(from, to));
  }

  @Test
  void warningsAreOptInOrderedAndDistinctAndInvalidReloadsAreAtomic() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin);
    var file = tempDir.resolve("config.yml");
    var defaults = Files.readString(file);
    assertTrue(loader.getConfig().promptTimeoutWarnings().isEmpty());
    var node = "Prompt-Timeout-Warnings: []";
    assertTrue(defaults.contains(node));
    Files.writeString(file, defaults.replace(node, ""));
    loader.reload();
    assertTrue(loader.getConfig().promptTimeoutWarnings().isEmpty());
    assertFalse(Files.readString(file).contains(node));
    Files.writeString(file, defaults.replace(node, "Prompt-Timeout-Warnings: [2, 10, 2, 5]"));
    loader.reload();
    var published = loader.getConfig();
    assertEquals(List.of(10, 5, 2), published.promptTimeoutWarnings());

    Files.writeString(file, defaults.replace(node, "Prompt-Timeout-Warnings: 30"));
    assertThrows(ConfigurationException.class, loader::reload);
    assertSame(published, loader.getConfig());

    for (var invalid : List.of("[0]", "[-1]", "[1.5]", "[3601]", "[bad]")) {
      Files.writeString(file, defaults.replace(node, "Prompt-Timeout-Warnings: " + invalid));
      var error = assertThrows(IllegalArgumentException.class, loader::reload, invalid);
      assertTrue(error.getMessage().contains("Prompt-Timeout-Warnings"), error::getMessage);
      assertSame(published, loader.getConfig());
    }
  }

  @Test
  void outOfRangeIntegersAreClampedAndWarnedOnEveryLoadWithoutRewritingTheFile() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var warnings = captureWarnings();
    var loader = new PaperConfigLoader(plugin);
    assertEquals(List.of(), warnings);
    var file = tempDir.resolve("config.yml");
    replaceInFile(file, "Prompt-Timeout: 300", "Prompt-Timeout: 99999");
    replaceInFile(file, "Max-Answer-Length: 256", "Max-Answer-Length: 0");
    var written = Files.readString(file);
    var modified = FileTime.fromMillis(1_000_000_000_000L);
    Files.setLastModifiedTime(file, modified);

    loader.reload();

    assertEquals(3600, loader.getConfig().promptTimeout());
    assertEquals(1, loader.getConfig().maxAnswerLength());
    var expected =
        List.of(
            "config.yml: 'Prompt-Timeout' is 99999, outside the allowed range 0 to 3600; using"
                + " 3600.",
            "config.yml: 'Max-Answer-Length' is 0, outside the allowed range 1 to 1024; using 1.");
    assertEquals(expected, warnings);
    assertEquals(written, Files.readString(file));
    assertEquals(modified, Files.getLastModifiedTime(file));

    warnings.clear();
    loader.reload();
    assertEquals(expected, warnings);
    assertEquals(written, Files.readString(file));
  }

  @Test
  void thePickerTellsPagesAndOffersToClearASearchByDefault() {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());

    var prompts = new PaperConfigLoader(plugin).getPromptConfig();

    assertEquals("&8%page%/%pages%", prompts.pageLine());
    assertEquals("&8%server%", prompts.serverLine());
    assertEquals("Barrier", prompts.searchClearItem());
    assertEquals(8, prompts.searchClearColumn());
    assertEquals("&7Clear search", prompts.searchClearText());
  }

  @Test
  void outOfRangeConfirmationSlotIsClampedAndWarned() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var warnings = captureWarnings();
    var loader = new PaperConfigLoader(plugin);
    replaceInFile(tempDir.resolve("prompt-config.yml"), "Slot: 11", "Slot: 40");

    loader.reload();

    assertEquals(26, loader.getPromptConfig().confirmationConfirmItemSlot());
    assertEquals(
        List.of(
            "prompt-config.yml: 'ConfirmationUI.GUI.Confirm-Item.Slot' is 40, outside the allowed"
                + " range 0 to 26; using 26."),
        warnings);
  }

  @Test
  void dialogTextWidthAboveTheDialogLimitIsClampedTo1024AndWarned() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var warnings = captureWarnings();
    var loader = new PaperConfigLoader(plugin);
    replaceInFile(tempDir.resolve("prompt-config.yml"), "Width: 200", "Width: 4000");

    loader.reload();

    assertEquals(1024, loader.getPromptConfig().dialogTextWidth());
    assertEquals(
        List.of(
            "prompt-config.yml: 'DialogUI.Defaults.Text.Width' is 4000, outside the allowed range"
                + " 1 to 1024; using 1024."),
        warnings);
  }

  @Test
  void slotsThatCollideOnlyAfterClampingFailWithWarningsNamingTheWrittenValues() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var warnings = captureWarnings();
    var loader = new PaperConfigLoader(plugin);
    var file = tempDir.resolve("prompt-config.yml");
    replaceInFile(file, "Slot: 11", "Slot: 30");
    replaceInFile(file, "Slot: 15", "Slot: 35");

    var ex = assertThrows(IllegalArgumentException.class, loader::reload);

    assertTrue(ex.getMessage().contains("must be distinct"), ex.getMessage());
    assertTrue(ex.getMessage().contains("clamped"), ex.getMessage());
    assertEquals(2, warnings.size(), warnings::toString);
    assertTrue(warnings.get(0).contains("'ConfirmationUI.GUI.Confirm-Item.Slot' is 30"));
    assertTrue(warnings.get(1).contains("'ConfirmationUI.GUI.Cancel-Item.Slot' is 35"));
  }

  @Test
  void geyserAnvilFormsRequiresExplicitOptIn() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin);
    assertFalse(loader.getConfig().geyserAnvilForms());
    var file = tempDir.resolve("config.yml");
    Files.writeString(
        file,
        Files.readString(file).replace("Geyser-Anvil-Forms: false", "Geyser-Anvil-Forms: true"));
    loader.reload();
    assertTrue(loader.getConfig().geyserAnvilForms());
  }

  @Test
  void dialogCloseInventoryOnOpenDefaultsTrueAndCanBeDisabled() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin);
    assertTrue(loader.getPromptConfig().dialogConfig().closeInventoryOnOpen());
    replaceInFile(
        tempDir.resolve("prompt-config.yml"),
        "Close-Inventory-On-Open: true",
        "Close-Inventory-On-Open: false");
    loader.reload();
    assertFalse(loader.getPromptConfig().dialogConfig().closeInventoryOnOpen());
  }

  @Test
  void preparedConfigurationIsInvisibleUntilPublished() {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin);
    var oldConfig = loader.getConfig();
    var oldPromptConfig = loader.getPromptConfig();
    var oldI18n = loader.getI18n();

    var prepared = loader.prepareReload();

    assertSame(oldConfig, loader.getConfig());
    assertSame(oldPromptConfig, loader.getPromptConfig());
    assertSame(oldI18n, loader.getI18n());
    loader.publishReload(prepared);
    assertSame(prepared.config(), loader.getConfig());
    assertSame(prepared.promptConfig(), loader.getPromptConfig());
    assertSame(prepared.i18n(), loader.getI18n());
  }

  @Test
  void failedReloadKeepsTheCompletePublishedState() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin);
    var oldConfig = loader.getConfig();
    var oldPromptConfig = loader.getPromptConfig();
    var oldI18n = loader.getI18n();

    Files.writeString(
        tempDir.resolve("prompt-config.yml"), "PlayerUI:\n  Size: 20\n", StandardCharsets.UTF_8);

    assertThrows(IllegalArgumentException.class, loader::reload);
    assertSame(oldConfig, loader.getConfig());
    assertSame(oldPromptConfig, loader.getPromptConfig());
    assertSame(oldI18n, loader.getI18n());
  }

  @Test
  void parenthesisPromptDelimitersLoadWithAWarningOnStartupAndReload() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    Files.writeString(
        tempDir.resolve("config.yml"),
        "Syntax:\n  Prompt:\n    Open: \"(\"\n    Close: \")\"\n",
        StandardCharsets.UTF_8);
    var warnings = captureWarnings();

    var loader = new PaperConfigLoader(plugin);

    assertEquals("(", loader.getConfig().parserConfig().opening());
    var expected =
        List.of(
            "The prompt delimiters '(' and ')' contain a parenthesis, so math(...) cannot be used"
                + " in an inline post-command. Put such a post-command in a preset instead.");
    assertEquals(expected, warnings);
    warnings.clear();
    loader.reload();
    assertEquals(expected, warnings);
  }

  @Test
  void parenthesisDelimitersDerivedFromArgumentRegexAreWarnedToo() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    Files.writeString(
        tempDir.resolve("config.yml"), "Argument-Regex: \"(.*?)\"\n", StandardCharsets.UTF_8);
    var warnings = captureWarnings();

    var loader = new PaperConfigLoader(plugin);

    assertEquals(")", loader.getConfig().parserConfig().closing());
    assertTrue(
        warnings.stream().anyMatch(w -> w.contains("math(...) cannot be used")),
        warnings::toString);
  }

  @Test
  void slashEscapeLoadsWithAWarning() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    Files.writeString(
        tempDir.resolve("config.yml"),
        "Syntax:\n  Template:\n    Escape: \"/\"\n",
        StandardCharsets.UTF_8);
    var warnings = captureWarnings();

    var loader = new PaperConfigLoader(plugin);

    assertEquals("/", loader.getConfig().syntaxTemplateEscape());
    assertEquals(
        List.of(
            "Syntax.Template.Escape is '/', so '//' in a command is read as an escaped '/'"
                + " (https://example.com becomes https:/example.com)."),
        warnings);
  }

  @Test
  void defaultSyntaxLoadsWithoutWarnings() {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var warnings = captureWarnings();
    var loader = new PaperConfigLoader(plugin);
    loader.reload();
    assertEquals(List.of(), warnings);
  }

  @Test
  void braceArgumentRegexFailsNamingArgumentRegexAndTemplateSyntax() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    Files.writeString(
        tempDir.resolve("config.yml"), "Argument-Regex: \"{.*?}\"\n", StandardCharsets.UTF_8);

    var ex = assertThrows(IllegalArgumentException.class, () -> new PaperConfigLoader(plugin));
    assertTrue(ex.getMessage().contains("Argument-Regex '{.*?}'"), ex.getMessage());
    assertTrue(ex.getMessage().contains("Syntax.Template.Open/Close"), ex.getMessage());
  }

  @Test
  void braceArgumentRegexLoadsWhenTemplateSyntaxIsMovedOutOfTheWay() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    Files.writeString(
        tempDir.resolve("config.yml"),
        "Argument-Regex: \"{.*?}\"\nSyntax:\n  Template:\n    Open: \"[\"\n    Close: \"]\"\n",
        StandardCharsets.UTF_8);

    var loader = new PaperConfigLoader(plugin);
    assertEquals("{", loader.getConfig().parserConfig().opening());
    assertEquals("}", loader.getConfig().parserConfig().closing());
  }

  @Test
  void samplesAreSeededOnFirstCreationAndStayDeletedOnceRemoved() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin);
    assertTrue(loader.snapshot().validators().has("is"));
    assertTrue(loader.snapshot().validators().has("ss"));
    assertEquals(
        java.util.List.of(
            "bukkit.command.gamemode",
            "essentials.gamemode.survival",
            "essentials.gamemode.creative"),
        java.util.List.of(loader.getConfig().getPermissionAttachment("GAMEMODE")));
    assertTrue(
        Files.readString(tempDir.resolve("config.yml"))
            .contains("# Usage - /playerdelegate <player> GAMEMODE <command>"));

    Files.writeString(
        tempDir.resolve("config.yml"),
        "Permission-Attachment:\n  Permissions: {}\n",
        StandardCharsets.UTF_8);
    Files.writeString(
        tempDir.resolve("prompt-config.yml"),
        "Input-Validation:\n  Target:\n    Alias: is\n    Online-Player: true\n",
        StandardCharsets.UTF_8);
    loader.reload();
    loader.reload();

    assertEquals(0, loader.getConfig().getPermissionKeys().length);
    assertFalse(Files.readString(tempDir.resolve("config.yml")).contains("GAMEMODE"));
    var promptFile = Files.readString(tempDir.resolve("prompt-config.yml"));
    assertFalse(promptFile.contains("Integer-Sample"), promptFile);
    assertFalse(promptFile.contains("Alpha-Sample"), promptFile);
    assertFalse(loader.snapshot().validators().has("ss"));
    var validator = loader.snapshot().validators().bind("is", null, null);
    assertTrue(
        validator instanceof dev.cyr1en.promptpaper.validation.OnlinePlayerValidator,
        String.valueOf(validator));
  }

  @Test
  void onlinePlayerFlagAcceptsEveryYamlSpellingOfTrue() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin);
    Files.writeString(
        tempDir.resolve("prompt-config.yml"),
        "Input-Validation:\n"
            + "  Target:\n    Alias: target\n    Online-Player: yes\n"
            + "  Staff:\n    Alias: staff\n    Online-Player: on\n    Regex: '^[A-Za-z_]+$'\n"
            + "  Plain:\n    Alias: plain\n    Online-Player: no\n    Regex: '^x$'\n"
            + "  Quoted:\n    Alias: quoted\n    Online-Player: \"true\"\n",
        StandardCharsets.UTF_8);
    loader.reload();
    var validators = loader.snapshot().validators();

    // A validator whose only check is the flag must still resolve.
    assertTrue(validators.has("target"));
    assertTrue(
        validators.bind("target", null, null)
            instanceof dev.cyr1en.promptpaper.validation.OnlinePlayerValidator);
    // With a regex next to it, both checks apply.
    assertTrue(
        validators.bind("staff", null, null)
            instanceof dev.cyr1en.promptpaper.validation.CompoundedValidator);
    assertTrue(
        validators.bind("plain", null, null)
            instanceof dev.cyr1en.promptpaper.validation.RegexValidator);
    assertTrue(
        validators.bind("quoted", null, null)
            instanceof dev.cyr1en.promptpaper.validation.OnlinePlayerValidator);
  }

  @Test
  void duplicateValidatorAliasIsRejectedNamingBothSections() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin);
    var oldPromptConfig = loader.getPromptConfig();
    Files.writeString(
        tempDir.resolve("prompt-config.yml"),
        "Input-Validation:\n"
            + "  First:\n    Alias: is\n    Regex: '^\\d+'\n"
            + "  Second:\n    Alias: is\n    Online-Player: true\n",
        StandardCharsets.UTF_8);

    var ex = assertThrows(IllegalArgumentException.class, loader::reload);
    assertTrue(ex.getMessage().contains("'First'"), ex.getMessage());
    assertTrue(ex.getMessage().contains("'Second'"), ex.getMessage());
    assertSame(oldPromptConfig, loader.getPromptConfig());
  }

  @Test
  void dialogNumberCommentDoesNotDocumentAnUnreadInitialSetting() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    new PaperConfigLoader(plugin);
    var file = Files.readString(tempDir.resolve("prompt-config.yml"));
    assertFalse(file.contains("Initial is optional"), file);
    assertTrue(file.contains("unless the tag sets an initial"), file);
  }

  @Test
  void responseListenerPriorityCommentSaysItDoesNotApplyUnderCarbonChat() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    new PaperConfigLoader(plugin);
    var file = Files.readString(tempDir.resolve("prompt-config.yml"));
    assertFalse(file.contains("Change the priority of the response listener"), file);
    assertTrue(
        file.contains("# Priority of the built-in chat listener that reads prompt answers."), file);
    assertTrue(file.contains("# Not used when CarbonChat is hooked"), file);
    assertTrue(file.contains("# CarbonChat's earliest priority"), file);
  }

  @Test
  void signMaterialAcceptsTheSpellingsTheSignScreenResolves() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin);
    var file = tempDir.resolve("prompt-config.yml");
    for (var spelling : new String[] {"oak_sign", "minecraft:spruce_sign", "Birch_Sign"}) {
      Files.writeString(file, "SignUI:\n  Material: " + spelling + "\n", StandardCharsets.UTF_8);
      loader.reload();
      assertEquals(spelling, loader.getPromptConfig().signMaterial());
    }
  }

  @Test
  void signMaterialRejectsNamesThatAreNotSigns() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin);
    var file = tempDir.resolve("prompt-config.yml");
    for (var name : new String[] {"MISSING_SIGN", "DIAMOND", "LEGACY_SIGN"}) {
      Files.writeString(file, "SignUI:\n  Material: " + name + "\n", StandardCharsets.UTF_8);
      var ex = assertThrows(IllegalArgumentException.class, loader::reload, name);
      assertTrue(ex.getMessage().contains("SignUI.Material"), ex.getMessage());
    }
  }

  @Test
  void collidingConfiguredKeyReloadRejectsAndKeepsOldStateUntilUnregistered() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());

    var customRegistry =
        new CustomScreenRegistry(() -> true, Map::of, PromptConfig.RESERVED_SCREEN_KEYS, null);
    var resolver = new ScreenKeyResolver(customRegistry, Map.of());
    when(plugin.getScreenKeyResolver()).thenReturn(resolver);

    Plugin thirdParty = mock(Plugin.class);
    when(thirdParty.getName()).thenReturn("EcoPlugin");
    when(thirdParty.isEnabled()).thenReturn(true);
    customRegistry.registerScreen(thirdParty, "ecoitem", (player, ctx) -> null);

    var loader = new PaperConfigLoader(plugin);
    var initialConfig = loader.getConfig();
    var initialPromptConfig = loader.getPromptConfig();
    var initialI18n = loader.getI18n();

    // Write a prompt-config.yml that maps "ECOITEM" (uppercase testing case normalization)
    Files.writeString(
        tempDir.resolve("prompt-config.yml"),
        "screen-mappings:\n  ECOITEM: Anvil\n",
        StandardCharsets.UTF_8);

    IllegalStateException ex = assertThrows(IllegalStateException.class, loader::reload);
    assertTrue(ex.getMessage().contains("ecoitem"));
    assertTrue(ex.getMessage().contains("EcoPlugin"));

    // Old state must be preserved exactly
    assertSame(initialConfig, loader.getConfig());
    assertSame(initialPromptConfig, loader.getPromptConfig());
    assertSame(initialI18n, loader.getI18n());

    // After unregistering custom screen, reload succeeds
    customRegistry.unregisterScreens(thirdParty);

    loader.reload();
    assertNotSame(initialPromptConfig, loader.getPromptConfig());
    assertEquals(ScreenType.ANVIL, loader.getPromptConfig().getScreenMappings().get("ecoitem"));
  }

  @Test
  void invalidItemModelsAreWarnedOnEveryLoadAndNormalizedWithoutRewritingFile() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var warnings = captureWarnings();
    var loader = new PaperConfigLoader(plugin);
    assertEquals(List.of(), warnings);

    var file = tempDir.resolve("prompt-config.yml");
    replaceInFile(file, "Empty-Item-Model: ''", "Empty-Item-Model: MyPack:Empty");
    replaceInFile(file, "Skull-Item-Model: ''", "Skull-Item-Model: Bad:Head");
    var written = Files.readString(file);
    var modified = FileTime.fromMillis(1_000_000_000_000L);
    Files.setLastModifiedTime(file, modified);

    loader.reload();

    // Invalid YAML values normalize to "" in memory so rendering never spams warnings.
    assertEquals("", loader.getPromptConfig().skullItemModel());
    assertEquals("", loader.getPromptConfig().emptyItemModel());
    var expected =
        List.of(
            "prompt-config.yml: 'PlayerUI.Skull-Item-Model' has invalid item_model 'Bad:Head';"
                + " ignoring.",
            "prompt-config.yml: 'PlayerUI.Empty-Item-Model' has invalid item_model 'MyPack:Empty';"
                + " ignoring.");
    assertEquals(expected, warnings);
    assertEquals(written, Files.readString(file));
    assertEquals(modified, Files.getLastModifiedTime(file));

    // Warning repeats cleanly on subsequent reloads.
    warnings.clear();
    loader.reload();
    assertEquals(expected, warnings);
    assertEquals(written, Files.readString(file));
  }

  @Test
  void invalidSearchResultAndCancelItemModelsAreWarnedAndNormalized() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var warnings = captureWarnings();
    var loader = new PaperConfigLoader(plugin);
    assertEquals(List.of(), warnings);

    var file = tempDir.resolve("prompt-config.yml");
    Files.writeString(
        file,
        """
        PlayerUI:
          Search:
            ResultItem:
              ItemModel: Bad:SearchResult
            CancelItem:
              ItemModel: Bad:SearchCancel
        """,
        StandardCharsets.UTF_8);

    loader.reload();

    assertEquals("", loader.getPromptConfig().searchResultItemModel());
    assertEquals("", loader.getPromptConfig().searchCancelItemModel());
    assertEquals(
        List.of(
            "prompt-config.yml: 'PlayerUI.Search.ResultItem.ItemModel' has invalid item_model"
                + " 'Bad:SearchResult'; ignoring.",
            "prompt-config.yml: 'PlayerUI.Search.CancelItem.ItemModel' has invalid item_model"
                + " 'Bad:SearchCancel'; ignoring."),
        warnings);
  }

  @Test
  void dottedPermissionGroupAndValidatorKeysCanBeRead() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    Files.writeString(
        tempDir.resolve("config.yml"),
        """
        Permission-Attachment:
          Permissions:
            build.tools: [example.build]
        """);
    writeValidators("  project.words:\n    Alias: words\n    Regex: '[A-Za-z]+'\n");

    var loader = new PaperConfigLoader(plugin);

    var cfg = loader.getConfig();
    assertTrue(List.of(cfg.getPermissionKeys()).contains("build.tools"));
    org.junit.jupiter.api.Assertions.assertArrayEquals(
        new String[] {"example.build"}, cfg.getPermissionAttachment("build.tools"));
    var validators = loader.snapshot().validators();
    assertTrue(validators.has("words"));
    assertEquals(
        "[A-Za-z]+", ((RegexValidator) validators.bind("words", null, null)).regex().pattern());
  }

  private static final String RANGE =
      "  Range:\n    Alias: range\n    JS-Expression: '%prompt_input% >= 1 && %prompt_input% <= 64'\n";

  private void writeValidators(String sections) throws Exception {
    Files.writeString(tempDir.resolve("prompt-config.yml"), "Input-Validation:\n" + sections);
  }

  private boolean accepts(PaperConfigLoader loader, String alias, String answer) {
    return loader.snapshot().validators().bind(alias, null, plugin).validate(answer);
  }

  /** On Folia a reload runs beside answers, and a script can run for as long as its regex does. */
  @Test
  void aReloadStopsWaitingForABusyScriptEngineAndItsValidatorsStillAnswer() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var js = new JsRuntime();
    var loader = new PaperConfigLoader(plugin, js);
    var withoutScripts = loader.prepareReload();
    writeValidators(RANGE);
    var warnings = captureWarnings();
    var prepared = loader.prepareReload();
    var busy = new CountDownLatch(1);
    var free = new CountDownLatch(1);
    Runnable untilFree =
        () -> {
          busy.countDown();
          try {
            free.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        };
    var holder =
        Thread.ofPlatform()
            .daemon()
            .name("busy engine")
            .start(() -> js.whenFree(Duration.ofMinutes(1), untilFree));
    assertTrue(busy.await(1, TimeUnit.MINUTES));

    try {
      loader.compileValidators(withoutScripts);
      assertEquals(List.of(), warnings, "a reload without a JS validator waits for nothing");
      var compile =
          new FutureTask<>(
              () -> {
                long start = System.nanoTime();
                loader.compileValidators(prepared);
                return Duration.ofNanos(System.nanoTime() - start);
              });
      Thread.ofPlatform().daemon().name("reload").start(compile);
      var waited = compile.get(1, TimeUnit.MINUTES);
      assertEquals(1, free.getCount(), "the reload went on while the engine was busy");
      assertTrue(
          waited.compareTo(Duration.ofSeconds(1)) > 0
              && waited.compareTo(Duration.ofSeconds(10)) < 0,
          "the reload waits about two seconds, and it waited " + waited);
      assertEquals(1, warnings.size(), warnings::toString);
      assertTrue(warnings.getFirst().contains("compile on first use"), warnings::toString);
      loader.publishReload(prepared);
      // On a thread of its own, so an answer that waits for the engine fails this test in time.
      var answers =
          new FutureTask<>(() -> accepts(loader, "range", "64") && !accepts(loader, "range", "65"));
      Thread.ofPlatform().daemon().name("answer").start(answers);
      assertTrue(answers.get(30, TimeUnit.SECONDS), "answers are right while the engine is busy");
    } finally {
      free.countDown();
    }
    holder.join(TimeUnit.MINUTES.toMillis(1));
    assertTrue(accepts(loader, "range", "64"));
    assertFalse(accepts(loader, "range", "65"));
  }

  @Test
  void theStockConfigurationNeverAsksForTheScriptEngine() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    // This runtime reports absent as soon as anything asks it for the engine.
    var js = JsRuntime.withoutEngine();
    var loader = new PaperConfigLoader(plugin, js);
    loader.awaitValidators();
    loader.reload();
    assertTrue(accepts(loader, "is", "12"));
    assertFalse(accepts(loader, "is", "x"));
    assertFalse(js.absent());

    writeValidators(RANGE);
    var prepared = loader.prepareReload();
    assertFalse(js.absent(), "reading a reload compiles nothing");
    loader.compileValidators(prepared);
    assertTrue(js.absent(), "compiling a prepared reload has asked for its scripts");
  }

  @Test
  void aReloadCompilesItsScriptsAndRefusesANewJsValidatorWithoutAnEngine() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var js = JsRuntime.withoutEngine();
    var loader = new PaperConfigLoader(plugin, js);
    loader.awaitValidators();
    var liveBefore = loader.snapshot();
    writeValidators(RANGE);

    var refusal = assertThrows(IllegalStateException.class, loader::reload);

    assertTrue(js.absent(), "the reload has asked for its scripts");
    assertTrue(refusal.getMessage().contains("range"), refusal.getMessage());
    assertEquals(liveBefore, loader.snapshot(), "the live snapshot stays unchanged after refusal");
  }

  @Test
  void withoutAScriptEngineAJsValidatorLoadsAndRejectsEveryAnswer() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    writeValidators(RANGE + "  Letters:\n    Alias: letters\n    Regex: '[a-z]+'\n");
    var loader = new PaperConfigLoader(plugin, JsRuntime.withoutEngine());
    loader.awaitValidators();

    assertTrue(loader.snapshot().validators().has("range"));
    for (var answer : List.of("1", "64", "65", "x", "")) {
      assertFalse(accepts(loader, "range", answer), answer);
    }
    assertTrue(accepts(loader, "letters", "abc"));
  }

  @Test
  void aMissingScriptEngineIsWarnedOnceNamingTheAliasesThatNeedIt() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var warnings = captureWarnings();
    var stock = new PaperConfigLoader(plugin, JsRuntime.withoutEngine());
    stock.awaitValidators();
    assertEquals(List.of(), warnings);

    writeValidators(
        RANGE
            + "  Letters:\n    Alias: letters\n    Regex: '[a-z]+'\n"
            + "  Any:\n    Alias: any\n    JS-Expression: 'true'\n");
    var loader = new PaperConfigLoader(plugin, JsRuntime.withoutEngine());
    loader.awaitValidators();
    loader.reload();

    assertEquals(1, warnings.size(), warnings::toString);
    var warning = warnings.getFirst();
    assertTrue(warning.contains("reject every answer: any, range."), warning);
    assertTrue(warning.contains("created without an engine"), "it gives the cause: " + warning);

    warnings.clear();
    var withEngine = new PaperConfigLoader(plugin);
    withEngine.awaitValidators();
    assertEquals(List.of(), warnings);
  }

  @Test
  void aGenerationThatNeedsTheMissingScriptEngineIsRefusedWithOneLoggedReason() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin, JsRuntime.withoutEngine());
    writeValidators(RANGE);
    var warnings = captureWarnings();
    var prepared = loader.prepareReload();
    loader.compileValidators(prepared);

    var refusal =
        assertThrows(IllegalStateException.class, () -> loader.validateScriptEngine(prepared));

    assertTrue(refusal.getMessage().contains("range"), refusal.getMessage());
    assertTrue(refusal.getMessage().contains("Restart"), refusal.getMessage());
    assertEquals(1, warnings.size(), warnings::toString);
    assertTrue(warnings.getFirst().contains(refusal.getMessage()), warnings::toString);
  }

  /** An interrupted thread does not wait for the engine, and it still learns that it is missing. */
  @Test
  void anInterruptedReloadIsStillRefusedAFirstJsValidatorWithoutAnEngine() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    var loader = new PaperConfigLoader(plugin, JsRuntime.withoutEngine());
    writeValidators(RANGE);
    var prepared = loader.prepareReload();

    Thread.currentThread().interrupt();
    try {
      loader.compileValidators(prepared);
      assertThrows(IllegalStateException.class, () -> loader.validateScriptEngine(prepared));
    } finally {
      assertTrue(Thread.interrupted(), "the interrupt is kept for the caller");
    }
  }

  @Test
  void aJsValidatorAnswersBeforeAndAfterTheFirstCompileFinishes() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    writeValidators(RANGE);
    var loader = new PaperConfigLoader(plugin);
    assertTrue(accepts(loader, "range", "64"));
    assertFalse(accepts(loader, "range", "65"));

    loader.awaitValidators();
    assertTrue(accepts(loader, "range", "64"));
    assertFalse(accepts(loader, "range", "65"));
  }

  @Test
  void neitherTheFirstLoadNorAnAnswerWaitsForABusyScriptEngine() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    writeValidators(RANGE);
    var js = new JsRuntime();
    try (var threads = Executors.newSingleThreadExecutor();
        var slow = SlowFastPathCall.start(js)) {
      var loader = new PaperConfigLoader(plugin, js);
      var compiled = threads.submit(loader::awaitValidators);
      assertTrue(accepts(loader, "range", "64"));
      assertFalse(accepts(loader, "range", "65"));
      assertFalse(compiled.isDone(), "the first load still compiles");
      assertTrue(slow.isRunning());

      compiled.get(1, TimeUnit.MINUTES);
      assertTrue(accepts(loader, "range", "64"));
      assertFalse(accepts(loader, "range", "65"));
    }
  }

  @Test
  void whatAScriptStoresInItsEngineReachesNoOtherValidator() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    writeValidators(
        """
          Writer:
            Alias: a
            JS-Expression: "engine.put('seen', '%prompt_input%'); true"
          Reader:
            Alias: b
            JS-Expression: "engine.get('seen') == null"
        """);
    var loader = new PaperConfigLoader(plugin);
    assertTrue(accepts(loader, "b", "x"));
    assertTrue(accepts(loader, "a", "x"));
    assertTrue(accepts(loader, "b", "x"));
    loader.reload();
    assertTrue(accepts(loader, "b", "x"));
  }

  @Test
  void aValidatorThatCannotBeUsedIsWarnedAboutOnEveryLoad() throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    writeValidators(
        "  Broken:\n    Alias: broken\n    Regex: 'a'\n    Err-Message: [two, lines]\n");
    var warnings = captureWarnings();
    var loader = new PaperConfigLoader(plugin);
    assertEquals(1, warnings.size(), warnings::toString);
    assertTrue(warnings.getFirst().contains("'broken'"), warnings::toString);
    loader.reload();
    assertEquals(2, warnings.size(), warnings::toString);
  }

  /** The key was free before the server picker, so a file that has it must not stop the plugin. */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"srv", "Srv", "SRV"})
  void anOldMappingForTheServerPickersKeyIsSkippedWithAWarningOnEveryLoad(String key)
      throws Exception {
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
    Files.writeString(
        tempDir.resolve("prompt-config.yml"),
        "screen-mappings:\n  " + key + ": PLAYER\n  who: PLAYER\n",
        StandardCharsets.UTF_8);
    var warnings = captureWarnings();
    var loader = new PaperConfigLoader(plugin);

    var mappings = loader.getPromptConfig().getScreenMappings();
    assertEquals(ScreenType.SERVER, mappings.get("srv"));
    assertEquals(ScreenType.PLAYER, mappings.get("who"));
    assertEquals(1, warnings.size(), warnings::toString);
    assertTrue(warnings.getFirst().contains("'" + key + "'"), warnings::toString);
    assertTrue(warnings.getFirst().contains("Rename"), warnings::toString);

    loader.reload();
    assertEquals(2, warnings.size(), warnings::toString);
  }
}

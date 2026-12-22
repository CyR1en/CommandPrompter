package dev.cyr1en.promptcore.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptcore.config.annotations.field.ConfigNode;
import dev.cyr1en.promptcore.config.annotations.field.IntegerConstraint;
import dev.cyr1en.promptcore.config.annotations.field.Match;
import dev.cyr1en.promptcore.config.annotations.field.NodeComment;
import dev.cyr1en.promptcore.config.annotations.field.NodeDefault;
import dev.cyr1en.promptcore.config.annotations.field.NodeName;
import dev.cyr1en.promptcore.config.annotations.type.ConfigHeader;
import dev.cyr1en.promptcore.config.annotations.type.ConfigPath;
import dev.cyr1en.promptcore.config.annotations.type.Configuration;
import dev.cyr1en.promptcore.config.annotations.type.SectionComment;
import dev.cyr1en.promptcore.config.annotations.type.SectionComments;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordConfigLoaderTest {

  @Configuration
  @ConfigPath("config")
  @ConfigHeader({"Sample", "Configuration"})
  @SectionComments({
    @SectionComment(
        path = "DialogUI",
        comments = {"Dialog screen settings"})
  })
  record SampleConfig(
      YamlDocument rawConfig,
      @ConfigNode @NodeName("Prompt-Timeout") @NodeDefault("300") @NodeComment("Seconds to wait")
          int promptTimeout,
      @ConfigNode @NodeName("Prompt-Message") @NodeDefault("Hello") String promptMessage,
      @ConfigNode @NodeName("Ignored-Commands") @NodeDefault("help, list")
          List<String> ignoredCommands,
      @ConfigNode
          @NodeName("DialogUI.Confirm-Button.Label")
          @NodeDefault("<green>Confirm</green>")
          @NodeComment("Confirm button text")
          String confirmLabel,
      @ConfigNode @NodeName("DialogUI.Cancel-Button.Label") @NodeDefault("<red>Cancel</red>")
          String cancelLabel) {}

  @Configuration
  @ConfigPath("limits.yml")
  record LimitsConfig(
      YamlDocument rawConfig,
      @ConfigNode
          @NodeName("Prompt-Timeout")
          @NodeDefault("300")
          @IntegerConstraint(min = 0, max = 3600)
          int promptTimeout,
      @ConfigNode
          @NodeName("Slots.Confirm")
          @NodeDefault("11")
          @IntegerConstraint(min = 0, max = 26)
          int confirmSlot) {}

  @TempDir Path tempDir;

  private SampleConfig load() {
    return new RecordConfigLoader(tempDir.toFile())
        .getConfig(SampleConfig.class, Function.identity());
  }

  private Path configFile() {
    return tempDir.resolve("config.yml");
  }

  @Test
  void aNewFileIsGeneratedWithTheHeaderAndComments() throws Exception {
    var config = load();

    String written = Files.readString(configFile(), StandardCharsets.UTF_8);
    assertEquals(300, config.promptTimeout());
    assertTrue(written.startsWith("# Sample\n# Configuration\n"), written);
    assertTrue(written.contains("# Seconds to wait\nPrompt-Timeout: 300"), written);
    assertTrue(written.contains("# Confirm button text\n"), written);
    assertEquals(List.of("help", "list"), load().ignoredCommands());
  }

  @Test
  void aCompleteFileIsNotRewritten() throws Exception {
    String original =
        """
        # deploy-note: keep this
        Prompt-Timeout: 15 # keep short on this server
        Prompt-Message: Hi
        Ignored-Commands: [help]
        Unrecognized:
          label: "雪" # chosen by the builders
        DialogUI:
          Confirm-Button:
            Label: Yes please
          Cancel-Button:
            Label: No thanks
        """;
    Files.writeString(configFile(), original, StandardCharsets.UTF_8);
    var modified = FileTime.fromMillis(1_000_000_000_000L);
    Files.setLastModifiedTime(configFile(), modified);

    var config = load();

    assertEquals(15, config.promptTimeout());
    assertEquals(original, Files.readString(configFile(), StandardCharsets.UTF_8));
    assertEquals(modified, Files.getLastModifiedTime(configFile()));
  }

  @Test
  void addingDefaultsKeepsTheAdminsCommentsAndSpelling() throws Exception {
    Files.writeString(
        configFile(),
        """
        # deploy-note: preserve this near the custom settings

        Unrecognized:
          label: "雪" # label chosen by the builders
          'example.key': retained
        Prompt-Timeout: 15 # keep short on this server
        # greeting shown in the anvil
        Prompt-Message: yes
        DialogUI:
          # admin note on confirm
          Confirm-Button:
            Label: Go
        # trailing admin note
        """,
        StandardCharsets.UTF_8);

    var config = load();

    String written = Files.readString(configFile(), StandardCharsets.UTF_8);
    for (String kept :
        List.of(
            "# deploy-note: preserve this near the custom settings",
            "label: \"雪\" # label chosen by the builders",
            "Prompt-Timeout: 15 # keep short on this server",
            "# greeting shown in the anvil\nPrompt-Message: yes\n",
            "  # admin note on confirm\n  Confirm-Button:",
            "# trailing admin note")) {
      assertTrue(written.contains(kept), () -> "missing <" + kept + "> in:\n" + written);
    }
    // The admin's own text is not given a second header or annotation comments.
    assertFalse(written.contains("# Sample"), written);
    assertFalse(written.contains("# Seconds to wait"), written);
    assertFalse(written.contains("# Dialog screen settings"), written);
    assertEquals("yes", config.promptMessage());
    assertEquals("<red>Cancel</red>", config.cancelLabel());

    var reloaded = load();
    assertEquals("yes", reloaded.promptMessage());
    assertEquals(15, reloaded.promptTimeout());
    assertEquals("Go", reloaded.confirmLabel());
    assertEquals("<red>Cancel</red>", reloaded.cancelLabel());
    assertEquals(List.of("help", "list"), reloaded.ignoredCommands());
    assertEquals(written, Files.readString(configFile(), StandardCharsets.UTF_8));
  }

  @Test
  void newSectionsInAnExistingFileGetTheirAnnotationComments() throws Exception {
    Files.writeString(configFile(), "# mine\nPrompt-Message: Hi\n", StandardCharsets.UTF_8);

    load();

    String written = Files.readString(configFile(), StandardCharsets.UTF_8);
    assertTrue(written.startsWith("# mine\nPrompt-Message: Hi\n"), written);
    assertTrue(written.contains("\n\n# Seconds to wait\nPrompt-Timeout: 300\n"), written);
    assertTrue(written.contains("\n\n# Dialog screen settings\nDialogUI:\n"), written);
    assertTrue(written.contains("    # Confirm button text\n    Label:"), written);
  }

  @Test
  void defaultsUnderASharedAnchorStayAtTheirOwnPaths() throws Exception {
    Files.writeString(
        configFile(),
        """
        Common-Button: &button
          Tooltip: Builds team confirmation # shared tooltip
        DialogUI:
          Confirm-Button: *button
          Cancel-Button: *button
        """,
        StandardCharsets.UTF_8);

    var config = load();

    assertEquals("<green>Confirm</green>", config.confirmLabel());
    assertEquals("<red>Cancel</red>", config.cancelLabel());
    String written = Files.readString(configFile(), StandardCharsets.UTF_8);
    var reloaded = load();
    assertEquals("<green>Confirm</green>", reloaded.confirmLabel());
    assertEquals("<red>Cancel</red>", reloaded.cancelLabel());
    var raw = reloaded.rawConfig();
    assertEquals(null, raw.get("Common-Button.Label"), written);
    assertEquals("Builds team confirmation", raw.getString("DialogUI.Cancel-Button.Tooltip"));
    assertTrue(written.contains("# shared tooltip"), written);
  }

  @Test
  void plainStringListEntriesAreReadAsWritten() throws Exception {
    Files.writeString(configFile(), "Ignored-Commands: [no, '7', 007]\n", StandardCharsets.UTF_8);

    assertEquals(List.of("no", "7", "007"), load().ignoredCommands());
  }

  @Test
  void aClampedIntegerIsWarnedOnEveryLoadWithoutRewritingTheFile() throws Exception {
    Path file = tempDir.resolve("limits.yml");
    String original = "Prompt-Timeout: 99999 # too long\nSlots:\n  Confirm: -4\n";
    Files.writeString(file, original, StandardCharsets.UTF_8);
    var modified = FileTime.fromMillis(1_000_000_000_000L);
    Files.setLastModifiedTime(file, modified);
    var warnings = new ArrayList<String>();
    var loader = new RecordConfigLoader(tempDir.toFile(), warnings::add);

    var config = loader.getConfig(LimitsConfig.class, Function.identity());

    assertEquals(3600, config.promptTimeout());
    assertEquals(0, config.confirmSlot());
    assertEquals(
        List.of(
            "limits.yml: 'Prompt-Timeout' is 99999, outside the allowed range 0 to 3600; using"
                + " 3600.",
            "limits.yml: 'Slots.Confirm' is -4, outside the allowed range 0 to 26; using 0."),
        warnings);
    assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));
    assertEquals(modified, Files.getLastModifiedTime(file));
    assertEquals(2, RecordConfigLoader.clampedValues(config.rawConfig(), LimitsConfig.class));

    loader.getConfig(LimitsConfig.class, Function.identity());
    assertEquals(4, warnings.size(), warnings::toString);
    assertEquals(warnings.subList(0, 2), warnings.subList(2, 4));
    assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));
  }

  @Test
  void inRangeAndDefaultedIntegersAreNotWarned() throws Exception {
    Files.writeString(
        tempDir.resolve("limits.yml"), "Prompt-Timeout: 3600\n", StandardCharsets.UTF_8);
    var warnings = new ArrayList<String>();

    var config =
        new RecordConfigLoader(tempDir.toFile(), warnings::add)
            .getConfig(LimitsConfig.class, Function.identity());

    assertEquals(3600, config.promptTimeout());
    assertEquals(11, config.confirmSlot());
    assertEquals(List.of(), warnings);
    assertEquals(0, RecordConfigLoader.clampedValues(config.rawConfig(), LimitsConfig.class));
  }

  @Configuration
  @ConfigPath("sections.yml")
  record SectionsConfig(
      List<String> sections, @ConfigNode @NodeName("Size") @NodeDefault("9") int size) {}

  @Test
  void theFirstComponentIsBuiltFromTheDocumentWithItsDefaults() throws Exception {
    Files.writeString(tempDir.resolve("sections.yml"), "Names: [a, b]\n", StandardCharsets.UTF_8);

    var config =
        new RecordConfigLoader(tempDir.toFile())
            .getConfig(
                SectionsConfig.class,
                document -> List.of(document.getString("Size"), document.getList("Names") + ""));

    assertEquals(List.of("9", "[a, b]"), config.sections());
    assertEquals(9, config.size());
  }

  @Test
  void aFileWhoseSectionsAreRejectedIsNotGivenItsDefaults() throws Exception {
    Path file = tempDir.resolve("sections.yml");
    Files.writeString(file, "Names: 5\n", StandardCharsets.UTF_8);
    var loader = new RecordConfigLoader(tempDir.toFile());

    assertThrows(
        ConfigurationException.class,
        () -> loader.getConfig(SectionsConfig.class, document -> document.getList("Names")));

    assertEquals("Names: 5\n", Files.readString(file, StandardCharsets.UTF_8));
  }

  @Test
  void getConfigThrowsOnNonAnnotatedClass() {
    var loader = new RecordConfigLoader(tempDir.toFile());
    assertThrows(
        IllegalArgumentException.class, () -> loader.getConfig(String.class, Function.identity()));
  }

  @Configuration
  @ConfigPath("typed.yml")
  record TypedConfig(
      YamlDocument rawConfig,
      @ConfigNode @NodeName("Flag") @NodeDefault("true") boolean flag,
      @ConfigNode @NodeName("Scale") @NodeDefault("1.5") float scale,
      @ConfigNode @NodeName("Ratio") @NodeDefault("2.25") double ratio,
      @ConfigNode @NodeName("Patterned") @NodeDefault("abc") @Match(regex = "^[a-z]+$")
          String patterned,
      @ConfigNode @NodeName("Items") @NodeDefault("one, two") List<String> items) {}

  @Configuration
  @ConfigPath("bad-regex.yml")
  record BadRegexConfig(
      YamlDocument rawConfig,
      @ConfigNode @NodeName("Broken") @NodeDefault("x") @Match(regex = "[unclosed")
          String broken) {}

  @Test
  void typedHandlersAndMatchAnnotationLoadAndValidateValues() throws Exception {
    var loader = new RecordConfigLoader(tempDir.toFile());
    var defaults = loader.getConfig(TypedConfig.class, Function.identity());
    assertTrue(defaults.flag());
    assertEquals(1.5f, defaults.scale());
    assertEquals(2.25, defaults.ratio());
    assertEquals("abc", defaults.patterned());
    assertEquals(List.of("one", "two"), defaults.items());

    Path file = tempDir.resolve("typed.yml");

    // @Match violation throws IllegalArgumentException
    Files.writeString(file, "Patterned: 12345\n", StandardCharsets.UTF_8);
    assertThrows(
        IllegalArgumentException.class,
        () -> loader.getConfig(TypedConfig.class, Function.identity()));

    // Invalid @Match regex throws ConfigurationException
    assertThrows(
        ConfigurationException.class,
        () -> loader.getConfig(BadRegexConfig.class, Function.identity()));

    // Float overflow (> Float.MAX_VALUE) throws ConfigurationException
    Files.writeString(file, "Scale: 1.0e308\nPatterned: ok\n", StandardCharsets.UTF_8);
    assertThrows(
        ConfigurationException.class,
        () -> loader.getConfig(TypedConfig.class, Function.identity()));

    // Invalid boolean value throws ConfigurationException
    Files.writeString(file, "Flag: not_a_bool\nPatterned: ok\n", StandardCharsets.UTF_8);
    assertThrows(
        ConfigurationException.class,
        () -> loader.getConfig(TypedConfig.class, Function.identity()));

    // Invalid double value throws ConfigurationException
    Files.writeString(file, "Ratio: not_a_number\nPatterned: ok\n", StandardCharsets.UTF_8);
    assertThrows(
        ConfigurationException.class,
        () -> loader.getConfig(TypedConfig.class, Function.identity()));

    // ListHandler rejects null elements and nested structures
    Files.writeString(file, "Items:\n  - valid\n  - null\nPatterned: ok\n", StandardCharsets.UTF_8);
    assertThrows(
        ConfigurationException.class,
        () -> loader.getConfig(TypedConfig.class, Function.identity()));
    Files.writeString(file, "Items:\n  - [nested]\nPatterned: ok\n", StandardCharsets.UTF_8);
    assertThrows(
        ConfigurationException.class,
        () -> loader.getConfig(TypedConfig.class, Function.identity()));
  }
}

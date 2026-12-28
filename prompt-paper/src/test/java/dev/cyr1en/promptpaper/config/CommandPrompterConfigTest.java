package dev.cyr1en.promptpaper.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.config.RecordConfigLoader;
import dev.cyr1en.promptcore.config.YamlDocument;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class CommandPrompterConfigTest {

  private static ConfigBuilder config() {
    return new ConfigBuilder();
  }

  @Test
  void getPermissionAttachmentReturnsConfiguredKeys() {
    var rawConfig = mock(YamlDocument.class);
    when(rawConfig.getKeys("Permission-Attachment.Permissions")).thenReturn(Set.of("GAMEMODE"));
    org.mockito.Mockito.doReturn(List.of("bukkit.command.gamemode", "essentials.gamemode.survival"))
        .when(rawConfig)
        .getList("Permission-Attachment.Permissions.GAMEMODE");

    var cfg = config().document(rawConfig).build();

    assertArrayEquals(
        new String[] {"bukkit.command.gamemode", "essentials.gamemode.survival"},
        cfg.getPermissionAttachment("GAMEMODE"));
  }

  @Test
  void getPermissionKeysHandlesPresentEmptyAndNullSections() {
    var populated = mock(YamlDocument.class);
    when(populated.getKeys("Permission-Attachment.Permissions"))
        .thenReturn(Set.of("GAMEMODE", "FLY"));
    var keys = Arrays.asList(config().document(populated).build().getPermissionKeys());
    assertEquals(2, keys.size());
    assertTrue(keys.containsAll(List.of("GAMEMODE", "FLY")));
    assertFalse(keys.contains("NONE"));

    var empty = mock(YamlDocument.class);
    when(empty.getKeys("Permission-Attachment.Permissions")).thenReturn(Set.of());
    assertArrayEquals(new String[0], config().document(empty).build().getPermissionKeys());

    var missing = mock(YamlDocument.class);
    when(missing.getKeys("Permission-Attachment.Permissions")).thenReturn(null);
    assertArrayEquals(new String[0], config().document(missing).build().getPermissionKeys());
  }

  @Test
  void defaultSyntaxBuildsExpectedParserConfigAndTemplateSyntax() {
    var cfg = config().build();

    assertEquals("<", cfg.parserConfig().opening());
    assertEquals(">", cfg.parserConfig().closing());
    assertEquals("{", cfg.templateSyntax().open());
    assertEquals("}", cfg.templateSyntax().close());
    assertEquals(":", cfg.templateSyntax().transformSeparator());
    assertEquals("\\", cfg.templateSyntax().escape());
    assertFalse(cfg.isUsingDeprecatedArgumentRegex());
    assertFalse(cfg.hasArgumentRegexDisagreement());
  }

  @Test
  void legacyArgumentRegexDerivesPromptDelimitersWhenSyntaxPromptIsDefault() {
    var cfg = config().argumentRegex("[.*?]").build();

    assertEquals("[", cfg.parserConfig().opening());
    assertEquals("]", cfg.parserConfig().closing());
    assertTrue(cfg.isUsingDeprecatedArgumentRegex());
    assertFalse(cfg.hasArgumentRegexDisagreement());
  }

  @Test
  void explicitSyntaxPromptWinsAndReportsDisagreementWhenArgumentRegexDiffers() {
    var cfg = config().argumentRegex("[.*?]").promptDelimiters("(", ")").build();

    assertEquals("(", cfg.parserConfig().opening());
    assertEquals(")", cfg.parserConfig().closing());
    assertFalse(cfg.isUsingDeprecatedArgumentRegex());
    assertTrue(cfg.hasArgumentRegexDisagreement());
  }

  @Test
  void theNetworkIsOnUnlessTheFileSaysOtherwise(@TempDir Path folder) throws Exception {
    var loader = new RecordConfigLoader(folder.toFile());
    var defaults =
        loader.getConfig(CommandPrompterConfig.class, CommandPrompterConfig.Sections::read);
    assertTrue(defaults.networkEnabled());
    assertEquals(10, defaults.networkFollowDelay());
    var written = Files.readString(folder.resolve("config.yml"));
    assertTrue(written.contains("Network:"), written);

    Files.writeString(
        folder.resolve("config.yml"), "Network: {Enabled: false, Follow-Delay: 9000}");
    var changed =
        loader.getConfig(CommandPrompterConfig.class, CommandPrompterConfig.Sections::read);
    assertFalse(changed.networkEnabled());
    assertEquals(100, changed.networkFollowDelay());
  }

  static Stream<Arguments> invalidSyntaxCases() {
    return Stream.of(
        Arguments.of("{", "}", "{", "}"),
        Arguments.of("{{", "}}", "{", "}"),
        Arguments.of("< ", ">", "{", "}"),
        Arguments.of("\"", ">", "{", "}"),
        Arguments.of("\u0000", ">", "{", "}"),
        Arguments.of("", ">", "{", "}"));
  }

  @ParameterizedTest
  @MethodSource("invalidSyntaxCases")
  void crossSyntaxValidationRejectsOverlapAndInvalidTokens(
      String promptOpen, String promptClose, String templateOpen, String templateClose) {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            config()
                .promptDelimiters(promptOpen, promptClose)
                .templateDelimiters(templateOpen, templateClose)
                .build());
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 256, 1024})
  void maxAnswerLengthAcceptsValidBounds(int valid) {
    assertEquals(valid, config().maxAnswerLength(valid).build().maxAnswerLength());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -5, 1025})
  void maxAnswerLengthRejectsOutOfBoundsValues(int invalid) {
    assertThrows(IllegalArgumentException.class, () -> config().maxAnswerLength(invalid).build());
  }

  private static final class ConfigBuilder {
    private YamlDocument document = mock(YamlDocument.class);
    private int maxAnswerLength = 256;
    private String argumentRegex = "<.*?>";
    private String promptOpen = "<";
    private String promptClose = ">";
    private String templateOpen = "{";
    private String templateClose = "}";

    ConfigBuilder document(YamlDocument document) {
      this.document = document;
      return this;
    }

    ConfigBuilder maxAnswerLength(int maxAnswerLength) {
      this.maxAnswerLength = maxAnswerLength;
      return this;
    }

    ConfigBuilder argumentRegex(String argumentRegex) {
      this.argumentRegex = argumentRegex;
      return this;
    }

    ConfigBuilder promptDelimiters(String open, String close) {
      this.promptOpen = open;
      this.promptClose = close;
      return this;
    }

    ConfigBuilder templateDelimiters(String open, String close) {
      this.templateOpen = open;
      this.templateClose = close;
      return this;
    }

    CommandPrompterConfig build() {
      return new CommandPrompterConfig(
          CommandPrompterConfig.Sections.read(document),
          "[Prompter] ",
          300,
          "cancel",
          maxAnswerLength,
          false,
          false,
          true,
          true,
          true,
          argumentRegex,
          promptOpen,
          promptClose,
          templateOpen,
          templateClose,
          ":",
          "\\",
          true,
          List.of(),
          List.of(),
          true,
          1,
          "en_US",
          false,
          true,
          10);
    }
  }
}

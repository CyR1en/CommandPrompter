package dev.cyr1en.promptpaper.config;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.config.ConfigurationException;
import dev.cyr1en.promptcore.config.YamlDocument;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What the sections with admin-chosen keys give for the files an admin can write. */
class ConfigSectionsTest {

  private CommandPrompter plugin;
  @TempDir Path tempDir;

  @BeforeEach
  void setUpPlugin() {
    plugin = mock(CommandPrompter.class);
    when(plugin.getLogger()).thenReturn(Logger.getLogger("CommandPrompterPaper"));
    when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
  }

  private void write(String config, String promptConfig) throws Exception {
    Files.writeString(tempDir.resolve("config.yml"), config);
    Files.writeString(tempDir.resolve("prompt-config.yml"), promptConfig);
  }

  private PaperConfigLoader load(String config, String promptConfig) throws Exception {
    write(config, promptConfig);
    return new PaperConfigLoader(plugin);
  }

  private static void assertUnreadable(String path, String expected, Executable lookup) {
    // Every use reports the mistake, not only the first one.
    for (int use = 0; use < 2; use++) {
      var error = assertThrows(ConfigurationException.class, lookup);
      assertTrue(
          error.getMessage().contains("path '" + path + "'")
              && error.getMessage().contains("expected " + expected),
          error::getMessage);
    }
  }

  static Stream<Arguments> filesWithMistakes() {
    var sameAlias = "Input-Validation: {A: {Alias: a, Regex: b}, B: {Alias: a, Regex: '%s'}}\n";
    return Stream.of(
        Arguments.of(
            "config.yml",
            "Prompt-Timeout-Warnings: [0]\nArgument-Regex: '{.*?}'\n",
            IllegalArgumentException.class,
            "Prompt-Timeout-Warnings must contain whole seconds from 1 to 3600"),
        Arguments.of(
            "prompt-config.yml",
            "PlayerUI: {Size: 20}\nInput-Validation: {A: {Alias: a, Regex: '['}}\n",
            IllegalArgumentException.class,
            "PlayerUI.Size must be one of 18, 27, 36, 45, or 54; got 20"),
        Arguments.of(
            "prompt-config.yml",
            "SignUI: {Material: STONE}\nscreen-mappings: 5\n",
            IllegalArgumentException.class,
            "SignUI.Material must name a sign material such as OAK_SIGN; got: STONE"),
        Arguments.of(
            "prompt-config.yml",
            sameAlias.formatted("[") + "screen-mappings: {shop: NOPE}\n",
            IllegalArgumentException.class,
            "Invalid configured validator regex at 'Input-Validation.B.Regex': ["),
        Arguments.of(
            "prompt-config.yml",
            sameAlias.formatted("c") + "screen-mappings: {shop: NOPE}\n",
            IllegalArgumentException.class,
            "Input-Validation sections 'A' and 'B' both use the alias 'a'; each alias must be"
                + " defined once"),
        Arguments.of(
            "prompt-config.yml",
            "screen-mappings: {shop: NOPE, ' Confirm ': CHAT}\n",
            IllegalArgumentException.class,
            "Invalid ScreenType 'NOPE' for screen mapping key 'shop'"),
        Arguments.of(
            "prompt-config.yml",
            "screen-mappings: {' Confirm ': CHAT, shop: NOPE}\n",
            IllegalArgumentException.class,
            "Cannot override reserved screen mapping key: ' Confirm '"),
        Arguments.of(
            "prompt-config.yml",
            "screen-mappings: {shop: }\n",
            IllegalArgumentException.class,
            "Screen mapping for key 'shop' must specify a valid ScreenType"),
        Arguments.of(
            "prompt-config.yml",
            "screen-mappings: {shop: ' '}\n",
            IllegalArgumentException.class,
            "Screen mapping for key 'shop' must specify a valid ScreenType"));
  }

  @ParameterizedTest
  @MethodSource("filesWithMistakes")
  void theFirstFailedCheckRejectsTheFileAndLeavesItUnchanged(
      String file, String text, Class<?> type, String message) throws Exception {
    write("", "");
    Files.writeString(tempDir.resolve(file), text);

    var error = assertThrows(RuntimeException.class, () -> new PaperConfigLoader(plugin));

    assertEquals(message, error.getMessage());
    assertSame(type, error.getClass());
    assertEquals(text, Files.readString(tempDir.resolve(file)));
  }

  @Test
  void aSectionOfTheWrongKindRejectsTheFileWhenItIsCheckedAtLoad() throws Exception {
    for (var section : List.of("Input-Validation", "screen-mappings")) {
      write("", section + ": 5\n");
      assertUnreadable(section, "a YAML mapping", () -> new PaperConfigLoader(plugin));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "screen-mappings:\n", "screen-mappings: {}\n"})
  void withoutScreenMappingsOnlyTheBuiltInKeysAreMapped(String promptConfig) throws Exception {
    var mappings = load("", promptConfig).getPromptConfig().getScreenMappings();

    assertEquals(PromptConfig.RESERVED_SCREEN_KEYS, mappings.keySet());
    assertEquals(ScreenType.CHAT, mappings.get(""));
  }

  @Test
  void screenMappingsIgnoreCaseAndOuterSpacesAndTheLastEntryOfAKeyWins() throws Exception {
    var mappings =
        load("", "screen-mappings: {' Shop ': anvil, SHOP: ' Sign ', a.b: dialog}\n")
            .getPromptConfig()
            .getScreenMappings();

    assertEquals(ScreenType.SIGN, mappings.get("shop"));
    assertEquals(ScreenType.DIALOG, mappings.get("a.b"));
    assertNull(mappings.get("SHOP"));
    assertEquals(PromptConfig.RESERVED_SCREEN_KEYS.size() + 2, mappings.size());
  }

  @Test
  void aFilterFormatIsReadAsWrittenAndAnUnusableOneFailsOnlyItsOwnFilter() throws Exception {
    var config =
        load(
                "",
                """
                PlayerUI:
                  Filter-Format:
                    World: '&a%s'
                    Number: 007
                    Blank: ''
                    Unset:
                    a.b: '%s!'
                    Listed: [one, two]
                """)
            .getPromptConfig();

    assertEquals("&a%s", config.getFilterFormat("World"));
    assertEquals("007", config.getFilterFormat("Number"));
    assertEquals("", config.getFilterFormat("Blank"));
    assertEquals("%s", config.getFilterFormat("Unset"));
    assertEquals("%s!", config.getFilterFormat("a.b"));
    assertEquals("%s", config.getFilterFormat("Unknown"));
    assertEquals("%s", config.getFilterFormat("world"));
    assertEquals(config.radialFilterFormat(), config.getFilterFormat("Radial"));
    assertUnreadable(
        "PlayerUI.Filter-Format.Listed",
        "a scalar string-compatible value",
        () -> config.getFilterFormat("Listed"));
  }

  @Test
  void anUnusablePermissionGroupFailsOnlyWhenItIsUsed() throws Exception {
    var config =
        load(
                """
                Permission-Attachment:
                  Permissions:
                    GAMEMODE: [example.mode, 5, yes]
                    Empty: []
                    Unset:
                    Scalar: example.fly
                    Hole: [example.fly, ~]
                """,
                "")
            .getConfig();

    assertEquals(
        List.of("GAMEMODE", "Empty", "Unset", "Scalar", "Hole"),
        List.of(config.getPermissionKeys()));
    assertArrayEquals(
        new String[] {"example.mode", "5", "true"}, config.getPermissionAttachment("GAMEMODE"));
    for (var none : List.of("Empty", "Unset", "Unknown", "gamemode")) {
      assertArrayEquals(new String[0], config.getPermissionAttachment(none), none);
    }
    assertUnreadable(
        "Permission-Attachment.Permissions.Scalar",
        "a YAML list",
        () -> config.getPermissionAttachment("Scalar"));
    assertUnreadable(
        "Permission-Attachment.Permissions.Hole",
        "a list without null elements",
        () -> config.getPermissionAttachment("Hole"));
  }

  @Test
  void entriesThatContainThemselvesDoNotStopTheLoad() throws Exception {
    var loader =
        load(
            "Permission-Attachment: {Permissions: {Loop: &loop [[*loop]], Fly: [a.fly]}}\n",
            "PlayerUI: {Filter-Format: {Loop: &loop [[*loop]], World: '&a%s'}}\n");

    assertArrayEquals(new String[] {"a.fly"}, loader.getConfig().getPermissionAttachment("Fly"));
    assertEquals("&a%s", loader.getPromptConfig().getFilterFormat("World"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "Permission-Attachment:\n  Permissions:\n",
        "Permission-Attachment:\n  Permissions: {}\n"
      })
  void withoutPermissionGroupsThereAreNoKeysAndNoPermissions(String text) throws Exception {
    var config = load(text, "").getConfig();

    assertArrayEquals(new String[0], config.getPermissionKeys());
    assertArrayEquals(new String[0], config.getPermissionAttachment("GAMEMODE"));
  }

  @Test
  void permissionGroupsWrittenAsAListLoadAndFailWhenTheyAreUsed() throws Exception {
    var config = load("Permission-Attachment:\n  Permissions: [example.fly]\n", "").getConfig();

    var path = "Permission-Attachment.Permissions";
    assertUnreadable(path, "a YAML mapping", config::getPermissionKeys);
    assertUnreadable(path, "a YAML mapping", () -> config.getPermissionAttachment("GAMEMODE"));
  }

  @Test
  void permissionGroupsAreNotReadFromTheFileAgain() {
    var document = mock(YamlDocument.class);
    when(document.getKeys("Permission-Attachment.Permissions")).thenReturn(Set.of("Fly"));
    doReturn(List.of("a.fly")).when(document).getList("Permission-Attachment.Permissions.Fly");
    var sections = CommandPrompterConfig.Sections.read(document);
    clearInvocations(document);

    assertEquals(Set.of("Fly"), sections.permissionGroups().keys());
    assertEquals(List.of("a.fly"), sections.permissionGroups().get("Fly"));
    verifyNoInteractions(document);
  }

  @Test
  void filterFormatsAreNotReadFromTheFileAgain() {
    var document = mock(YamlDocument.class);
    when(document.getKeys("PlayerUI.Filter-Format")).thenReturn(Set.of("World"));
    when(document.getString("PlayerUI.Filter-Format.World")).thenReturn("&a%s");
    var sections = PromptConfig.Sections.read(document, new JsRuntime(), warning -> {});
    clearInvocations(document);

    assertEquals("&a%s", sections.filterFormats().get("World"));
    verifyNoInteractions(document);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "screen-mappings: {shop: &l [[*l]]}",
        "Input-Validation: {A: {Alias: &l [[*l]]}}",
        "SignUI: {Material: &l [[*l]]}"
      })
  void aValueThatContainsItselfIsAConfigurationMistake(String promptConfig) throws Exception {
    write("", promptConfig + "\n");

    var error = assertThrows(ConfigurationException.class, () -> new PaperConfigLoader(plugin));

    assertTrue(error.getMessage().contains("an alias that contains itself"), error::getMessage);
  }

  @Test
  void callersCannotChangeWhatTheConfigurationReturnsNext() throws Exception {
    var loader =
        load(
            "Prompt-Timeout-Warnings: [5]\nPermission-Attachment: {Permissions: {Fly: [a.fly]}}\n",
            "PlayerUI: {Skull-Item-Model: Bad:Head}\nscreen-mappings: {shop: SIGN}\n");
    var config = loader.getConfig();
    var promptConfig = loader.getPromptConfig();

    config.getPermissionKeys()[0] = "changed";
    config.getPermissionAttachment("Fly")[0] = "changed";

    assertArrayEquals(new String[] {"Fly"}, config.getPermissionKeys());
    assertArrayEquals(new String[] {"a.fly"}, config.getPermissionAttachment("Fly"));
    var warnings = config.promptTimeoutWarnings();
    assertThrows(UnsupportedOperationException.class, () -> warnings.remove(0));
    var mappings = promptConfig.getScreenMappings();
    assertThrows(UnsupportedOperationException.class, () -> mappings.remove("a"));
    var models = promptConfig.itemModelWarnings();
    assertThrows(UnsupportedOperationException.class, () -> models.remove(0));
  }

  @Test
  void aReloadReplacesEverySectionAtOnceAndTheOldGenerationKeepsItsOwn() throws Exception {
    var config =
        "Prompt-Timeout-Warnings: [%d]\nPermission-Attachment: {Permissions: {%s: [a.fly]}}\n";
    var promptConfig =
        """
        PlayerUI: {Skull-Item-Model: '%s', Filter-Format: {World: '%s'}}
        screen-mappings: {shop: %s}
        Input-Validation: {A: {Alias: %s, Regex: a}}
        """;
    var loader =
        load(config.formatted(5, "Old"), promptConfig.formatted("", "old %s", "ANVIL", "old"));
    var old = loader.snapshot();
    write(config.formatted(9, "New"), promptConfig.formatted("Bad:New", "new %s", "SIGN", "new"));

    var prepared = loader.prepareReload();
    assertSame(old, loader.snapshot());
    assertSections(old, 5, "Old", "old %s", 0, ScreenType.ANVIL, "old");
    loader.publishReload(prepared);

    assertSections(loader.snapshot(), 9, "New", "new %s", 1, ScreenType.SIGN, "new");
    assertSections(old, 5, "Old", "old %s", 0, ScreenType.ANVIL, "old");
  }

  private static void assertSections(
      ConfigSnapshot snapshot,
      int timeoutWarning,
      String permissionGroup,
      String worldFormat,
      int itemModelWarnings,
      ScreenType shop,
      String validator) {
    assertEquals(List.of(timeoutWarning), snapshot.config().promptTimeoutWarnings());
    assertArrayEquals(new String[] {permissionGroup}, snapshot.config().getPermissionKeys());
    assertEquals(1, snapshot.config().getPermissionAttachment(permissionGroup).length);
    assertEquals(worldFormat, snapshot.promptConfig().getFilterFormat("World"));
    assertEquals(itemModelWarnings, snapshot.promptConfig().itemModelWarnings().size());
    assertEquals(shop, snapshot.promptConfig().getScreenMappings().get("shop"));
    assertTrue(snapshot.validators().has(validator));
  }
}

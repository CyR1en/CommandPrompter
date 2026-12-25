package dev.cyr1en.promptcore.config;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SnakeYamlDocumentTest {

  @TempDir Path tempDir;

  @Test
  void keysContainingDotsAreReadBackThroughSegmentPaths() throws Exception {
    Path file = tempDir.resolve("dotted.yml");
    Files.writeString(
        file,
        """
        Groups:
          build.tools: [example.build]
          back\\slash: plain
        """);
    var doc = new SnakeYamlDocument(file.toFile());

    assertEquals(java.util.Set.of("build.tools", "back\\slash"), doc.getKeys("Groups"));
    assertEquals(
        java.util.List.of("example.build"),
        doc.getList(YamlDocument.path("Groups", "build.tools")));
    assertEquals("plain", doc.getString(YamlDocument.path("Groups", "back\\slash")));
    assertNull(doc.get("Groups.build.tools"), "an unescaped dot still separates keys");

    doc.set(YamlDocument.path("Groups", "deploy.tools"), java.util.List.of("x"), null);
    assertTrue(doc.getKeys("Groups").contains("deploy.tools"));
  }

  @Test
  void malformedYamlIsRejectedWithoutOverwritingTheFile() throws Exception {
    Path file = tempDir.resolve("config.yml");
    String original = "valid: [unterminated\n";
    Files.writeString(file, original, StandardCharsets.UTF_8);

    var failure =
        assertThrows(ConfigurationException.class, () -> new SnakeYamlDocument(file.toFile()));

    assertTrue(failure.getMessage().contains(file.toFile().getAbsolutePath()));
    assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));
  }

  @Test
  void malformedYamlMessageNamesTheLineAndReason() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(file, "Debug-Mode: false\nMystery: [one, two\n", StandardCharsets.UTF_8);

    var failure =
        assertThrows(ConfigurationException.class, () -> new SnakeYamlDocument(file.toFile()));

    // Operators see only the message, so it must carry the parser's location and reason.
    String message = failure.getMessage();
    assertTrue(message.contains(file.toFile().getAbsolutePath()), message);
    assertTrue(message.contains("line 3, column 1"), message);
    assertTrue(message.contains("line 2, column 10"), message);
    assertTrue(message.contains("expected ',' or ']'"), message);
    assertFalse(message.contains("\n"), message);
  }

  @Test
  void duplicateTopLevelKeyIsRejectedWithoutChangingTheSource() throws Exception {
    Path file = tempDir.resolve("config.yml");
    String original = "Prompt-Timeout: 10\nPrompt-Timeout: 20\n";
    byte[] originalBytes = original.getBytes(StandardCharsets.UTF_8);
    Files.write(file, originalBytes);

    var failure =
        assertThrows(ConfigurationException.class, () -> new SnakeYamlDocument(file.toFile()));

    assertTrue(failure.getMessage().contains(file.toFile().getAbsolutePath()));
    assertTrue(failure.getMessage().contains("Duplicate YAML key"));
    assertArrayEquals(originalBytes, Files.readAllBytes(file));
  }

  @Test
  void duplicateNestedKeyIsRejectedWithoutChangingTheSource() throws Exception {
    Path file = tempDir.resolve("config.yml");
    String original = "PlayerUI:\n  Size: 27\n  Size: 54\n";
    byte[] originalBytes = original.getBytes(StandardCharsets.UTF_8);
    Files.write(file, originalBytes);

    var failure =
        assertThrows(ConfigurationException.class, () -> new SnakeYamlDocument(file.toFile()));

    assertTrue(failure.getMessage().contains(file.toFile().getAbsolutePath()));
    assertTrue(failure.getMessage().contains("Duplicate YAML key"));
    assertArrayEquals(originalBytes, Files.readAllBytes(file));
  }

  @Test
  void scalarRootIsRejectedWithPath() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(file, "just-a-scalar\n", StandardCharsets.UTF_8);

    var failure =
        assertThrows(ConfigurationException.class, () -> new SnakeYamlDocument(file.toFile()));

    assertTrue(failure.getMessage().contains(file.toFile().getAbsolutePath()));
    assertTrue(failure.getMessage().contains("mapping"));
  }

  @Test
  void scalarParentCannotBeReplacedBySet() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(file, "PlayerUI: disabled\n", StandardCharsets.UTF_8);
    var document = new SnakeYamlDocument(file.toFile());

    var failure =
        assertThrows(
            ConfigurationException.class, () -> document.set("PlayerUI.Size", 54, new String[0]));

    assertTrue(failure.getMessage().contains("PlayerUI"));
    assertTrue(failure.getMessage().contains("mapping"));
    assertEquals("disabled", document.getString("PlayerUI"));
  }

  @Test
  void conversionsRejectUnsafeValues() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(
        file,
        "integer: 2147483648\nfraction: 1.5\nboolean: maybe\nnumber: .NaN\nitems: scalar\n",
        StandardCharsets.UTF_8);
    var document = new SnakeYamlDocument(file.toFile());

    assertThrows(ConfigurationException.class, () -> document.getInt("integer"));
    assertThrows(ConfigurationException.class, () -> document.getInt("fraction"));
    assertThrows(ConfigurationException.class, () -> document.getBoolean("boolean"));
    assertThrows(ConfigurationException.class, () -> document.getDouble("number"));
    assertThrows(ConfigurationException.class, () -> document.getList("items"));
  }

  @Test
  void saveCreatesAValidTargetAndListsAreNonNull() throws Exception {
    Path file = tempDir.resolve("new.yml");
    var document = new SnakeYamlDocument(file.toFile());
    assertEquals(List.of(), document.getList("missing"));

    document.set("values", List.of("one", "two"), new String[0]);
    document.save(new String[] {"Header"});

    assertTrue(Files.exists(file));
    assertFalse(Files.readString(file, StandardCharsets.UTF_8).isBlank());
    assertEquals(List.of("one", "two"), document.getList("values"));
  }

  @Test
  void validConfigStillRoundTripsAndSaves() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(
        file,
        "Prompt-Timeout: 15\nPlayerUI:\n  Size: 27\n  Enabled: true\n",
        StandardCharsets.UTF_8);

    var document = new SnakeYamlDocument(file.toFile());
    assertEquals(15, document.getInt("Prompt-Timeout"));
    assertEquals(27, document.getInt("PlayerUI.Size"));
    assertTrue(document.getBoolean("PlayerUI.Enabled"));

    document.set("PlayerUI.Enabled", false, new String[0]);
    document.save(null);

    var reloaded = new SnakeYamlDocument(file.toFile());
    assertEquals(15, reloaded.getInt("Prompt-Timeout"));
    assertEquals(27, reloaded.getInt("PlayerUI.Size"));
    assertFalse(reloaded.getBoolean("PlayerUI.Enabled"));
  }

  @Test
  void keysOfAPresentNonMappingAreRejected() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(
        file,
        "screen-mappings:\n  - quick: DIALOG\nscalar: text\nempty:\n",
        StandardCharsets.UTF_8);
    var document = new SnakeYamlDocument(file.toFile());

    var failure =
        assertThrows(ConfigurationException.class, () -> document.getKeys("screen-mappings"));
    assertTrue(failure.getMessage().contains("screen-mappings"), failure.getMessage());
    assertTrue(failure.getMessage().contains("mapping"), failure.getMessage());
    assertThrows(ConfigurationException.class, () -> document.getKeys("scalar"));
    assertEquals(java.util.Set.of(), document.getKeys("missing"));
    assertEquals(java.util.Set.of(), document.getKeys("empty"));
  }

  @Test
  void saveUpdatesTheFileBehindASymlinkAndKeepsTheLink() throws Exception {
    Path managed = Files.writeString(tempDir.resolve("managed.yml"), "Prompt-Timeout: 45\n");
    Path link = Files.createSymbolicLink(tempDir.resolve("config.yml"), Path.of("managed.yml"));
    var document = new SnakeYamlDocument(link.toFile());

    document.set("Debug-Mode", false, new String[0]);
    document.save(null);

    assertTrue(Files.isSymbolicLink(link));
    assertEquals(Path.of("managed.yml"), Files.readSymbolicLink(link));
    var reloaded = new SnakeYamlDocument(managed.toFile());
    assertEquals(45, reloaded.getInt("Prompt-Timeout"));
    assertFalse(reloaded.getBoolean("Debug-Mode"));
    assertEquals(java.util.Set.of("config.yml", "managed.yml"), fileNames());
  }

  @Test
  void saveThroughABrokenSymlinkIsReportedAndKeepsTheLink() throws Exception {
    Path link = Files.createSymbolicLink(tempDir.resolve("config.yml"), Path.of("missing.yml"));
    var document = new SnakeYamlDocument(link.toFile());
    document.set("Debug-Mode", false, new String[0]);

    var failure = assertThrows(ConfigurationException.class, () -> document.save(null));

    assertTrue(failure.getMessage().contains("missing.yml"), failure.getMessage());
    assertTrue(Files.isSymbolicLink(link));
    assertFalse(Files.exists(tempDir.resolve("missing.yml")));
    assertEquals(java.util.Set.of("config.yml"), fileNames());
  }

  @Test
  void saveKeepsTheExistingPosixPermissions() throws Exception {
    Path file = Files.writeString(tempDir.resolve("config.yml"), "Prompt-Timeout: 45\n");
    org.junit.jupiter.api.Assumptions.assumeTrue(
        file.getFileSystem().supportedFileAttributeViews().contains("posix"));
    var permissions = java.nio.file.attribute.PosixFilePermissions.fromString("rw-rw-r--");
    Files.setPosixFilePermissions(file, permissions);
    var document = new SnakeYamlDocument(file.toFile());

    document.set("Debug-Mode", false, new String[0]);
    document.save(null);

    assertEquals(permissions, Files.getPosixFilePermissions(file));
    assertFalse(new SnakeYamlDocument(file.toFile()).getBoolean("Debug-Mode"));
  }

  @Test
  void plainScalarsKeepTheirSpellingWhenReadAsText() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(
        file,
        "Prompt-Message: yes\nTitle: 007\nQuoted: '007'\nflag: yes\ncount: 007\n"
            + "ratio: 1_000.50\nIgnored: [no, 007, plain, 'on']\n",
        StandardCharsets.UTF_8);
    var document = new SnakeYamlDocument(file.toFile());

    assertEquals("yes", document.getString("Prompt-Message"));
    assertEquals("007", document.getString("Title"));
    assertEquals("007", document.getString("Quoted"));
    assertEquals("1_000.50", document.getString("ratio"));
    // Typed reads still see YAML's typing.
    assertTrue(document.getBoolean("flag"));
    assertEquals(7, document.getInt("count"));
    assertEquals(List.of("no", "007", "plain", "on"), document.getList("Ignored", String.class));
    assertEquals(List.of(false, 7, "plain", "on"), document.getList("Ignored"));
  }

  @Test
  void aChangedValueIsNotReadAsItsOldSpelling() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(file, "Title: 007\nSection:\n  Flag: yes\n", StandardCharsets.UTF_8);
    var document = new SnakeYamlDocument(file.toFile());

    document.set("Title", 8, new String[0]);
    document.set("Section", Map.of("Flag", false), new String[0]);

    assertEquals("8", document.getString("Title"));
    assertEquals("false", document.getString("Section.Flag"));
  }

  @Test
  void plainMappingKeysAreNames() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(
        file, "screen-mappings:\n  on: DIALOG\n  1: ANVIL\n  no: SIGN\n", StandardCharsets.UTF_8);
    var document = new SnakeYamlDocument(file.toFile());

    assertEquals(java.util.Set.of("on", "1", "no"), document.getKeys("screen-mappings"));
    assertEquals("DIALOG", document.getString("screen-mappings.on"));
    assertEquals("ANVIL", document.getString("screen-mappings.1"));
  }

  @Test
  void aQuotedAndAPlainKeyWithTheSameSpellingAreDuplicates() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(file, "on: DIALOG\n'on': SIGN\n", StandardCharsets.UTF_8);

    var failure =
        assertThrows(ConfigurationException.class, () -> new SnakeYamlDocument(file.toFile()));
    assertTrue(failure.getMessage().contains("Duplicate YAML key"), failure.getMessage());
  }

  @Test
  void aFractionThatRoundsToAWholeDoubleIsNotAnInteger() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(
        file,
        "value: 45.000000000000001\nwhole: 45.0\nexponent: -4.5e+1\n",
        StandardCharsets.UTF_8);
    var document = new SnakeYamlDocument(file.toFile());

    assertThrows(ConfigurationException.class, () -> document.getInt("value"));
    assertEquals(45, document.getInt("whole"));
    assertEquals(-45, document.getInt("exponent"));
  }

  @Test
  void aValueSetUnderAnAliasStaysAtItsOwnPath() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(
        file,
        """
        Common-Button: &button
          Tooltip: Builds team confirmation
        DialogUI:
          Confirm-Button: *button
          Cancel-Button: *button
        """,
        StandardCharsets.UTF_8);
    var document = new SnakeYamlDocument(file.toFile());

    document.set("DialogUI.Confirm-Button.Label", "Confirm", new String[0]);
    document.set("DialogUI.Cancel-Button.Label", "Cancel", new String[0]);
    document.save(null);

    for (var doc : List.of(document, new SnakeYamlDocument(file.toFile()))) {
      assertEquals("Confirm", doc.getString("DialogUI.Confirm-Button.Label"));
      assertEquals("Cancel", doc.getString("DialogUI.Cancel-Button.Label"));
      assertEquals(null, doc.get("Common-Button.Label"));
      assertEquals("Builds team confirmation", doc.getString("Common-Button.Tooltip"));
      assertEquals("Builds team confirmation", doc.getString("DialogUI.Cancel-Button.Tooltip"));
    }
  }

  @Test
  void addingAFloatKeepsTheAdminsComments() throws Exception {
    Path file = tempDir.resolve("config.yml");
    Files.writeString(file, "# admin note\nTop: 1\n", StandardCharsets.UTF_8);
    var document = new SnakeYamlDocument(file.toFile());

    document.set("Number.Step", 1.5f, new String[0]);
    document.save(new String[] {"Header"});

    String written = Files.readString(file, StandardCharsets.UTF_8);
    assertTrue(written.startsWith("# admin note\nTop: 1\n"), written);
    assertEquals(1.5, new SnakeYamlDocument(file.toFile()).getDouble("Number.Step"));
  }

  private java.util.Set<String> fileNames() throws java.io.IOException {
    try (var files = Files.list(tempDir)) {
      return files
          .map(path -> path.getFileName().toString())
          .collect(java.util.stream.Collectors.toSet());
    }
  }
}

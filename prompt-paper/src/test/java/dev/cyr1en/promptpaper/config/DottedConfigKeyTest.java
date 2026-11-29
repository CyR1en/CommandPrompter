package dev.cyr1en.promptpaper.config;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptcore.config.RecordConfigLoader;
import dev.cyr1en.promptpaper.MockBukkitTest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Keys the admin names, such as permission groups and validator sections, may contain dots. */
class DottedConfigKeyTest extends MockBukkitTest {

  @TempDir Path dir;

  @Test
  void permissionGroupWithADotInItsNameCanBeRead() throws Exception {
    Files.writeString(
        dir.resolve("config.yml"),
        """
        Permission-Attachment:
          Permissions:
            build.tools: [example.build]
        """);
    var cfg = new RecordConfigLoader(dir.toFile()).getConfig(CommandPrompterConfig.class);

    assertTrue(List.of(cfg.getPermissionKeys()).contains("build.tools"));
    assertArrayEquals(new String[] {"example.build"}, cfg.getPermissionAttachment("build.tools"));
  }

  @Test
  void validatorSectionWithADotInItsNameIsFoundByItsAlias() throws Exception {
    Files.writeString(
        dir.resolve("prompt-config.yml"),
        """
        Input-Validation:
          project.words:
            Alias: words
            Regex: '[A-Za-z]+'
        """);
    var cfg = new RecordConfigLoader(dir.toFile()).getConfig(PromptConfig.class);

    assertTrue(cfg.hasValidator("words"));
    assertEquals(
        "[A-Za-z]+", cfg.getInputValidationValue("Input-Validation", "Alias", "words", "Regex"));
  }
}

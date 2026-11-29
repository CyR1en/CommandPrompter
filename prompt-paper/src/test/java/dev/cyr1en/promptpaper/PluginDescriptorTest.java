package dev.cyr1en.promptpaper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptpaper.hook.HookContainer;
import dev.cyr1en.promptpaper.hook.annotations.TargetPlugin;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class PluginDescriptorTest {

  @Test
  void cancelPermissionDefaultsToTrueInShippedDescriptor() throws IOException {
    try (var descriptorStream = getClass().getResourceAsStream("/paper-plugin.yml")) {
      assertNotNull(descriptorStream, "processed paper-plugin.yml should be on the test classpath");

      var descriptor =
          YamlConfiguration.loadConfiguration(
              new InputStreamReader(descriptorStream, StandardCharsets.UTF_8));

      assertEquals(
          "Allows cancelling your own active prompt",
          descriptor.getString("permissions.promptpaper.cancel.description"));
      assertTrue(descriptor.getBoolean("permissions.promptpaper.cancel.default"));
    }
  }

  @Test
  void bedrockDependenciesDeclaredWithJoinClasspath() throws IOException {
    try (var descriptorStream = getClass().getResourceAsStream("/paper-plugin.yml")) {
      assertNotNull(descriptorStream, "processed paper-plugin.yml should be on the test classpath");

      var descriptor =
          YamlConfiguration.loadConfiguration(
              new InputStreamReader(descriptorStream, StandardCharsets.UTF_8));

      assertEquals("BEFORE", descriptor.getString("dependencies.server.Geyser-Spigot.load"));
      assertEquals(false, descriptor.getBoolean("dependencies.server.Geyser-Spigot.required"));
      assertEquals(true, descriptor.getBoolean("dependencies.server.Geyser-Spigot.join-classpath"));

      assertEquals("BEFORE", descriptor.getString("dependencies.server.floodgate.load"));
      assertEquals(false, descriptor.getBoolean("dependencies.server.floodgate.required"));
      assertEquals(true, descriptor.getBoolean("dependencies.server.floodgate.join-classpath"));
    }
  }

  /**
   * HookContainer only hooks plugins that are already enabled when CommandPrompter enables, so
   * every hook target must load BEFORE CommandPrompter. In paper-plugin.yml {@code load: AFTER}
   * means the dependency loads after this plugin, which would silently skip the hook.
   */
  @Test
  @SuppressWarnings("unchecked")
  void everyHookTargetLoadsBeforeCommandPrompter() throws Exception {
    var field = HookContainer.class.getDeclaredField("HOOK_TYPES");
    field.setAccessible(true);
    var hookTypes = (List<Class<?>>) field.get(null);

    try (var descriptorStream = getClass().getResourceAsStream("/paper-plugin.yml")) {
      assertNotNull(descriptorStream, "processed paper-plugin.yml should be on the test classpath");

      var descriptor =
          YamlConfiguration.loadConfiguration(
              new InputStreamReader(descriptorStream, StandardCharsets.UTF_8));

      assertFalse(hookTypes.isEmpty());
      for (var type : hookTypes) {
        var target = type.getAnnotation(TargetPlugin.class).pluginName();
        assertEquals(
            "BEFORE",
            descriptor.getString("dependencies.server." + target + ".load"),
            target + " must be declared load: BEFORE so its hook sees it enabled");
        assertFalse(
            descriptor.getBoolean("dependencies.server." + target + ".required", true),
            target + " must stay optional");
      }
    }
  }
}

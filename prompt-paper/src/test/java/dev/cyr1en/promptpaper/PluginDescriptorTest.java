package dev.cyr1en.promptpaper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptpaper.hook.hooks.BuiltInHooks;
import io.papermc.paper.plugin.loader.PluginLoader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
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
  void theDescriptorNamesTheLibraryLoader() throws Exception {
    try (var descriptorStream = getClass().getResourceAsStream("/paper-plugin.yml")) {
      assertNotNull(descriptorStream, "processed paper-plugin.yml should be on the test classpath");

      var descriptor =
          YamlConfiguration.loadConfiguration(
              new InputStreamReader(descriptorStream, StandardCharsets.UTF_8));

      var loader = Class.forName(descriptor.getString("loader"));
      assertTrue(PluginLoader.class.isAssignableFrom(loader), loader::getName);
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
   * HookManager only hooks plugins that are already enabled when CommandPrompter enables, so every
   * hook target must load BEFORE CommandPrompter. In paper-plugin.yml {@code load: AFTER} means the
   * dependency loads after this plugin, which would silently skip the hook.
   */
  @Test
  void everyHookTargetLoadsBeforeCommandPrompter() throws Exception {
    var descriptors = BuiltInHooks.all();

    try (var descriptorStream = getClass().getResourceAsStream("/paper-plugin.yml")) {
      assertNotNull(descriptorStream, "processed paper-plugin.yml should be on the test classpath");

      var descriptor =
          YamlConfiguration.loadConfiguration(
              new InputStreamReader(descriptorStream, StandardCharsets.UTF_8));

      var targeted = descriptors.stream().filter(d -> d.targetPlugin().isPresent()).toList();
      assertFalse(targeted.isEmpty());
      for (var hook : targeted) {
        var target = hook.targetPlugin().orElseThrow();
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

  @Test
  void everyoneMayListTheNetworkInATypedTagByDefault() throws IOException {
    try (var descriptorStream = getClass().getResourceAsStream("/paper-plugin.yml")) {
      assertNotNull(descriptorStream, "processed paper-plugin.yml should be on the test classpath");

      var descriptor =
          YamlConfiguration.loadConfiguration(
              new InputStreamReader(descriptorStream, StandardCharsets.UTF_8));

      assertTrue(descriptor.getBoolean("permissions.promptpaper.inline.network.default"));
    }
  }
}

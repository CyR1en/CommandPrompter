package dev.cyr1en.promptpaper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;

import dev.cyr1en.promptpaper.validation.JsRuntime;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.bstats.bukkit.Metrics;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.plugin.lifecycle.event.LifecycleEventManagerMock;

/** Enables the real plugin class on a mocked server. */
class CommandPrompterEnableTest {

  private ServerMock server;

  @BeforeEach
  void startServer() {
    server = MockBukkit.mock();
  }

  @AfterEach
  void stopServer() {
    MockBukkit.unmock();
  }

  @Test
  void aJsValidatorWithoutAScriptEngineRejectsAnswersAndThePluginStillEnables() throws Exception {
    // bStats refuses to run where it is not relocated, and MockBukkit has no lifecycle events.
    var eventTypes =
        Class.forName("io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventTypeProvider");
    CommandPrompter plugin;
    List<String> warnings;
    try (var metrics = mockConstruction(Metrics.class);
        var types = mockStatic(eventTypes, RETURNS_DEEP_STUBS);
        var events = mockConstruction(LifecycleEventManagerMock.class)) {
      plugin =
          (CommandPrompter)
              server
                  .getPluginManager()
                  .loadPlugin(
                      CommandPrompter.class,
                      new PluginDescriptionFile(
                          "CommandPrompterPaper", "test", CommandPrompter.class.getName()),
                      new Object[] {JsRuntime.withoutEngine()});
      Files.createDirectories(plugin.getDataFolder().toPath());
      Files.writeString(
          plugin.getDataFolder().toPath().resolve("prompt-config.yml"),
          """
          Input-Validation:
            Range: {Alias: range, JS-Expression: 'true'}
            Digits: {Alias: digits, Regex: '[0-9]+'}
          """);
      warnings = captureWarnings(plugin);
      server.getPluginManager().enablePlugin(plugin);
    }
    plugin.getConfigLoader().awaitValidators();

    assertTrue(plugin.isPluginActive());
    var validators = plugin.getConfigLoader().snapshot().validators();
    assertFalse(validators.bind("range", null, plugin).validate("5"));
    assertTrue(validators.bind("digits", null, plugin).validate("5"));
    var engineWarnings = warnings.stream().filter(w -> w.contains("JavaScript engine")).toList();
    assertEquals(1, engineWarnings.size(), warnings::toString);
    assertTrue(engineWarnings.getFirst().contains("range"), warnings::toString);
    assertTrue(engineWarnings.getFirst().contains("libraries/org/openjdk"), warnings::toString);
  }

  private static List<String> captureWarnings(CommandPrompter plugin) {
    var warnings = new ArrayList<String>();
    plugin
        .getLogger()
        .addHandler(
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
    return warnings;
  }
}

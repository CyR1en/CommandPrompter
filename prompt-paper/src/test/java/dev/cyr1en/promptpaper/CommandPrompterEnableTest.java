package dev.cyr1en.promptpaper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockConstruction;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import io.papermc.paper.event.packet.UncheckedSignChangeEvent;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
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
    var warnings = new ArrayList<String>();
    var plugin =
        enable(
            """
            Input-Validation:
              Range: {Alias: range, JS-Expression: 'true'}
              Digits: {Alias: digits, Regex: '[0-9]+'}
            """,
            warnings);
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

  @Test
  void enablingRegistersOneListenerForSignChanges() throws Exception {
    var plugin = enable("", new ArrayList<>());

    var listeners =
        Arrays.stream(UncheckedSignChangeEvent.getHandlerList().getRegisteredListeners())
            .filter(listener -> listener.getPlugin() == plugin)
            .toList();
    assertEquals(1, listeners.size());
  }

  @Test
  void theChannelToTheProxyIsOpenWhileThePluginIsEnabled() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var messenger = server.getMessenger();
    assertTrue(messenger.isIncomingChannelRegistered(plugin, Link.CHANNEL));
    assertTrue(messenger.isOutgoingChannelRegistered(plugin, Link.CHANNEL));
    assertSame(plugin.getProxyLink(), plugin.network());

    server.getPluginManager().disablePlugin(plugin);
    assertFalse(messenger.isIncomingChannelRegistered(plugin, Link.CHANNEL));
    assertFalse(messenger.isOutgoingChannelRegistered(plugin, Link.CHANNEL));
  }

  private CommandPrompter enable(String promptConfig, List<String> warnings) throws Exception {
    // bStats refuses to run where it is not relocated.
    try (var metrics = mockConstruction(Metrics.class)) {
      var plugin =
          (CommandPrompter)
              server
                  .getPluginManager()
                  .loadPlugin(
                      CommandPrompter.class,
                      new PluginDescriptionFile(
                          "CommandPrompterPaper", "test", CommandPrompter.class.getName()),
                      new Object[] {JsRuntime.withoutEngine()});
      Files.createDirectories(plugin.getDataFolder().toPath());
      Files.writeString(plugin.getDataFolder().toPath().resolve("prompt-config.yml"), promptConfig);
      captureWarnings(plugin, warnings);
      server.getPluginManager().enablePlugin(plugin);
      return plugin;
    }
  }

  private static void captureWarnings(CommandPrompter plugin, List<String> warnings) {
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
  }
}

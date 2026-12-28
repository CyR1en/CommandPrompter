package dev.cyr1en.promptpaper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.TestProxy;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import dev.cyr1en.promptui.api.CommandPrompterAPI;
import io.papermc.paper.event.packet.UncheckedSignChangeEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.bstats.bukkit.Metrics;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

/** Enables the real plugin class on a mocked server. */
class CommandPrompterEnableTest {

  @TempDir Path folder;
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

  @Test
  void aPlayerIsLinkedToTheProxyUntilThePluginIsDisabled() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var proxy = new TestProxy(plugin, folder);
    var ann = join(proxy, plugin);
    assertEquals(Network.Standing.LINKED, plugin.network().standing(ann.getUniqueId()));
    assertEquals("linked", proxy.status(TestProxy.HERE));

    // MockBukkit fires this only after the plugin is disabled, Paper before.
    server.getPluginManager().callEvent(new PluginDisableEvent(plugin));
    server.getPluginManager().disablePlugin(plugin);
    assertEquals("switched off in its config.yml", proxy.status(TestProxy.HERE));
  }

  private TestPlayerMock join(TestProxy proxy, CommandPrompter plugin) {
    var ann = new TestPlayerMock(server, "Ann");
    server.addPlayer(ann);
    ann.addAttachment(plugin, "promptpaper.use", true);
    proxy.join(ann);
    return ann;
  }

  @Test
  void enablingTakesTheLinesThatTheProxyHandsOver() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var proxy = new TestProxy(plugin, folder);
    var ann = join(proxy, plugin);
    proxy.command("alert");

    assertTrue(proxy.type(ann, "alert <Say what?>"));
    assertTrue(plugin.getScreenManager().hasActiveScreen(ann));
  }

  /** Until a handler is registered, nobody passes a filter. */
  @Test
  void enablingAnswersFiltersForPlayersOfOtherServers() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var proxy = new TestProxy(plugin, folder);
    var ann = join(proxy, plugin);
    ann.addAttachment(plugin, "duels.join", true);
    var bob = proxy.join("Bob", "survival");
    var survival = proxy.server("survival");
    var who = "permduels.join;";

    survival.say(
        bob, new Message.ListPlayers(1, "", 0, 45, false, true, List.of(TestProxy.HERE), who));
    var listed = survival.heard(Message.ListResult.class).getLast().rows();
    assertEquals(List.of("Ann"), listed.stream().map(Message.ListResult.Row::name).toList());

    survival.say(bob, new Message.Confirm(2, "Ann", List.of(), who));
    assertEquals(
        ann.getUniqueId(), survival.heard(Message.ConfirmResult.class).getLast().found().id());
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

  @Test
  void aPluginWithACustomScreenNamedLikeTheServerPickerStaysEnabled() throws Exception {
    try (var logger = mockConstruction(PluginLogger.class)) {
      enable("", new ArrayList<>());
      var provider =
          server.getPluginManager().loadPlugin(ScreenProviderPlugin.class, new Object[0]);
      server.getPluginManager().enablePlugin(provider);

      assertTrue(provider.isEnabled());
      verify(logger.constructed().getFirst())
          .warn(
              contains("was not registered"),
              eq("srv"),
              eq(provider.getName()),
              contains("server picker"));
    }
  }

  /** Registers its screen while it starts, as the documentation shows. */
  public static class ScreenProviderPlugin extends JavaPlugin {
    @Override
    public void onEnable() {
      getServer()
          .getServicesManager()
          .load(CommandPrompterAPI.class)
          .registerScreen(this, "srv", (player, context) -> null);
    }
  }
}

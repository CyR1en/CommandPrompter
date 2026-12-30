package dev.cyr1en.promptpaper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.command.ReloadCommand;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.TestProxy;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.SharedPresets;
import dev.cyr1en.promptpaper.testutil.QueuedPlayerMock;
import dev.cyr1en.promptpaper.testutil.QueuedServerMock;
import dev.cyr1en.promptpaper.testutil.RealPlugin;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptui.api.CommandPrompterAPI;
import dev.cyr1en.promptui.api.PromptNetworkException;
import io.papermc.paper.event.packet.UncheckedSignChangeEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.ItemStack;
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
    server = MockBukkit.mock(new QueuedServerMock());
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

  private static final String SHARED =
      """
      {
        "prompts": [
          {"type": "chat", "id": "why", "prompt_text": "Why?",
           "cancel": {"message": "Never mind", "hover_message": "Cancel"}}
        ],
        "post_commands": [
          {"id": "log", "command": "log {0} because {1}", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "proxy", "allow_args": true},
          {"id": "sorry", "command": "note {0} {0.server}", "execution_policy": "on_cancel",
           "execute_as": "console", "run_on": "{0.server}"}
        ]
      }
      """;

  /** Ann on a server that has fetched the shared presets, and may run commands as console. */
  private TestPlayerMock shared(TestProxy proxy, CommandPrompter plugin) throws Exception {
    assertEquals(List.of(), proxy.log);
    proxy.write("presets.json", SHARED);
    var ann = join(proxy, plugin);
    ann.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);
    server.getScheduler().performTicks(1);
    assertTrue(knowsWhy(plugin));
    assertEquals("linked", proxy.status(TestProxy.HERE));
    return ann;
  }

  /** Gives the server a command, and returns who runs it with what from now on. */
  private List<String> command(String name) {
    var ran = new ArrayList<String>();
    server
        .getCommandMap()
        .register(
            "test",
            new Command(name) {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                return ran.add(sender.getName() + ": " + String.join(" ", args));
              }
            });
    return ran;
  }

  private static boolean knowsWhy(CommandPrompter plugin) {
    return plugin.getPresetRegistry().getPrompt("why").isPresent();
  }

  @Test
  void enablingFetchesTheSharedPresetsAndTheirCommandsRunOnTheProxy() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var proxy = new TestProxy(plugin, folder);
    var ann = shared(proxy, plugin);
    var praised = command("praise");

    praise(plugin, ann);

    assertEquals(List.of("Ann: Bob he asked"), praised);
    assertEquals(List.of("log Bob because he asked"), proxy.console);
  }

  /** Only a server finds this mistake. It goes on with the file it had, and so does the proxy. */
  @Test
  void aMistakeInANewSharedFileDoesNotStopTheCommandsOfTheOneBefore() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var proxy = new TestProxy(plugin, folder);
    var ann = shared(proxy, plugin);
    command("praise");
    var fixed = SHARED.replace("log {0}", "write {0}");

    proxy.write("presets.json", fixed.replace("\"chat\"", "\"chatt\""));
    server.getScheduler().performTicks(1);
    var problem = proxy.status(TestProxy.HERE);
    assertTrue(problem.startsWith("linked, ") && problem.contains("chatt"), problem);
    assertEquals(1, proxy.log.size(), proxy.log::toString);
    praise(plugin, ann);
    assertEquals(List.of("log Bob because he asked"), proxy.console);

    proxy.write("presets.json", fixed);
    server.getScheduler().performTicks(1);
    assertEquals("linked", proxy.status(TestProxy.HERE));
    praise(plugin, ann);
    assertEquals("write Bob because he asked", proxy.console.getLast());
    assertEquals(1, proxy.log.size(), proxy.log::toString);
  }

  private static void praise(CommandPrompter plugin, TestPlayerMock player) {
    plugin.getScreenManager().startSession(player, "praise <Who?> <@why> <!@log>");
    plugin.getScreenManager().handleChatInput(player, "Bob");
    plugin.getScreenManager().handleChatInput(player, "he asked");
  }

  @Test
  void theCommandsOfSharedPresetsFollowACommandThatTheProxyRuns() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var proxy = new TestProxy(plugin, folder);
    var ann = shared(proxy, plugin);
    var order = new ArrayList<String>();
    proxy.command("praise", (person, line) -> order.addAll(proxy.console));

    assertTrue(proxy.type(ann, "praise <Who?> <@why> <!@log>"));
    plugin.getScreenManager().handleChatInput(ann, "Bob");
    plugin.getScreenManager().handleChatInput(ann, "he asked");
    server.getScheduler().performTicks(40);

    assertEquals(List.of("Ann: praise Bob he asked"), proxy.ran);
    assertEquals(List.of(), order, "the command itself comes first");
    assertEquals(List.of("log Bob because he asked"), proxy.console);
  }

  @Test
  void aCancelledPromptStillReachesTheServerOfThePlayerWhoWasPicked() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var proxy = new TestProxy(plugin, folder);
    var ann = shared(proxy, plugin);
    var noted = command("note");

    plugin.getScreenManager().startSession(ann, "praise <p:Who?> <@why> <!@sorry>");
    var menu = ann.getOpenInventory().getTopInventory();
    ann.simulateInventoryClick(ann.getOpenInventory(), menu.first(Material.PLAYER_HEAD));
    assertTrue(plugin.getScreenManager().hasChatScreen(ann));
    plugin.getScreenManager().handleChatInput(ann, "cancel");

    server.getScheduler().performTicks(1);

    assertFalse(plugin.getScreenManager().hasActiveScreen(ann));
    assertEquals(List.of("CONSOLE: Ann here"), noted);
  }

  @Test
  void enablingRunsTheCommandsOfThoseWhoFollowSomeoneHere() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var proxy = new TestProxy(plugin, folder);
    var ann = join(proxy, plugin);
    var ran = command("tpa");
    var bob = proxy.join("Bob", "survival");
    proxy.write("config.yml", "menu-commands: [tpa]");

    proxy
        .server("survival")
        .say(bob, new Message.Follow(1, ann.getUniqueId(), "tpa Ann", false, Message.Orders.NONE));
    server.getScheduler().performTicks(10);
    assertEquals(List.of("Bob: Ann"), ran);
  }

  private static String name(ItemStack head) {
    return PlainTextComponentSerializer.plainText().serialize(head.displayName());
  }

  @Test
  void aFinishedCommandTakesThePlayerAlong() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var proxy = new TestProxy(plugin, folder);
    var ann = join(proxy, plugin);
    var ran = command("tpa");
    var dan = new TestPlayerMock(server, "Dan");
    server.addPlayer(dan);
    var elsewhere = proxy.join(dan);

    proxy.type(ann, "tpa <p:Who? -follow> <Why?>");
    plugin.getScreenManager().startSession(ann, "tpa <p:Who? -follow> <Why?>");
    var menu = ann.getOpenInventory().getTopInventory();
    var heads = menu.all(Material.PLAYER_HEAD);
    var head =
        heads.entrySet().stream()
            .filter(entry -> name(entry.getValue()).contains("Dan"))
            .findFirst()
            .orElseThrow();
    ann.simulateInventoryClick(ann.getOpenInventory(), head.getKey());
    proxy.move(elsewhere, "survival");
    plugin.getScreenManager().handleChatInput(ann, "hello");

    assertEquals("survival", proxy.person(ann).server());
    assertEquals(
        List.of(new Message.RunHere(1, 0, elsewhere.id, "tpa Dan hello", false)),
        proxy.server("survival").heard(Message.RunHere.class));
    assertEquals(List.of(), ran);
  }

  @Test
  void aServerThatLeavesTheNetworkStopsUsingItsPresets() throws Exception {
    var plugin = enable("", new ArrayList<>());
    shared(new TestProxy(plugin, folder), plugin);
    var config = plugin.getDataFolder().toPath().resolve("config.yml");
    var linked = Files.readString(config);

    Files.writeString(config, linked.replaceFirst("(?s)(Network:.*?Enabled: )true", "$1false"));
    reload(plugin);
    assertFalse(knowsWhy(plugin));
    assertEquals(SharedPresets.Status.NONE, plugin.getPresetRegistry().sharedStatus());

    // The copy stays on the disk, and a restart leaves it alone too.
    assertTrue(Files.exists(config.resolveSibling(PresetRegistry.SHARED_FILE_NAME)));
    var restarted = new PresetRegistry(plugin);
    restarted.reload();
    assertTrue(restarted.getPrompt("why").isEmpty());

    Files.writeString(config, linked);
    reload(plugin);
    assertTrue(knowsWhy(plugin));
  }

  private void reload(CommandPrompter plugin) {
    new ReloadCommand(plugin).executeReload(server.getConsoleSender());
    server.getScheduler().performTicks(2);
  }

  @Test
  void enablingTakesQuestionsFromOtherServersAndTheirEnd() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var proxy = new TestProxy(plugin, folder);
    var ann = join(proxy, plugin);
    var bob = proxy.join("Bob", "factions");
    var approvals = plugin.getApprovalCoordinator();

    var factions = proxy.server("factions");
    factions.say(bob, new Message.Ask(1, "Ann", "Trade?", 30_000, false));
    assertTrue(approvals.presentedNonce(ann.getUniqueId()).isPresent());

    factions.say(bob, new Message.AskCancel(1));
    assertTrue(approvals.presentedNonce(ann.getUniqueId()).isEmpty());
  }

  @Test
  void anotherPluginGetsThePlayersOfTheNetworkFromTheService() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var players = server.getServicesManager().load(CommandPrompterAPI.class).network();
    var proxy = new TestProxy(plugin, folder);
    var ann = join(proxy, plugin);
    proxy.join("Bob", "survival");

    var bob = players.find(ann, "Bob").toCompletableFuture().join().orElseThrow();
    assertEquals("survival", bob.server());

    reload(plugin);
    assertSame(players, server.getServicesManager().load(CommandPrompterAPI.class).network());
    assertTrue(players.find(ann, "Bob").toCompletableFuture().join().isPresent());
  }

  @Test
  void disablingEndsTheQuestionsOfOtherPlugins() throws Exception {
    var plugin = enable("", new ArrayList<>());
    var players = server.getServicesManager().load(CommandPrompterAPI.class).network();
    var ann = new QueuedPlayerMock(server, "Ann");
    server.addPlayer(ann);
    var found = new ArrayList<CompletableFuture<?>>();
    var asking = new Thread(() -> found.add(players.find(ann, "Ann").toCompletableFuture()));
    asking.start();
    asking.join();
    assertFalse(found.getFirst().isDone());

    server.getPluginManager().disablePlugin(plugin);

    assertInstanceOf(PromptNetworkException.class, found.getFirst().exceptionNow());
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
    var plugin = RealPlugin.load(server, Map.of("prompt-config.yml", promptConfig));
    captureWarnings(plugin, warnings);
    return RealPlugin.enable(plugin);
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

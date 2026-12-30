package dev.cyr1en.promptpaper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.network.TestProxy;
import dev.cyr1en.promptpaper.network.TestProxy.Person;
import dev.cyr1en.promptpaper.testutil.QueuedServerMock;
import dev.cyr1en.promptpaper.testutil.RealPlugin;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

/**
 * Runs the examples of {@code docs/network.md} with the real plugin and a proxy. They are read from
 * the page, so a change there is a change here.
 */
class DocumentedNetworkExamplesTest {

  /** Commands that belong to the proxy on this network. All others are the server's. */
  private static final Set<String> OF_THE_PROXY = Set.of("server", "send");

  @TempDir Path folder;
  private String page;
  private ServerMock server;
  private CommandPrompter plugin;
  private TestProxy proxy;
  private TestPlayerMock ann;
  private Person bob;
  private final List<String> ran = new ArrayList<>();

  @BeforeEach
  void start() throws Exception {
    page = Files.readString(Path.of("../docs/network.md"));
    server = MockBukkit.mock(new QueuedServerMock());
    var files =
        Map.of(
            "prompt-config.yml",
            block("yaml", "Input-Validation:"),
            "presets.json",
            "{\"prompts\": [%s, %s], \"approval_gates\": [%s]}"
                .formatted(
                    block("json", "\"duel_target\""),
                    block("json", "\"server_ui\""),
                    block("json", "\"ask_trade\"")));
    plugin = RealPlugin.enable(RealPlugin.load(server, files));
    plugin.getConfigLoader().awaitValidators();
    proxy = new TestProxy(plugin, folder);
    OF_THE_PROXY.forEach(proxy::command);
    for (var name : List.of("tpa", "mail", "trade", "duel", "rankup", "lp", "warn")) own(name);

    ann = new TestPlayerMock(server, "Ann");
    server.addPlayer(ann);
    ann.addAttachment(plugin, "promptpaper.use", true);
    // Everyone has it, but this server does not read plugin.yml.
    ann.addAttachment(plugin, "promptpaper.inline.network", true);
    ann.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);
    proxy.join(ann);
    bob = proxy.join("Bob", "survival");
    proxy.server("creative");
    proxy.server("pvp");
    everyonePasses("survival");
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  /** Lets the players of a simulated server through every filter. */
  private void everyonePasses(String name) {
    proxy
        .server(name)
        .answer(
            Message.Query.class,
            q ->
                new Message.QueryResult(
                    q.question(), true, name.equals(bob.server()) ? List.of(bob.id) : List.of()))
        .answer(Message.Check.class, c -> new Message.CheckResult(c.question(), true));
  }

  private void own(String name) {
    server
        .getCommandMap()
        .register(
            "test",
            new Command(name) {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                return ran.add(sender.getName() + ": " + name + " " + String.join(" ", args));
              }
            });
  }

  // ---- The page -----------------------------------------------------------------------------

  /** The only block of this language with this text in it. */
  private String block(String language, String text) {
    var found =
        Pattern.compile("(?ms)^```" + language + "\\n(.*?)^```$")
            .matcher(page)
            .results()
            .map(m -> m.group(1))
            .filter(b -> b.contains(text))
            .toList();
    assertEquals(1, found.size(), language + " with " + text);
    return found.getFirst();
  }

  /** Every command with a tag, without its slash. */
  private Set<String> commands() {
    var commands = new LinkedHashSet<String>();
    Pattern.compile("(?m)^/(\\S+ .*<.*)$|`/(\\S+ [^`]*<[@a-z!][^`]*)`")
        .matcher(page)
        .results()
        .map(m -> m.group(1) != null ? m.group(1) : m.group(2))
        .forEach(commands::add);
    return commands;
  }

  /** Types a command that has to be on the page. */
  private void type(String command) {
    assertTrue(commands().contains(command), () -> command + " is not on the page");
    start(command);
  }

  private void start(String command) {
    if (!proxy.type(ann, command)) {
      var result = plugin.getScreenManager().startSession(ann, command);
      assertTrue(result.isStarted(), () -> command + ": " + result);
    }
    server.getScheduler().performTicks(2);
  }

  /** What the open menu shows, without its buttons. */
  private List<String> items() {
    var menu = ann.getOpenInventory().getTopInventory();
    var names = new ArrayList<String>();
    for (int slot = 0; menu != null && slot < menu.getSize() - 9; slot++) {
      var item = menu.getItem(slot);
      if (item != null && !item.isEmpty()) {
        names.add(
            PlainTextComponentSerializer.plainText().serialize(item.getItemMeta().displayName()));
      }
    }
    return names;
  }

  private void click(String name) {
    var slot = items().indexOf(name);
    assertTrue(slot >= 0, () -> name + " is not in " + items());
    ann.simulateInventoryClick(ann.getOpenInventory(), slot);
    server.getScheduler().performTicks(2);
  }

  private void cancel() {
    plugin.getScreenManager().cancelAll(ann);
    server.getScheduler().performTicks(2);
  }

  // ---- Its examples -------------------------------------------------------------------------

  @Test
  void everyCommandOnThePageOpensAPrompt() throws Exception {
    proxy.write("presets.json", block("json", "\"warn_reason\""));
    server.getScheduler().performTicks(1);
    var commands = commands();
    assertTrue(commands.size() >= 14, commands::toString);
    for (var command : commands) {
      start(command);
      assertTrue(plugin.getScreenManager().hasActiveScreen(ann), command);
      cancel();
    }
  }

  /** An editor checks the file against the schema, which wants both lists even if one is empty. */
  @Test
  void theWholeFileOnThePageHasWhatTheSchemaRequires() throws Exception {
    var file = JsonParser.parseString(block("json", "\"warn_reason\"")).getAsJsonObject();
    var schema = JsonParser.parseString(Files.readString(Path.of("../schema/presets.schema.json")));
    for (var name : schema.getAsJsonObject().getAsJsonArray("required")) {
      assertTrue(file.has(name.getAsString()), name::toString);
    }
  }

  @Test
  void theFirstExampleTakesThePlayerToTheServerTheyClick() {
    type("server <srv:Where to?>");
    assertEquals(List.of("creative", "here", "pvp", "survival"), items());
    click("survival");
    assertEquals(List.of("Ann: server survival"), proxy.ran);

    type("server <@where>");
    click("pvp");
    assertEquals("Ann: server pvp", proxy.ran.getLast());
  }

  @Test
  void theTableSaysWhomEachFilterLists() {
    type("send <p:Who?> lobby");
    assertEquals(List.of("Ann", "Bob"), items());
    click("Bob");
    assertEquals(List.of("Ann: send Bob lobby"), proxy.ran);

    type("mail <p:n:Who?>");
    assertEquals(List.of("Ann", "Bob"), items());
    cancel();
    type("mail <p:ns:Who?>");
    assertEquals(List.of("Bob"), items());
    cancel();
    type("mail <p:srvsurvival;:Who?>");
    assertEquals(List.of("Bob"), items());
    cancel();
    type("mail <p:srvsurvival,creative;:Who?>");
    assertEquals(List.of("Bob"), items());
    cancel();
    type("send <p:srv;:Who?> lobby");
    assertEquals(List.of("Ann"), items());
  }

  @Test
  void theDuelPresetListsPlayersOnPvp() {
    type("duel <@duel_target>");
    assertEquals(List.of("No players found!"), items());
    cancel();

    proxy.move(bob, "pvp");
    everyonePasses("pvp");
    server.getScheduler().performTicks(120);
    type("duel <@duel_target>");
    assertEquals(List.of("Bob"), items());
    click("Bob");
    assertEquals(List.of("Ann: duel Bob"), ran);
  }

  @Test
  void aProxyCommandAsksForAPlayerAndThenForAServer() {
    type("send <p:Who?> <srv:Where to?>");
    click("Bob");
    click("creative");
    assertEquals(List.of("Ann: send Bob creative"), proxy.ran);
  }

  @Test
  void followingTakesThePlayerToTheOneTheyPicked() {
    type("tpa <p:n:Go to who? -follow>");
    click("Bob");
    assertEquals("survival", proxy.person(ann).server());
    assertEquals(
        List.of(new Message.RunHere(1, 0, bob.id, "tpa Bob", false)),
        proxy.server("survival").heard(Message.RunHere.class));
    assertEquals(List.of(), ran);
  }

  @Test
  void theGateAsksThePickedPlayerWhereTheyAre() {
    type("trade <p:n:Trade with?> <!gate:@ask_trade>");
    click("Bob");
    var survival = proxy.server("survival");
    var question = survival.heard(Message.AskTarget.class).getFirst();
    assertEquals("Ann wants to trade with you.", question.text());
    assertEquals(60_000, question.millis());
    assertEquals(List.of(), ran);

    survival.say(bob, new Message.Answer(question.question(), Message.Decision.YES));
    server.getScheduler().performTicks(2);
    assertEquals(List.of("Ann: trade Bob"), ran);
  }

  @Test
  void theUuidOfThePickedPlayerReachesTheNextCommand() {
    type("rankup <p:n:Who?> <!lp user {0.uuid} promote staff>");
    click("Bob");
    server.getScheduler().performTicks(2);
    assertEquals(List.of("Ann: rankup Bob", "Ann: lp user " + bob.id + " promote staff"), ran);
  }

  @Test
  void theValidatorFindsPlayersOfTheWholeNetwork() {
    type("mail <Who? -iv:online>");
    plugin.getScreenManager().handleChatInput(ann, "Nobody");
    server.getScheduler().performTicks(2);
    assertEquals(List.of(), ran);
    plugin.getScreenManager().handleChatInput(ann, "Bob");
    server.getScheduler().performTicks(2);
    assertEquals(List.of("Ann: mail Bob"), ran);
  }

  @Test
  void theWarningReachesThePlayerAndTheProxyMovesThem() throws Exception {
    proxy.write("presets.json", block("json", "\"warn_reason\""));
    server.getScheduler().performTicks(1);
    assertEquals("linked", proxy.status(TestProxy.HERE));

    type("warn <p:n:Who?> <Reason> <!@warn_reason> <!@warn_move>");
    click("Bob");
    plugin.getScreenManager().handleChatInput(ann, "no spam please");
    server.getScheduler().performTicks(2);
    assertEquals(List.of("Ann: warn Bob no spam please"), ran);
    var there = proxy.server("survival").heard(Message.ActionsHere.class).getFirst();
    assertEquals(List.of("Bob", "no spam please"), there.values());

    assertEquals(List.of(), proxy.console);
    server.getScheduler().performTicks(60);
    assertEquals(List.of("send Bob lobby"), proxy.console);
  }

  @Test
  void theProxyAcceptsItsSettings() throws Exception {
    for (var name : List.of("survival-1", "survival-2", "vip", "staff")) proxy.server(name);
    var said = proxy.write("config.yml", block("yaml", "menu-commands:"));
    assertEquals("Reloaded.", said.getFirst());
    assertFalse(String.join("\n", said).contains("nknown"), said::toString);

    start("server <srv:Where to?>");
    // In the order of the file, then by name. "vip" and "staff" stay secret.
    assertEquals(
        List.of("Survival 1", "Survival 2", "creative", "here", "pvp", "survival"), items());
    cancel();
    proxy.person(ann).permissions.add("network.vip");
    start("server <srv:Where to?>");
    assertTrue(items().contains("vip"), () -> items().toString());
  }
}

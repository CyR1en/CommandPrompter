package dev.cyr1en.promptpaper.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.testutil.QueuedPlayerMock;
import dev.cyr1en.promptpaper.testutil.QueuedServerMock;
import dev.cyr1en.promptpaper.testutil.RealPlugin;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

/**
 * A finished command that the proxy runs, between the real plugin and the real proxy part, while
 * their messages take time or get lost. What belongs to the command has to fit what became of it.
 */
class LateGoAheadTest {
  private static final String PRESETS =
      """
      {
        "post_commands": [
          {"id": "log", "command": "log", "execution_policy": "on_complete",
           "execute_as": "console"},
          {"id": "pay", "command": "pay", "execution_policy": "on_complete",
           "execute_as": "console"},
          {"id": "later", "command": "pay", "execution_policy": "on_complete",
           "execute_as": "console", "delay_ticks": 60}
        ]
      }
      """;

  @TempDir Path folder;
  private ServerMock server;
  private CommandPrompter plugin;
  private TestProxy proxy;
  private TestPlayerMock ann;
  private TestProxy.Person person;
  private final List<String> ran = new ArrayList<>();

  @BeforeEach
  void start() throws Exception {
    server = MockBukkit.mock(new QueuedServerMock());
    plugin = RealPlugin.enable(RealPlugin.load(server, Map.of("presets.json", PRESETS)));
    proxy = new TestProxy(plugin, folder);
    proxy.command("server", (who, line) -> proxy.send(who, line.split(" ")[1]));
    for (var label : List.of("note", "log", "pay", "pity")) own(label);

    ann = new QueuedPlayerMock(server, "Ann");
    server.addPlayer(ann);
    ann.addAttachment(plugin, "promptpaper.use", true);
    ann.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);
    person = proxy.join(ann);
    proxy.lag = () -> 1;
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  private void own(String name) {
    server
        .getCommandMap()
        .register(
            "test",
            new Command(name) {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                return ran.add(name + " " + sender.getName());
              }
            });
  }

  private void pass(int ticks) {
    server.getScheduler().performTicks(ticks);
  }

  /** Ann types a command for the proxy that takes them to the lobby, and answers its prompt. */
  private void finish(String afterwards) {
    finish(afterwards, UnaryOperator.identity());
  }

  private void finish(String afterwards, UnaryOperator<byte[]> accepted) {
    assertTrue(proxy.type(ann, "server <Where to?> " + afterwards));
    pass(5);
    while (ann.nextMessage() != null) {}
    proxy.toHere = accepted;
    plugin.getScreenManager().handleChatInput(ann, "lobby");
  }

  /** The same, but their client stops reading when the proxy has accepted the command. */
  private void finishAndGoTakes(int ticks) {
    finish(
        "<!note> <!!pity>",
        accepted -> {
          proxy.toHere = UnaryOperator.identity();
          proxy.stall(person, ticks);
          return accepted;
        });
  }

  private void assertHeard(String text) {
    var heard = ann.nextMessage();
    assertTrue(heard != null && heard.contains(text), heard);
  }

  @Test
  void whatBelongsToTheCommandRunsBeforeThePlayerLeaves() {
    // The two from the console take a tick each.
    finish("<!@log> <!@pay> <!note> <!!pity>");
    pass(20);
    assertEquals(List.of("Ann: server lobby"), proxy.ran);
    assertEquals(List.of("log CONSOLE", "pay CONSOLE", "note Ann"), ran);
    assertEquals("lobby", person.server());
  }

  /** As when a plugin on this server cancels it. */
  @Test
  void whatBelongsToTheCommandDoesNotRunWhenAnotherPluginOnTheProxyCancelsIt() {
    proxy.others = line -> CompletableFuture.completedFuture(null);
    finish("<!note> <!!pity>");
    pass(20);
    assertEquals(List.of(), proxy.ran);
    assertEquals(List.of("pity Ann"), ran);
    assertNull(ann.nextMessage());
    assertEquals(TestProxy.HERE, person.server());
  }

  /** The proxy has told the player why. */
  @Test
  void whatBelongsToTheCommandDoesNotRunWhenItFails() {
    proxy.works = line -> CompletableFuture.completedFuture(false);
    finish("<!note> <!!pity>");
    pass(20);
    assertEquals(List.of("Ann: server lobby"), proxy.ran);
    assertEquals(List.of("pity Ann"), ran);
    assertNull(ann.nextMessage());
  }

  /** Such as one with a colour in it. It goes back to the proxy, and nothing here belongs to it. */
  @Test
  void nobodyIsKeptForALineWithoutAPrompt() {
    assertTrue(proxy.type(ann, "server lobby <red>now"));
    pass(20);
    assertEquals(List.of("Ann: server lobby <red>now"), proxy.ran);
    assertEquals("lobby", person.server());
  }

  @Test
  void aPlayerWhoChoosesAnotherServerMeanwhileGoesOnlyThere() {
    finish("<!@log> <!@pay> <!note>");
    pass(3);
    assertEquals(List.of("Ann: server lobby"), proxy.ran);
    assertEquals(TestProxy.HERE, person.server());
    assertTrue(proxy.type(ann, "server games"));
    pass(20);
    assertEquals(List.of("log CONSOLE", "pay CONSOLE", "note Ann"), ran);
    assertEquals("games", person.server());
  }

  @Test
  void nobodyIsKeptForADelay() {
    finish("<!@log> <!@later> <!note>");
    pass(20);
    assertEquals("lobby", person.server());
    pass(100);
    assertEquals(List.of("log CONSOLE"), ran, "the rest was for a player on this server");
  }

  @Test
  void aCommandThatIsToldToGoAfterThreeSecondsDoesNotRun() {
    finishAndGoTakes(70);
    pass(60);
    assertEquals(List.of(), ran, "nobody knows yet");
    pass(20);
    assertHeard("did not run");
    assertEquals(List.of("pity Ann"), ran);
    pass(200);
    assertEquals(List.of(), proxy.ran);
    assertEquals(List.of("pity Ann"), ran);
  }

  @Test
  void aCommandWithoutAWordFromTheProxyRunsNeitherListAndNeverRunsLater() {
    finishAndGoTakes(150);
    pass(110);
    assertHeard("may not have run");
    assertEquals(List.of(), ran);
    pass(200);
    assertEquals(List.of(), proxy.ran);
    assertEquals(List.of(), ran);
  }

  @Test
  void aPlayerWhoGoesElsewhereMeanwhileTakesTheWordWithThem() {
    finishAndGoTakes(150);
    pass(20);
    proxy.move(person, "games");
    pass(200);
    assertEquals(List.of(), proxy.ran);
    assertEquals(List.of(), ran);
    assertEquals("games", person.server());
  }
}

package dev.cyr1en.promptpaper.execution.postaction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.SharedFile;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptpaper.util.Scheduler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.ArgumentCaptor;

/** Shared commands that another server asks this one to run, and everything that is refused. */
class OrdersFromNetworkTest extends MockBukkitTest {
  private static final String FILE =
      """
      {
        "post_commands": [
          {"id": "give", "command": "/give {0} diamond {1}", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "{0.server}"},
          {"id": "later", "command": "give {0} later", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "{0.server}", "delay_ticks": 20},
          {"id": "any", "command": "give {0}", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "{0.server}", "allow_args": true},
          {"id": "rank", "command": "give {0} %rank%", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "{0.server}"},
          {"id": "vip", "command": "give {player} vip", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "{0.server}"},
          {"id": "odd", "command": "give {-0} vip", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "{0.server}"},
          {"id": "unknown", "command": "nosuchcommand", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "{0.server}"},
          {"id": "proxy", "command": "give proxy", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "proxy"},
          {"id": "local", "command": "give local", "execution_policy": "on_complete",
           "execute_as": "console"}
        ]
      }
      """;

  @TempDir Path folder;
  private PresetRegistry presets;
  private PluginLogger log;
  private PlayerMock bob;
  private final List<String> ran = new ArrayList<>();

  @BeforeEach
  void shareCommands() throws Exception {
    log = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(log);
    presets = new PresetRegistry(folder.resolve("presets.json").toFile(), null);
    SharedFile.use(presets, FILE);
    when(plugin.getPresetRegistry()).thenReturn(presets);
    new OrdersFromNetwork(plugin).register();
    bob = createPlayer("Bob");
    server
        .getCommandMap()
        .register(
            "test",
            new Command("give") {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                assertInstanceOf(ConsoleCommandSender.class, sender);
                ran.add(String.join(" ", args));
                return true;
              }
            });
  }

  /** Orders a command as this server knows it. */
  private void order(String path, String... values) {
    orderAs(hash(path), path, values);
  }

  private String hash(String path) {
    var action = presets.shared().elsewhere().get(path);
    if (action == null) return "0".repeat(64);
    var command = action.command().source();
    return action
        .runOn()
        .hash(action.executeAs(), !action.allowArgs(), action.delayTicks(), command);
  }

  private void orderAs(String hash, String path, String... values) {
    network.receive(bob, new Message.ActionsHere(path, hash, "Ann", List.of(values)));
  }

  private void assertRefused(String reason) {
    assertEquals(List.of(), ran);
    verify(log)
        .warn(argThat((String text) -> text.contains("started by Ann") && text.contains(reason)));
    verify(log, never()).info(contains("Running"));
  }

  @Test
  void aSharedCommandRunsAsConsoleAndTheLogSaysWhoStartedIt() {
    order("post_commands/give", "Bob", "5");

    assertEquals(List.of("Bob diamond 5"), ran);
    verify(log).info("Running the shared command post_commands/give, started by Ann");
  }

  /** Until then, the player could have moved on. */
  @Test
  void theProxyHasWaitedForTheDelayAlready() {
    order("post_commands/later", "Bob");
    assertEquals(List.of("Bob later"), ran);
  }

  @Test
  void aCommandForSomeoneWhoLeavesInTheLastMomentIsRefused() {
    var next = mock(Scheduler.class);
    when(plugin.getScheduler()).thenReturn(next);
    order("post_commands/give", "Bob", "5");
    bob.disconnect();
    var task = ArgumentCaptor.forClass(Runnable.class);
    verify(next).runSync(task.capture());
    task.getValue().run();

    assertEquals(List.of(), ran);
    verify(log).warn(contains("has just left this server"));
  }

  @Test
  void aValueStaysTheTextItIs() {
    order("post_commands/rank", "{1}", "%x% {0} \\{0\\} two words");

    assertEquals(List.of("{1} %x% {0} \\{0\\} two words"), ran);
  }

  @Test
  void theServersOwnPresetDoesNotHideTheSharedCommand() throws Exception {
    Files.writeString(
        folder.resolve("presets.json"),
        "{\"prompts\":[{\"type\":\"chat\",\"id\":\"give\",\"prompt_text\":\"x\",\"cancel\":{\"message\":\"m\",\"hover_message\":\"h\"}}]}");
    presets.reload();

    order("post_commands/give", "Bob", "5");

    assertEquals(List.of("Bob diamond 5"), ran);
  }

  /** Its copy may be older than the proxy's, for example because it cannot use the new one. */
  @Test
  void aCommandThatIsNotTheSameHereIsRefused() {
    orderAs(hash("post_commands/later"), "post_commands/give", "Bob", "5");

    assertRefused("says something else there");
  }

  @Test
  void aServerWithoutSharedPresetsRunsNothing() throws Exception {
    var hash = hash("post_commands/give");
    SharedFile.use(presets, "");

    orderAs(hash, "post_commands/give", "Bob", "5");

    assertRefused("no such command");
  }

  @Test
  void aPathThatIsNotInTheFileIsRefused() {
    order("post_commands/op", "Bob");

    assertRefused("post_commands/op");
  }

  @Test
  void aCommandForTheProxyIsRefused() {
    order("post_commands/proxy");

    assertRefused("post_commands/proxy");
  }

  @Test
  void aCommandWithoutRunOnIsRefused() {
    order("post_commands/local");

    assertRefused("post_commands/local");
  }

  @Test
  void tooFewOrTooManyValuesAreRefused() {
    order("post_commands/give", "Bob");
    assertRefused("not 1");
    order("post_commands/give", "Bob", "5", "6");
    assertRefused("not 3");
  }

  @Test
  void anAnswerThatIsNotASingleArgumentIsRefused() {
    for (var answer : List.of("5 6", "@a", "", "\u00A0")) {
      clearInvocations(log);
      order("post_commands/give", "Bob", answer);
      assertRefused("single argument");
    }
  }

  @Test
  void aMadeUpPlayerNameCannotAddArguments() {
    for (var name : List.of("Eve permission set * true --", "@a", "")) {
      clearInvocations(log);
      order("post_commands/vip", name);
      assertRefused("single argument");
    }
    order("post_commands/vip", "Eve");
    assertEquals(List.of("Eve vip"), ran);
  }

  /** Paper reads this as the first answer. */
  @Test
  void anUnusualWayToWriteAnAnswerIsHeldToOneArgumentToo() {
    order("post_commands/odd", "Eve permission set");

    assertRefused("single argument");
  }

  @Test
  void aPlaceholderValueMayHaveSpaces() {
    order("post_commands/rank", "Bob", "Head Admin");

    assertEquals(List.of("Bob Head Admin"), ran);
  }

  @Test
  void aCommandThatGetsTooLongIsRefused() {
    order("post_commands/any", "x".repeat(4_096));

    assertRefused("too long");
  }

  @Test
  void allowArgsLetsSeveralWordsThrough() {
    order("post_commands/any", "@a diamond 64");

    assertEquals(List.of("@a diamond 64"), ran);
  }

  @Test
  void controlCharactersAreRefusedAndNeverLogged() {
    network.receive(
        bob,
        new Message.ActionsHere(
            "post_commands/any", hash("post_commands/any"), "Ann\nfake", List.of("x\ny")));

    assertEquals(List.of(), ran);
    verify(log)
        .warn(
            argThat((String text) -> text.contains("control characters") && !text.contains("\n")));
  }

  @Test
  void aCommandThisServerDoesNotKnowIsReported() {
    order("post_commands/unknown");

    verify(log).warn(contains("does not know the command"));
  }
}

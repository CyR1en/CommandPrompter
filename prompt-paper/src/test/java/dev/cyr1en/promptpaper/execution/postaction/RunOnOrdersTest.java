package dev.cyr1en.promptpaper.execution.postaction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.DispatchTarget;
import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.logic.transform.TemplateCompiler;
import dev.cyr1en.promptcore.plan.ExecutionPlanDefinition;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.coordinator.PreDispatchGateResult;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchErrorKind;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchOutcome;
import dev.cyr1en.promptpaper.execution.postaction.template.PapiReferenceResolver;
import dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.SharedFile;
import dev.cyr1en.promptpaper.util.PluginLogger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;
import org.bukkit.permissions.PermissionAttachment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** Commands with a {@code run_on}: what leaves this server, when, and what the console learns. */
class RunOnOrdersTest extends MockBukkitTest {
  private static final String CONSOLE = ",\"execute_as\":\"console\"";
  private static final String PROXY = CONSOLE + ",\"run_on\":\"proxy\"";
  private static final String PICKED = CONSOLE + ",\"run_on\":\"{0.server}\"";

  @TempDir Path folder;
  private PresetRegistry presets;
  private PluginLogger log;
  private PlayerMock player;
  private PermissionAttachment console;
  private Map<Integer, PickedPlayer> picks = Map.of();
  private Function<String, String> placeholders = token -> null;
  private DispatchOutcome outcome = DispatchOutcome.success();

  /** What happened, in order: the command, each local action, and each message with orders. */
  private final List<String> events = new ArrayList<>();

  /** The orders that went along with the command. */
  private Message.Orders withCommand;

  @BeforeEach
  void startServer() {
    log = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(log);
    presets = new PresetRegistry(folder.resolve("presets.json").toFile(), null);
    player = createPlayer("Ann");
    console = player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);
    network.answer(Message.Actions.class, this::accept);
  }

  private Message.Reply accept(Message.Actions actions) {
    events.add("orders");
    return new Message.ActionsResult(actions.request(), Message.Outcome.ACCEPTED, "");
  }

  private void share(String file) throws Exception {
    SharedFile.use(presets, file);
    network.link(
        player,
        new Message.Hello("lobby", player.getUniqueId(), presets.shared().hash(), List.of()));
  }

  private void sharePosts(String... posts) throws Exception {
    share("{\"post_commands\":[" + String.join(",", posts) + "]}");
  }

  private static String post(String id, String command, String more) {
    return post(id, "on_complete", command, more);
  }

  private static String post(String id, String policy, String command, String more) {
    return "{\"id\":\"%s\",\"command\":\"%s\",\"execution_policy\":\"%s\"%s}"
        .formatted(id, command, policy, more);
  }

  /** Whether the player leaves while the command runs. */
  private boolean leaves;

  private boolean present = true;

  private ExecutionCoordinator coordinator() {
    return new ExecutionCoordinator(
        plugin,
        new PromptEngine(plugin, scheduler, null, new ExecutionRegistry()),
        new ExecutionRegistry(),
        (request, callback) -> {
          events.add("command");
          withCommand = request.orders();
          present = !leaves;
          callback.onComplete(outcome);
        },
        (request, callback) -> {
          events.add(request.command());
          callback.onComplete(DispatchOutcome.success());
        },
        (p, instance, spec, index, callback) ->
            callback.onResult(
                PreDispatchGateResult.denied(
                    instance
                        .getInputCompletion()
                        .capturedPresetSnapshot()
                        .getApprovalGate("gate")
                        .orElseThrow()
                        .onDenyAction())),
        null,
        p -> PapiReferenceResolver.fromFunction(placeholders),
        p -> (task, retired) -> (present ? task : retired).run());
  }

  private InputCompletion completion(
      PresetSnapshot snapshot,
      List<String> answers,
      List<PreDispatchGateSpec> gates,
      boolean onCancel,
      String... posts) {
    return new InputCompletion(
            player.getUniqueId(),
            1L,
            1L,
            answers,
            "pay",
            new ExecutionPlanDefinition(TemplateCompiler.compile("pay"), gates, List.of()),
            snapshot,
            DispatchContextSnapshot.player(),
            Stream.of(posts)
                .map(
                    id ->
                        new PostCommandMeta(
                            id, new int[0], 0, onCancel, DispatchTarget.PLAYER, true))
                .toList())
        .withPickedPlayers(picks);
  }

  private void run(List<String> answers, String... posts) {
    coordinator()
        .coordinate(player, completion(presets.snapshot(), answers, List.of(), false, posts));
  }

  /** What the proxy calls this console command, which it runs itself at once. */
  private static Message.Order order(String path, String command, String... values) {
    var hash = Message.Order.hashOf("proxy", true, true, 0, command);
    return new Message.Order(path, hash, null, List.of(values));
  }

  private List<Message.Order> sentAfterwards() {
    return network.sent(Message.Actions.class).stream()
        .flatMap(actions -> actions.orders().list().stream())
        .toList();
  }

  private void assertSkipped(String what, String reason) {
    verify(log)
        .warn(
            argThat(
                (String text) ->
                    text.contains(what + " did not run for Ann") && text.contains(reason)));
  }

  // ---- With the command, or after it ------------------------------------------------------------

  @Test
  void ordersGoAlongWithTheCommandAndAreNotSentAgain() throws Exception {
    sharePosts(post("log", "log {0} by {player}", PROXY));
    outcome = DispatchOutcome.successElsewhere(() -> {});

    run(List.of("Bob"), "log");

    assertEquals(
        List.of(order("post_commands/log", "log {0} by {player}", "Bob", "Ann")),
        withCommand.list());
    assertEquals(List.of("command"), events);
  }

  @Test
  void ordersAreSentWhenTheCommandRanHere() throws Exception {
    sharePosts(
        post("first", "say one", CONSOLE),
        post("log", "log {0}", PROXY),
        post("last", "say two", CONSOLE));

    run(List.of("Bob"), "first", "log", "last");

    assertEquals(List.of("command", "orders", "say one", "say two"), events);
    assertEquals(withCommand.list(), sentAfterwards());
    verify(log, never()).warn(contains("did not run"));
  }

  @Test
  void aFailedCommandSendsNothing() throws Exception {
    sharePosts(post("log", "log {0}", PROXY));
    outcome = DispatchOutcome.failure(DispatchErrorKind.DISPATCH_RETURNED_FALSE, "no");

    run(List.of("Bob"), "log");

    assertEquals(List.of("command"), events);
  }

  @Test
  void aServerWithoutSharedPresetsSendsNothing() {
    network.link(player, "lobby");

    run(List.of("Bob"));

    assertTrue(withCommand.isEmpty());
    assertEquals(List.of("command"), events);
  }

  @Test
  void aCancelledPromptSendsItsOrders() throws Exception {
    sharePosts(post("gone", "on_cancel", "log {player} left", PROXY));

    coordinator()
        .coordinateCancellation(
            player, completion(presets.snapshot(), List.of(), List.of(), true, "gone"));

    assertEquals(List.of("orders"), events);
    assertEquals(
        List.of(order("post_commands/gone", "log {player} left", "Ann")), sentAfterwards());
  }

  @Test
  void aDeniedApprovalSendsItsOrder() throws Exception {
    share(
        "{\"approval_gates\":[{\"id\":\"gate\",\"target\":\"{0}\",\"message\":\"ok?\",\"on_deny\":"
            + "{\"command\":\"log {0} said no\""
            + PROXY
            + "}}]}");

    coordinator()
        .coordinate(
            player,
            completion(
                presets.snapshot(),
                List.of("Bob"),
                List.of(new PreDispatchGateSpec.Approval("gate")),
                false));

    assertEquals(List.of("orders"), events);
    assertEquals(
        List.of(order("approval_gates/gate/on_deny", "log {0} said no", "Bob")), sentAfterwards());
  }

  // ---- What an order says -----------------------------------------------------------------------

  @Test
  void everyGapGetsItsFinishedValue() throws Exception {
    sharePosts(post("log", "log {0:upper} {player} %rank% {0}{1}", PROXY));
    placeholders = Map.of("rank", "head {0} admin")::get;

    run(List.of("Bob", "5"), "log");

    assertEquals(
        List.of("BOB", "Ann", "head {0} admin", "Bob", "5"),
        withCommand.list().getFirst().values());
  }

  @Test
  void theServerOfAPickedPlayerIsNamedByWhoWasPicked() throws Exception {
    var bob = new PickedPlayer(UUID.randomUUID(), "Bob", "survival");
    picks = Map.of(0, bob);
    sharePosts(post("give", "give {0} diamond", PICKED + ",\"delay_ticks\":20"));

    run(List.of("Bob"), "give");

    var hash = Message.Order.hashOf("{0.server}", true, true, 20, "give {0} diamond");
    assertEquals(
        List.of(new Message.Order("post_commands/give", hash, bob.id(), List.of("Bob"))),
        withCommand.list());
  }

  private static String conditional(String branch, String more) {
    return "\"%s\":{\"command\":\"say %s\"%s}".formatted(branch, branch, more);
  }

  @Test
  void aConditionSendsOnlyTheBranchThatApplies() throws Exception {
    share(
        "{\"conditional_post_commands\":[{\"id\":\"c\",\"condition\":\"{0} == 1\","
            + "\"execution_policy\":\"on_complete\","
            + conditional("if_true", PROXY)
            + ","
            + conditional("if_false", CONSOLE)
            + "}]}");

    run(List.of("1"), "c");
    assertEquals(
        List.of("conditional_post_commands/c/if_true"),
        withCommand.list().stream().map(Message.Order::path).toList());
    assertEquals(List.of("command", "orders"), events);

    events.clear();
    run(List.of("2"), "c");
    assertTrue(withCommand.isEmpty());
    assertEquals(List.of("command", "say if_false"), events);
  }

  @Test
  void aConditionThatChangesMeanwhileStillRunsOneBranch() throws Exception {
    share(
        "{\"conditional_post_commands\":[{\"id\":\"c\",\"condition\":\"%balance% == 1\","
            + "\"execution_policy\":\"on_complete\","
            + conditional("if_true", PROXY)
            + ","
            + conditional("if_false", CONSOLE)
            + "}]}");
    var balance = new AtomicInteger();
    placeholders = token -> String.valueOf(balance.incrementAndGet());

    run(List.of(), "c");

    assertEquals(List.of("command", "orders"), events);
  }

  // ---- Orders that cannot be made ---------------------------------------------------------------

  /** The command runs in any case, and so do the other orders. */
  private void assertLeftOut(String bad, List<String> answers, String reason) throws Exception {
    sharePosts(bad, post("good", "say good", ",\"execute_as\":\"player\",\"run_on\":\"proxy\""));

    run(answers, "bad", "good");

    assertEquals(
        List.of("post_commands/good"),
        withCommand.list().stream().map(Message.Order::path).toList());
    assertEquals(List.of("command", "orders"), events);
    assertSkipped("bad", reason);
  }

  @Test
  void aNameThatWasTypedIsNotAPickedPlayer() throws Exception {
    assertLeftOut(post("bad", "give {0} diamond", PICKED), List.of("Bob"), "not picked");
  }

  @Test
  void aPlayerWithoutThePermissionStartsNoConsoleCommand() throws Exception {
    console.remove();
    sharePosts(post("gone", "on_cancel", "log it", PROXY), post("log", "log it", PROXY));

    coordinator()
        .coordinateCancellation(
            player, completion(presets.snapshot(), List.of(), List.of(), true, "gone"));
    assertSkipped("gone", ActionProvenance.CONSOLE_PERMISSION);

    run(List.of(), "log");
    assertEquals(List.of(), events, "as without run_on, the command itself is refused");
  }

  @Test
  void anAnswerWithSeveralWordsStaysOutOfAConsoleCommand() throws Exception {
    assertLeftOut(post("bad", "log {0}", PROXY), List.of("Bob 64"), "single argument");
  }

  @Test
  void anAnswerThatATransformerEmptiesStaysOutOfAConsoleCommand() throws Exception {
    assertLeftOut(
        post("bad", "log {0:stripcolor} 5", PROXY), List.of("\u00A7a"), "single argument");
  }

  // The proxy would refuse such an order, and the player's command along with it.

  @Test
  void aCommandThatGetsTooLongIsLeftOut() throws Exception {
    placeholders = token -> "x".repeat(1_000);

    assertLeftOut(post("bad", "log %a%%b%%c%%d%%e%", PROXY), List.of(), "too long");
  }

  @Test
  void aPlaceholderValueWithControlCharactersIsLeftOut() throws Exception {
    placeholders = token -> "a\u0085b";

    assertLeftOut(post("bad", "log %a%", PROXY), List.of(), "control characters");
  }

  @Test
  void aPlayerNameWithASpaceStaysOutOfAConsoleCommand() throws Exception {
    player.setName("Ann B");
    sharePosts(post("log", "log {player}", PROXY));

    run(List.of(), "log");

    assertTrue(withCommand.isEmpty());
    verify(log).warn(contains("single argument"));
  }

  @Test
  void allowArgsLetsSeveralWordsThrough() throws Exception {
    sharePosts(post("log", "log {0}", PROXY + ",\"allow_args\":true"));

    run(List.of("two words"), "log");

    assertEquals(List.of("two words"), withCommand.list().getFirst().values());
  }

  /** The proxy leaves out what is not the same any more, and only that. */
  @Test
  void aPromptThatWasOpenWhileTheFileChangedOrdersWhatItStartedWith() throws Exception {
    sharePosts(post("log", "log {0}", PROXY), post("local", "say old", CONSOLE));
    var before = presets.snapshot();
    sharePosts(post("log", "ban {0}", PROXY), post("local", "say new", CONSOLE));

    coordinator()
        .coordinate(player, completion(before, List.of("Bob"), List.of(), false, "log", "local"));

    assertEquals(List.of(order("post_commands/log", "log {0}", "Bob")), withCommand.list());
    assertEquals(List.of("command", "orders", "say old"), events);
  }

  // ---- Orders that nobody took ------------------------------------------------------------------

  @Test
  void theConsoleLearnsWhichOrdersTheProxyRefusedAndWhy() throws Exception {
    sharePosts(post("a", "say a", PROXY), post("b", "say b", PROXY));
    network.answer(
        Message.Actions.class,
        actions ->
            new Message.ActionsResult(
                actions.request(), Message.Outcome.REFUSED, "Bob is\nnot online"));

    run(List.of(), "a", "b");

    verify(log)
        .warn(
            argThat(
                (String text) ->
                    text.contains("post_commands/a, post_commands/b did not run for Ann")
                        && text.contains("the proxy refused")
                        && !text.contains("\n")));
  }

  @Test
  void theConsoleLearnsThatTheProxyDidNotAnswer() throws Exception {
    sharePosts(post("log", "log it", PROXY));
    network.hold(Message.Actions.class);

    run(List.of(), "log");
    verify(log, never()).warn(contains("did not run"));
    network.waiting.getFirst().silence();

    assertSkipped("post_commands/log", "the proxy did not answer");
  }

  @Test
  void theConsoleLearnsThatThereIsNoProxy() throws Exception {
    sharePosts(post("log", "log it", PROXY), post("local", "say hi", CONSOLE));
    network.standing(player, Network.Standing.ABSENT);

    run(List.of(), "log", "local");

    assertEquals(List.of("command", "say hi"), events);
    assertSkipped("post_commands/log", "not linked to a proxy");
  }

  @Test
  void theConsoleLearnsThatThePlayerLeftBeforeTheOrdersWereSent() throws Exception {
    sharePosts(post("log", "log it", PROXY));
    leaves = true;

    run(List.of(), "log");

    assertEquals(List.of("command"), events);
    assertSkipped("post_commands/log", "the player has left");
  }
}

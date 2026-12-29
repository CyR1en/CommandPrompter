package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.config.SnakeYamlDocument;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.listener.ChatPromptListener;
import dev.cyr1en.promptpaper.listener.PlayerCommandListener;
import dev.cyr1en.promptpaper.network.FakeNetwork;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.network.PicksPlayer;
import dev.cyr1en.promptpaper.preset.CancelBehavior;
import dev.cyr1en.promptpaper.preset.ChatPrompt;
import dev.cyr1en.promptpaper.screen.ChatPromptScreen;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.dialog.AnswerEncoding;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import dev.cyr1en.promptpaper.validation.ValidatorSet;
import dev.cyr1en.promptui.ScreenResult;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.ArgumentCaptor;

/** {@code Online-Player} on a network, and everything that can happen while the proxy is asked. */
class NetworkNameCheckTest extends MockBukkitTest {
  private static final class Picker extends CallbackScreen implements PicksPlayer {
    private PickedPlayer picked;

    @Override
    public PickedPlayer picked() {
      return picked;
    }
  }

  @TempDir private Path data;
  private final Set<Player> vanished = new HashSet<>();
  private final AtomicBoolean retired = new AtomicBoolean();
  private boolean asksInChat;
  private ExecutionCoordinator coordinator;
  private PromptEngine engine;
  private ScreenManager screens;
  private PlayerMock player;

  @BeforeEach
  void setUpManager() throws Exception {
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    when(i18n.get(eq("network.check.no_answer"), any(Player.class)))
        .thenReturn(Component.text("No answer."));
    hooks.replace(VanishProvider.class, vanished::contains);
    var heads = new HeadCache(plugin, scheduler);
    when(plugin.getHeadCache()).thenReturn(heads);
    var file = data.resolve("prompt-config.yml");
    Files.writeString(
        file,
        """
        Input-Validation:
          Follows: {Alias: online, Online-Player: true, Err-Message: Not online}
          Network: {Alias: network, Online-Player: network, Err-Message: Not online}
          Short: {Alias: short, Online-Player: network, Regex: '^.{1,4}$', Err-Message: Wrong}
        """);
    validators =
        ValidatorSet.read(new SnakeYamlDocument(file.toFile()), new JsRuntime(), warning -> {});

    engine = new PromptEngine(plugin, scheduler, null);
    when(plugin.getEngine()).thenReturn(engine);
    coordinator = mock(ExecutionCoordinator.class);
    screens =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            (p, tag, context) ->
                asksInChat
                    ? new ChatPromptScreen(
                        plugin,
                        p,
                        new ChatPrompt(
                            "chat", "who", "Who?", new CancelBehavior(false, "", false, ""), true))
                    : new Picker(),
            p ->
                (task, onRetired) -> {
                  if (retired.get()) onRetired.run();
                  else task.run();
                },
            null,
            coordinator);
    registerPromptHandlers(screens);
    player = createPlayer("Ann");
  }

  private CallbackScreen screen() {
    return CallbackScreen.current(screens, player);
  }

  private void start(String line, CommandOrigin origin) {
    screens.startSession(player, line, origin);
    assertNotNull(screen(), "the prompt must be open");
  }

  private void answer(String text) {
    screen().deliver(ScreenResult.answer(text));
    performOneTick();
  }

  private static Message.ConfirmResult found(Message.Confirm asked, String name) {
    var found = name == null ? null : new Message.ConfirmResult.Found(UUID.randomUUID(), name, "x");
    return new Message.ConfirmResult(asked.request(), found);
  }

  private void onTheNetwork(String... names) {
    var known = Set.of(names);
    network.answer(
        Message.Confirm.class,
        asked -> found(asked, known.contains(asked.target()) ? asked.target() : null));
  }

  private List<String> asked() {
    return network.sent(Message.Confirm.class).stream().map(Message.Confirm::target).toList();
  }

  private void assertRan(String command) {
    var completion = ArgumentCaptor.forClass(InputCompletion.class);
    verify(coordinator).coordinate(same(player), completion.capture(), any());
    assertEquals(command, completion.getValue().assembledCommand());
  }

  private void assertRejected(String message) {
    verify(coordinator, never()).coordinate(any(), any(), any());
    assertEquals(message, player.nextMessage());
    assertTrue(engine.hasActiveSession(player));
    assertNotNull(screen(), "the prompt must be open again");
  }

  // ---- Who counts as online -----------------------------------------------------------------

  @Test
  void trueCountsTheNetworkInALineFromTheProxy() {
    network.link(player, "lobby");
    onTheNetwork("Bob");
    start("msg <Who? -iv:online>", CommandOrigin.PROXY);
    answer("Bob");

    assertRan("msg Bob");
    assertEquals(List.of("Bob"), asked());
  }

  @ParameterizedTest
  @EnumSource(
      value = CommandOrigin.class,
      names = {"SERVER", "DELEGATE"})
  void trueCountsThisServerInEveryOtherLine(CommandOrigin origin) {
    network.link(player, "lobby");
    onTheNetwork("Bob");
    start("msg <Who? -iv:online>", origin);
    answer("Bob");

    assertRejected("Not online");
    assertEquals(List.of(), asked());
  }

  @Test
  void networkCountsTheNetworkInAServerCommand() {
    network.link(player, "lobby");
    onTheNetwork("Bob");
    start("msg <Who? -iv:network>", CommandOrigin.SERVER);
    answer("Bob");

    assertRan("msg Bob");
  }

  @Test
  void networkCountsThisServerWithoutAProxy() {
    createPlayer("Bob");
    start("msg <Who? -iv:network>", CommandOrigin.SERVER);
    answer("Carl");
    assertRejected("Not online");

    answer("Bob");
    assertRan("msg Bob");
    assertEquals(List.of(), asked());
  }

  @Test
  void aNameIsFoundInAnyCase() {
    network.link(player, "lobby");
    network.answer(Message.Confirm.class, asked -> found(asked, "Bob"));
    start("msg <Who? -iv:network>", CommandOrigin.SERVER);
    answer("bob");

    assertRan("msg bob");
  }

  @Test
  void aNameNobodyHasIsRejected() {
    network.link(player, "lobby");
    onTheNetwork();
    start("msg <Who? -iv:network>", CommandOrigin.SERVER);
    answer("Bob");

    assertRejected("Not online");
  }

  @Test
  void aNameWhoseServerIsSilentIsNotSaidToBeOffline() {
    network.link(player, "lobby");
    network.answer(Message.Confirm.class, asked -> Message.ConfirmResult.noAnswer(asked.request()));
    start("msg <Who? -iv:network>", CommandOrigin.SERVER);
    answer("Bob");

    assertRejected("No answer.");
  }

  @Test
  void aUuidIsNotAName() {
    network.link(player, "lobby");
    network.answer(Message.Confirm.class, asked -> found(asked, "Bob"));
    start("msg <Who? -iv:network>", CommandOrigin.SERVER);
    answer(UUID.randomUUID().toString());

    assertRejected("Not online");
  }

  @Test
  void aPlayerOnThisServerIsCheckedHere() {
    network.link(player, "lobby");
    onTheNetwork();
    createPlayer("Bob");
    start("msg <Who? -iv:online>", CommandOrigin.PROXY);
    answer("Bob");

    assertRan("msg Bob");
    assertEquals(List.of(), asked());
  }

  /** The proxy may not have heard of the vanishing yet. */
  @Test
  void aVanishedPlayerOnThisServerIsRejectedWhateverTheProxySays() {
    network.link(player, "lobby");
    onTheNetwork("Carl");
    vanished.add(createPlayer("Carl"));
    start("msg <Who? -iv:online>", CommandOrigin.PROXY);
    answer("Carl");

    assertRejected("Not online");
  }

  /** Otherwise a client that keeps the proxy silent could tell the two apart. */
  @ParameterizedTest
  @ValueSource(strings = {"Carl", "carl", "Nobody"})
  void aVanishedPlayerOnThisServerIsAskedAboutLikeSomeoneOffline(String name) {
    network.link(player, "lobby");
    vanished.add(createPlayer("Carl"));
    start("msg <Who? -iv:online>", CommandOrigin.PROXY);
    answer(name);
    assertEquals(List.of(name), asked());
    assertNull(player.nextMessage());

    network.waiting.getFirst().silence();
    performOneTick();
    assertRejected("No answer.");
  }

  @Test
  void theOtherRulesOfAValidatorStillApply() {
    network.link(player, "lobby");
    onTheNetwork("Robert");
    start("msg <Who? -iv:short>", CommandOrigin.SERVER);
    answer("Robert");

    assertRejected("Wrong");
  }

  @Test
  void aPickedNameIsNotLookedUpAgain() {
    network.link(player, "lobby");
    start("msg <Who? -iv:online>", CommandOrigin.PROXY);
    ((Picker) screen()).picked = new PickedPlayer(UUID.randomUUID(), "Bob", "pvp");
    answer("Bob");

    assertRan("msg Bob");
    assertEquals(List.of(), asked());
  }

  @Test
  void eachFieldOfADialogIsCheckedByItsOwnRule() {
    network.link(player, "lobby");
    onTheNetwork("Bob");
    var line = "msg <d:text:One -field-iv:network && d:text:Two -field-iv:online>";
    start(line, CommandOrigin.SERVER);
    answer(AnswerEncoding.encode(List.of("Bob", "Bob")));

    verify(coordinator, never()).coordinate(any(), any(), any());
    assertNotNull(screen());
    assertEquals(List.of("Bob"), asked());
  }

  @Test
  void theFieldsOfADialogAreLookedUpTogether() {
    network.link(player, "lobby");
    onTheNetwork("Bob", "Carl");
    var line = "msg <d:text:One -field-iv:network && d:text:Two -field-iv:network>";
    start(line, CommandOrigin.SERVER);
    answer(AnswerEncoding.encode(List.of("Bob", "Carl")));

    assertRan("msg Bob Carl");
    assertEquals(Set.of("Bob", "Carl"), Set.copyOf(asked()));
  }

  // ---- While the proxy is asked -------------------------------------------------------------

  private FakeNetwork.Waiting waitForBob() {
    network.link(player, "lobby");
    start("msg <Who? -iv:network> <What?>", CommandOrigin.SERVER);
    answer("Bob");
    var asked = network.waiting.getFirst();
    assertEquals(Network.REPLY, asked.limit);
    assertNull(screen());
    return asked;
  }

  private void letIn(FakeNetwork.Waiting asked) {
    asked.answer(found((Message.Confirm) asked.question, "Bob"));
    performOneTick();
  }

  private List<String> answers() {
    return engine.getSession(player).orElseThrow().answers();
  }

  @Test
  void theNextPromptOpensWhenTheAnswerArrives() {
    var asked = waitForBob();
    assertEquals(List.of(), answers());
    letIn(asked);

    assertEquals(List.of("Bob"), answers());
    answer("hi");
    assertRan("msg Bob hi");
  }

  private boolean mayRun(String command) {
    var event = new PlayerCommandPreprocessEvent(player, command);
    new PlayerCommandListener(plugin, screens, engine).onPlayerCommand(event);
    return !event.isCancelled();
  }

  private boolean staysPrivate(String text) {
    var message = Component.text(text);
    var event =
        new AsyncChatEvent(
            true,
            player,
            Set.of(player),
            ChatRenderer.defaultRenderer(),
            message,
            message,
            SignedMessage.system(text, message));
    new ChatPromptListener(plugin, screens).onPlayerChat(event);
    performOneTick();
    return event.isCancelled();
  }

  @Test
  void otherCommandsStayBlocked() {
    when(config.allowedWhileInPrompt()).thenReturn(List.of("msg"));
    waitForBob();
    assertTrue(screens.hasActiveScreen(player));
    assertFalse(mayRun("/spawn"));
    assertTrue(mayRun("/msg Carl hi"));

    screens.cancelAll(player);
    assertFalse(screens.hasActiveScreen(player));
    assertTrue(mayRun("/spawn"));
  }

  @Test
  void chatStaysPrivateAfterAnAnswerInChat() {
    asksInChat = true;
    network.link(player, "lobby");
    screens.startSession(player, "msg <Who? -iv:network>", CommandOrigin.SERVER);
    assertTrue(staysPrivate("Bob"));
    assertTrue(staysPrivate("a secret"));
    assertEquals(List.of("Bob"), asked());

    letIn(network.waiting.getFirst());
    assertRan("msg Bob");
    assertFalse(staysPrivate("Hello"));
  }

  @Test
  void chatIsNotTouchedAfterAnAnswerInAMenu() {
    waitForBob();
    assertFalse(staysPrivate("Hello"));
  }

  @Test
  void silenceIsExplainedAndThePromptOpensAgain() {
    waitForBob().silence();
    performOneTick();

    assertRejected("No answer.");
    assertEquals(List.of(), answers());
  }

  @Test
  void nobodyIsSaidToBeOfflineWhenTheLinkEndsMeanwhile() {
    var asked = waitForBob();
    network.standing(player, Network.Standing.ABSENT);
    asked.silence();
    performOneTick();

    assertRejected("No answer.");
  }

  @Test
  void aPlayerWhoCancelsMeanwhileStaysCancelled() {
    var asked = waitForBob();
    screens.cancelAll(player);
    letIn(asked);

    assertFalse(engine.hasActiveSession(player));
    assertNull(screen());
  }

  @Test
  void aPlayerWhoLeavesMeanwhileIsForgotten() {
    var asked = waitForBob();
    player.disconnect();
    asked.silence();
    performOneTick();

    assertFalse(engine.hasActiveSession(player));
    assertNull(screen());
    assertNull(player.nextMessage());
  }

  @Test
  void aPlayerWhoseSchedulerIsGoneIsForgotten() {
    var asked = waitForBob();
    retired.set(true);
    asked.silence();

    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void aSecondAnswerMeanwhileIsDropped() {
    network.link(player, "lobby");
    start("msg <Who? -iv:network> <What?>", CommandOrigin.SERVER);
    var first = screen();
    answer("Bob");
    first.deliver(ScreenResult.answer("Carl"));
    first.deliver(ScreenResult.manualCancel());
    performOneTick();
    assertEquals(List.of("Bob"), asked());

    letIn(network.waiting.getFirst());
    first.deliver(ScreenResult.answer("Dora"));
    performOneTick();
    assertEquals(List.of("Bob"), answers());
  }

  @Test
  void theTimeoutOfTheAnsweredPromptDoesNotEndTheSession() {
    when(config.promptTimeout()).thenReturn(1);
    when(config.showCancelled()).thenReturn(true);
    var asked = waitForBob();
    performTicks(60);
    assertTrue(engine.hasActiveSession(player));

    letIn(asked);
    assertEquals(List.of("Bob"), answers());
    // The next prompt has a time limit of its own.
    performTicks(60);
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void aReloadMeanwhileEndsTheSession() {
    var asked = waitForBob();
    assertTrue(engine.beginReload());
    screens.cancelAll(player, CancellationMode.DISCARD_ONLY, false);
    engine.endReload();
    letIn(asked);

    assertFalse(engine.hasActiveSession(player));
    assertNull(screen());
  }

  @Test
  void aLateAnswerDoesNotTouchTheNextSession() {
    var asked = waitForBob();
    screens.cancelAll(player);
    start("tell <Who? -iv:network>", CommandOrigin.SERVER);
    var next = screen();
    letIn(asked);

    assertSame(next, screen());
    assertEquals(List.of(), answers());
    verify(coordinator, never()).coordinate(any(), any(), any());
  }

  @Test
  void aNewCommandMeanwhileDoesNotReplaceTheSession() {
    var asked = waitForBob();
    screens.startSession(player, "tell <Who?>");
    assertNull(screen());
    assertEquals("You already have an active prompt.", player.nextMessage());

    letIn(asked);
    assertEquals(List.of("Bob"), answers());
  }

  @Test
  void aCancelledDialogStaysCancelledToo() {
    network.link(player, "lobby");
    start("msg <d:text:One -field-iv:network && d:text:Two>", CommandOrigin.SERVER);
    answer(AnswerEncoding.encode(List.of("Bob", "hi")));
    var asked = network.waiting.getFirst();
    screens.cancelAll(player);
    letIn(asked);

    assertFalse(engine.hasActiveSession(player));
    verify(coordinator, never()).coordinate(any(), any(), any());
  }

  @Test
  void aProxyThatNeverGreetsAPlayerWhoJustJoinedIsNotWaitedForTwice() {
    network.standing(player, Network.Standing.JOINING);
    start("msg <Who? -iv:network>", CommandOrigin.SERVER);
    answer("Bob");
    network.standing(player, Network.Standing.ABSENT);
    network.waiting.getFirst().silence();
    performOneTick();

    assertRejected("Not online");
    verify(i18n, never()).get(eq("network.check.no_answer"), any(Player.class));
  }
}

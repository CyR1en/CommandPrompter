package dev.cyr1en.promptpaper.screen.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.ListServers;
import dev.cyr1en.promptnetwork.Message.ServersResult.Row;
import dev.cyr1en.promptpaper.network.Network;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.DialogInstancesProvider;
import io.papermc.paper.registry.data.dialog.action.DialogActionCallback;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;

/** MockBukkit has no dialog builders, so these stand-ins note what the screen gives them. */
class ServerDialogTest extends ServerPromptTest {
  private static final String PRESET =
      """
      {"type": "dialog", "id": "travel", "title": "Travel", "sanitize": true,
       "base": {"inputs": [{"input_type": "server", "label": "Where to?"}]},
       "dialog_type": {"type": "confirmation"}}
      """;

  private MockedStatic<DialogInstancesProvider> builders;
  private MockedStatic<Dialog> dialogs;
  private int shown;

  /** The label of each option of the last drop-down. */
  private final Map<String, Component> options = new LinkedHashMap<>();

  private final List<String> selected = new ArrayList<>();
  private final List<DialogActionCallback> buttons = new ArrayList<>();

  @BeforeEach
  void setUpDialogs() {
    var provider = mock(DialogInstancesProvider.class, (Answer<Object>) this::build);
    builders = mockStatic(DialogInstancesProvider.class);
    builders.when(DialogInstancesProvider::instance).thenReturn(provider);
    dialogs = mockStatic(Dialog.class);
    dialogs
        .when(() -> Dialog.create(any()))
        .thenAnswer(
            call -> {
              shown++;
              return mock(Dialog.class);
            });
  }

  @AfterEach
  void removeDialogs() {
    dialogs.close();
    builders.close();
  }

  private Object build(InvocationOnMock call) {
    switch (call.getMethod().getName()) {
      case "singleOptionEntry" -> {
        options.put(call.getArgument(0), call.getArgument(1));
        if (call.<Boolean>getArgument(2)) selected.add(call.getArgument(0));
      }
      case "register" -> buttons.add(call.getArgument(0));
      default -> {}
    }
    var type = call.getMethod().getReturnType();
    if (type.isInstance(call.getMock())) return call.getMock();
    return type.isInterface() ? mock(type, (Answer<Object>) this::build) : null;
  }

  private void ask() {
    screens.startSession(player, "go <d:server:Where to?> <!!sorry>");
  }

  /** Presses the first button, which confirms, with these values in the inputs. */
  private void confirm(Map<String, String> values) {
    var view = mock(DialogResponseView.class);
    values.forEach((key, value) -> when(view.getText(key)).thenReturn(value));
    buttons.getFirst().accept(view, player);
  }

  private List<String> labels() {
    return options.values().stream().map(ServerPromptTest::plain).toList();
  }

  private void assertEnded(String... messages) {
    assertEquals(0, shown);
    assertFalse(screens.hasActiveScreen(player));
    assertEquals(List.of("sorry"), ran);
    assertEquals(List.of(messages), messages());
  }

  @Test
  void theDialogOpensWhenTheServersAreKnownAndAnswersWithTheName() {
    ask();
    assertEquals(0, shown);
    assertTrue(screens.hasActiveScreen(player));

    proxyAnswers(new Row("lobby", "<green>The Lobby", "", true, 3), SURVIVAL, MINIGAMES);
    assertEquals(1, shown);
    assertEquals(List.of("lobby", "survival", "minigames"), List.copyOf(options.keySet()));
    assertEquals(List.of("The Lobby", "survival You are here", "minigames Offline"), labels());
    assertEquals(List.of("lobby"), selected);

    confirm(Map.of("answer", "minigames"));
    assertEquals(List.of("go minigames"), ran);
  }

  @Test
  void aDialogOffersEveryServerOfALongList() {
    proxyHas(servers(100));
    ask();

    assertEquals(
        IntStream.range(0, 100).mapToObj(n -> "s" + n).toList(), List.copyOf(options.keySet()));
    assertEquals(List.of(0, 45, 90), askedOffsets());
    assertTrue(
        network.sent(ListServers.class).stream().allMatch(asked -> asked.limit() == Message.PAGE));
  }

  /** The proxy's list can grow between two pages, and then a server comes twice. */
  @Test
  void aServerThatComesTwiceIsOfferedOnce() {
    ask();
    proxyAnswers(servers(50));
    var second = network.waiting.removeFirst();
    second.answer(
        new Message.ServersResult(
            2, 47, List.of(new Row("s44", "", "", true, 0), new Row("late", "", "", true, 0))));

    assertEquals(46, options.size());
    assertEquals("late", List.copyOf(options.keySet()).getLast());
  }

  @Test
  void aServerThatWasNotOfferedIsRefused() {
    proxyHas(LOBBY, SURVIVAL);
    ask();
    confirm(Map.of("answer", "secret"));

    assertEquals(List.of("sorry"), ran);
  }

  @Test
  void aServerFieldWorksBesideOtherFields() {
    proxyHas(LOBBY, SURVIVAL);
    screens.startSession(
        player, "go <d:title:Travel && d:server:Where to? && d:choice[now,later]:When?>");
    assertEquals(1, shown);

    confirm(Map.of("answer_1", "lobby", "answer_2", "later"));
    assertEquals(List.of("go lobby later"), ran);
  }

  @Test
  void aPresetOffersTheServersWithoutThePermission() {
    player = createPlayer("Bob");
    network.link(player, "survival");
    preset(PRESET);
    proxyHas(LOBBY, SURVIVAL);
    screens.startSession(player, "go <@travel>");

    assertEquals(List.of("lobby", "survival"), List.copyOf(options.keySet()));
    confirm(Map.of("answer", "lobby"));
    assertEquals(List.of("go lobby"), ran);
  }

  @Test
  void withoutThePermissionATypedDialogOffersThisServerOnly() {
    player = createPlayer("Bob");
    network.link(player, "s50");
    proxyHas(servers(100));
    ask();

    assertEquals(List.of("s50"), List.copyOf(options.keySet()));
    confirm(Map.of("answer", "s1"));
    assertEquals(List.of("sorry"), ran);
  }

  @Test
  void aDialogWithoutAServerFieldNeedsNoProxy() {
    network.standing(player, Network.Standing.ABSENT);
    screens.startSession(player, "go <d:choice[a,b]:Which?>");

    assertEquals(1, shown);
    assertEquals(List.of(), network.sent);
  }

  @Test
  void withoutTheProxyPartThePromptEndsAndThePlayerIsTold() {
    network.standing(player, Network.Standing.ABSENT);
    ask();

    assertEnded(NO_PROXY);
  }

  @Test
  void noAnswerInTimeEndsThePromptAndThePlayerIsTold() {
    ask();
    network.waiting.getFirst().silence();

    assertEnded(NO_ANSWER);
  }

  /** Half a list would hide servers without a word. */
  @Test
  void noAnswerToALaterPageEndsThePrompt() {
    ask();
    proxyAnswers(servers(100));
    assertEquals(0, shown);
    network.waiting.getFirst().silence();

    assertEnded(NO_ANSWER);
  }

  @Test
  void aPromptCancelledWhileItWaitsStaysClosedAndAsksForNoMorePages() {
    ask();
    screens.cancelAll(player);
    messages();
    proxyAnswers(servers(100));

    assertEnded();
    assertEquals(List.of(0), askedOffsets());
  }

  @Test
  void allPagesShareOneTimeLimit() throws InterruptedException {
    ask();
    Thread.sleep(100);
    proxyAnswers(servers(100));

    var left = Network.REPLY.minus(network.waiting.getFirst().limit);
    assertTrue(left.toMillis() >= 100, left::toString);

    Thread.sleep(Network.REPLY.toMillis());
    proxyAnswers(servers(100));
    assertEnded(NO_ANSWER);
    assertEquals(List.of(0, 45), askedOffsets());
  }

  @Test
  void aRowThatCannotBeReadEndsThePrompt() {
    proxyHas(new Row("broken", null, "", true, 0));
    ask();

    assertEnded();
  }

  @Test
  void aPromptWithATitleStopsWaitingToo() {
    screens.startSession(player, "go <d:server:Where to? -t:Travel> <!!sorry>");
    assertEquals(0, network.waiting.size());
    performTicks(100);
    assertEquals(1, network.waiting.size());
    screens.cancelAll(player);
    messages();
    proxyAnswers(LOBBY);

    assertEnded();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " -t:Travel"})
  void aDiscardedPromptStopsWaiting(String title) {
    screens.startSession(player, "go <d:server:Where to?" + title + ">");
    performTicks(100);
    screens.discardState(player.getUniqueId());
    proxyAnswers(LOBBY);

    assertEquals(0, shown);
  }

  @Test
  void aPromptWithATitleEndsToo() {
    network.standing(player, Network.Standing.ABSENT);
    screens.startSession(player, "go <d:server:Where to? -t:Travel> <!!sorry>");
    performTicks(100);

    assertEnded(NO_PROXY);
  }

  @Test
  void aTimeoutWhileItWaitsEndsThePrompt() {
    screens.startSession(player, "go <d:server:Where to? -timeout:2> <!!sorry>");
    performTicks(45);
    messages();
    proxyAnswers(LOBBY);

    assertEnded();
  }
}

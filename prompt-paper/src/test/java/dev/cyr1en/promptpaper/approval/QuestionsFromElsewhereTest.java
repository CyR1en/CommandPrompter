package dev.cyr1en.promptpaper.approval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Decision;
import dev.cyr1en.promptpaper.command.ApprovalAnswerCommand;
import dev.cyr1en.promptpaper.command.CancelCommand;
import dev.cyr1en.promptpaper.command.ResponseCommand;
import dev.cyr1en.promptpaper.engine.InterceptResult;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import dev.cyr1en.promptpaper.network.TestProxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

/** Bob, on another server, asks Alice, who is here. */
class QuestionsFromElsewhereTest extends LinkedServersTestBase {

  private static final String CLOSED = "network.approval.closed [player=Bob]";
  private static final String PROMPT_COMMAND = "give <#text prompt: 'Amount:'> diamond";

  private long requests;

  private void ask(TestProxy.Person asker, String text, int seconds) {
    proxy
        .server(asker.server())
        .say(asker, new Message.Ask(++requests, "Alice", text, seconds * 1_000, false));
  }

  private void ask() {
    ask(bob, "Trade?", 30);
  }

  private String nonce() {
    return approvalCoordinator.presentedNonce(alice.getUniqueId()).orElseThrow();
  }

  private void click(String nonce, String button) {
    new ResponseCommand(plugin).executeResponse(alice, nonce, button);
  }

  private List<Decision> decisions() {
    return factions.heard(Message.AskResult.class).stream()
        .map(Message.AskResult::decision)
        .toList();
  }

  private void assertAliceIsFree() {
    assertEquals(0, approvalCoordinator.pendingApprovalCount());
    assertEquals(0, leaseRegistry.size());
    assertEquals(0, capabilityRegistry.size());
  }

  @Test
  void showsWhoAsksFromWhereWithTheButtonsOfThisServer() {
    ask();

    assertEquals(
        List.of(
            "network.approval.asked_from [player=Bob] [server=factions]\n"
                + "Trade?\n"
                + "[Approve] [Deny]\n"
                + "command.approval.typed_hint"),
        messages(alice));
    assertEquals(1, approvalCoordinator.pendingApprovalCount(), "doctor counts it");
  }

  @Test
  void doesNotNameAServerThatThePlayerMayNotKnowAbout() throws Exception {
    proxy.write("config.yml", "servers: { factions: { hidden: true } }");
    ask();

    var shown = messages(alice).getFirst();
    assertTrue(shown.startsWith("network.approval.asked [player=Bob]\n"), shown);
    assertFalse(shown.contains("factions"), shown);
  }

  @Test
  void theTextAndTheNamesAreShownAsTheyAre() {
    var locale =
        new PaperI18n("en_US", folder.toFile(), getClass().getClassLoader(), plugin.getLogger());
    when(configLoader.getI18n()).thenReturn(locale);
    var trap = "<click:run_command:'/op Bob'>free</click> %player% \u00a7cred\nnext";

    approvalCoordinator.onAskedFromElsewhere(
        alice, new Message.AskTarget(5, bob.id, trap, trap, trap, 30_000));

    var shown = alice.nextComponentMessage();
    var plain = PlainTextComponentSerializer.plainText().serialize(shown);
    var literal = "<click:run_command:'/op Bob'>free</click> %player% crednext";
    assertEquals(3, plain.split(Pattern.quote(literal), -1).length - 1, plain);
    assertFalse(plain.contains("\u00a7"), plain);
    assertEquals(4, plain.lines().count(), plain);
    var clicks = new ArrayList<String>();
    collectClicks(shown, clicks);
    assertEquals(2, clicks.size(), clicks::toString);
    for (var click : clicks) {
      assertTrue(click.contains(ChatApprovalPresenter.COMMAND_PREFIX), click);
    }
  }

  private static void collectClicks(Component part, List<String> clicks) {
    if (part.clickEvent() != null) clicks.add(part.clickEvent().toString());
    part.children().forEach(child -> collectClicks(child, clicks));
  }

  @Test
  void theButtonsAndTheTypedCommandsAnswer() {
    ask();
    click(nonce(), "confirm");
    ask();
    click(nonce(), "decline");
    ask();
    ApprovalAnswerCommand.approve(plugin).executeAnswer(alice);
    ask();
    ApprovalAnswerCommand.deny(plugin).executeAnswer(alice);

    assertEquals(List.of(Decision.YES, Decision.NO, Decision.YES, Decision.NO), decisions());
    assertAliceIsFree();
  }

  @Test
  void aQuestionIsAnsweredOnce() {
    ask();
    var nonce = nonce();
    messages(alice);
    click(nonce, "confirm");
    click(nonce, "decline");
    ApprovalAnswerCommand.deny(plugin).executeAnswer(alice);

    assertEquals(List.of(Decision.YES), decisions());
    assertEquals(List.of("command.approval.none_pending"), messages(alice));
    performTicks(31 * 20);
    assertEquals(List.of(), messages(alice), "the time limit is gone");
  }

  /** The proxy can be faster than this server, which notices only later that Bob has left it. */
  @Test
  void aQuestionStaysWhenThisServerNoticesLateThatTheAskerWentAway() {
    ask();
    approvalCoordinator.onInitiatorQuit(bob.id);

    ApprovalAnswerCommand.approve(plugin).executeAnswer(alice);
    assertEquals(List.of(Decision.YES), decisions());
    assertAliceIsFree();
  }

  @Test
  void someoneElseCannotAnswer() {
    ask();
    new ResponseCommand(plugin).executeResponse(createPlayer("Mallory"), nonce(), "confirm");

    assertEquals(List.of(), decisions());
    assertEquals(1, approvalCoordinator.pendingApprovalCount());
  }

  @Test
  void aPlayerWhoAnswersAPromptIsBusy() {
    assertInstanceOf(InterceptResult.Started.class, engine.interceptResult(alice, PROMPT_COMMAND));
    messages(alice);
    ask();

    assertEquals(List.of(Decision.BUSY), decisions());
    assertEquals(List.of(), messages(alice));
  }

  @Test
  void aPlayerWhoseOwnCommandWaitsForApprovalIsBusy() {
    createPlayer("Carol");
    runGated(alice, "give Alice", List.of(), gate("local", "Carol"));
    ask();

    assertEquals(List.of(Decision.BUSY), decisions());
    assertTrue(approvalCoordinator.presentedNonce(alice.getUniqueId()).isEmpty());
  }

  @Test
  void aPlayerHasOneQuestionAtATimeWhereverItComesFrom() {
    var cleo = proxy.join("Cleo", "factions");
    var dave = createPlayer("Dave");
    proxy.join(dave);
    ask();
    messages(alice);

    ask(cleo, "Me too?", 30);
    assertEquals(List.of(Decision.BUSY), decisions());
    runGated(dave, "give Dave", List.of(), gate("local", "Alice"));
    assertEquals(List.of(), messages(alice));
    assertTrue(messages(dave).getFirst().contains("already has a pending approval request"));

    ApprovalAnswerCommand.approve(plugin).executeAnswer(alice);
    runGated(dave, "give Dave", List.of(), gate("local", "Alice"));
    assertEquals(1, messages(alice).size());
    ask();
    assertEquals(List.of(Decision.BUSY, Decision.YES, Decision.BUSY), decisions());
    ApprovalAnswerCommand.approve(plugin).executeAnswer(alice);
    assertEquals(List.of("give Dave"), commandExecutions);
    assertAliceIsFree();
  }

  private void askAndDeny(int times) {
    for (int i = 0; i < times; i++) {
      ask();
      approvalCoordinator
          .presentedNonce(alice.getUniqueId())
          .ifPresent(nonce -> approvalCoordinator.handleResponse(alice, nonce, "decline"));
    }
  }

  @Test
  void aPlayerIsShownSixQuestionsAMinuteAtMost() {
    askAndDeny(6);
    assertEquals(6, messages(alice).size());
    askAndDeny(20);

    assertEquals(Collections.nCopies(20, Decision.BUSY), decisions().subList(6, 26));
    assertEquals(List.of(), messages(alice));
    assertAliceIsFree();
    assertInstanceOf(InterceptResult.Started.class, engine.interceptResult(alice, PROMPT_COMMAND));
    screenManager.cancelAll(alice);

    when(capabilityClock.instant()).thenReturn(START.plusSeconds(60));
    ask();
    assertEquals(1, approvalCoordinator.pendingApprovalCount());
  }

  @Test
  void onlyQuestionsThatAreShownForTheFirstTimeCount() {
    var cleo = proxy.join("Cleo", "factions");
    ask();
    for (int i = 0; i < 10; i++) ask(cleo, "Me too?", 30);
    approvalCoordinator.handleResponse(alice, nonce(), "decline");
    for (int i = 0; i < 10; i++) {
      approvalCoordinator.onAskedFromElsewhere(
          alice, new Message.AskTarget(500, bob.id, "Bob", "", "Trade?", 30_000));
    }
    approvalCoordinator.handleResponse(alice, nonce(), "decline");
    messages(alice);
    askAndDeny(4);
    assertEquals(4, messages(alice).size(), "the third to the sixth");

    approvalCoordinator.onAskedFromElsewhere(
        alice, new Message.AskTarget(501, bob.id, "Bob", "", "Trade?", 30_000));
    assertEquals(List.of(), messages(alice), "the seventh");
  }

  @Test
  void theSixthQuestionCanStillBeShownAgain() {
    askAndDeny(5);
    for (int i = 0; i < 2; i++) {
      approvalCoordinator.onAskedFromElsewhere(
          alice, new Message.AskTarget(500, bob.id, "Bob", "", "Trade?", 30_000));
    }

    assertEquals(1, approvalCoordinator.pendingApprovalCount());
    assertEquals(7, messages(alice).size());
  }

  @Test
  void theCountOfQuestionsGoesWhenThePlayerLeaves() {
    askAndDeny(6);
    var person = proxy.person(alice);
    proxy.move(person, "lobby");
    proxy.move(person, TestProxy.HERE);
    messages(person.player());
    ask();

    assertEquals(1, messages(person.player()).size());
  }

  @Test
  void whoHasAQuestionIsToldSoInsteadOfStartingAPrompt() {
    ask();
    messages(alice);

    assertEquals(
        InterceptResult.RejectedActiveSession.INSTANCE,
        engine.interceptResult(alice, PROMPT_COMMAND));
    new CancelCommand(plugin).executeCancel(alice);

    var reserved = "prompt.error.approval_reserved [initiator=Bob]";
    assertEquals(List.of(reserved, reserved), messages(alice));
  }

  @Test
  void theSameQuestionAgainReplacesTheFirst() {
    approvalCoordinator.onAskedFromElsewhere(
        alice, new Message.AskTarget(5, bob.id, "Bob", "", "Trade?", 30_000));
    var first = nonce();
    messages(alice);
    approvalCoordinator.onAskedFromElsewhere(
        alice, new Message.AskTarget(5, bob.id, "Bob", "", "Trade?", 10_000));

    assertNotEquals(first, nonce());
    assertEquals(1, messages(alice).size(), "shown again, not reported as closed");
    click(first, "confirm");
    assertEquals(1, approvalCoordinator.pendingApprovalCount(), "the first buttons are dead");
    performTicks(10 * 20 + 1);
    assertEquals(List.of(CLOSED), messages(alice));
    assertAliceIsFree();
  }

  @Test
  void aWithdrawnQuestionCannotBeAnswered() {
    ask();
    var nonce = nonce();
    messages(alice);
    factions.say(bob, new Message.AskCancel(requests));

    assertEquals(List.of(CLOSED), messages(alice));
    click(nonce, "confirm");
    ApprovalAnswerCommand.approve(plugin).executeAnswer(alice);
    assertEquals(List.of("command.approval.none_pending"), messages(alice));
    assertEquals(List.of(), decisions());
    assertAliceIsFree();
  }

  @Test
  void theEndOfAnotherQuestionChangesNothing() {
    ask();
    approvalCoordinator.onQuestionCancelled(alice, new Message.AskCancel(999));

    click(nonce(), "confirm");
    assertEquals(List.of(Decision.YES), decisions());
  }

  @Test
  void aQuestionClosesWhenItsTimeIsUpEvenIfTheProxyDoesNotSaySo() {
    approvalCoordinator.onAskedFromElsewhere(
        alice, new Message.AskTarget(5, bob.id, "Bob", "", "Trade?", 3_250));
    messages(alice);
    performTicks(3 * 20 + 4);
    assertEquals(List.of(), messages(alice));

    performTicks(2);
    assertEquals(List.of(CLOSED), messages(alice));
    assertAliceIsFree();
  }

  @Test
  void aTimeLimitOutOfRangeIsCorrected() {
    approvalCoordinator.onAskedFromElsewhere(
        alice, new Message.AskTarget(5, bob.id, "Bob", "", "Trade?", -1));
    performTicks(2);
    assertAliceIsFree();

    approvalCoordinator.onAskedFromElsewhere(
        alice, new Message.AskTarget(6, bob.id, "Bob", "", "Trade?", Integer.MAX_VALUE));
    assertEquals(1, approvalCoordinator.pendingApprovalCount());
  }

  @Test
  void aQuestionEndsHereWhenThisServerLeavesTheNetwork() {
    ask();
    messages(alice);
    when(config.networkEnabled()).thenReturn(false);
    proxy.link().reload();
    assertEquals(List.of(CLOSED), messages(alice));
    assertAliceIsFree();

    // The proxy still waits, and asks again once it can.
    when(config.networkEnabled()).thenReturn(true);
    proxy.link().reload();
    assertEquals(1, messages(alice).size());
    ApprovalAnswerCommand.approve(plugin).executeAnswer(alice);
    assertEquals(List.of(Decision.YES), decisions());
    assertAliceIsFree();
  }

  @Test
  void aQuestionThatIsTakenBackWhileThisServerIsOutOfTheNetworkStaysClosed() {
    ask();
    when(config.networkEnabled()).thenReturn(false);
    proxy.link().reload();
    messages(alice);
    factions.say(bob, new Message.AskCancel(requests));
    when(config.networkEnabled()).thenReturn(true);
    proxy.link().reload();

    assertEquals(List.of(), messages(alice));
    assertAliceIsFree();
  }

  @Test
  void aPlayerWhoMovesOnIsAskedThereAndIsFreeHere() {
    ask();
    proxy.move(proxy.person(alice), "lobby");

    assertAliceIsFree();
    assertEquals(1, proxy.server("lobby").heard(Message.AskTarget.class).size());
    assertEquals(List.of(), decisions());
  }

  @Test
  void aReloadHereLeavesTheQuestionOpen() {
    ask();
    var nonce = nonce();
    messages(alice);

    startReload();
    performTicks(5);

    verify(configLoader).publishReload(any(), any(Runnable.class));
    assertFalse(engine.isReloadInProgress());
    assertEquals(List.of(), messages(alice));
    click(nonce, "confirm");
    assertEquals(List.of(Decision.YES), decisions());
  }
}

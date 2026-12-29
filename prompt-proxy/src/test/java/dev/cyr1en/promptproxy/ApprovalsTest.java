package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptnetwork.Message.Answer;
import dev.cyr1en.promptnetwork.Message.Ask;
import dev.cyr1en.promptnetwork.Message.AskCancel;
import dev.cyr1en.promptnetwork.Message.AskResult;
import dev.cyr1en.promptnetwork.Message.AskTarget;
import dev.cyr1en.promptnetwork.Message.Decision;
import java.nio.file.Path;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApprovalsTest {
  @TempDir Path folder;
  private FakeProxy proxy;
  private FakeProxy.Connection ann;
  private FakeProxy.Connection bob;

  @BeforeEach
  void start() {
    proxy = new FakeProxy(folder).start(null, null);
    ann = proxy.join("Ann", "lobby");
    bob = proxy.join("Bob", "pvp");
  }

  private void result(long request, Decision decision) {
    var result = ann.next(AskResult.class);
    assertEquals(new AskResult(request, decision), result);
    assertFalse(ann.heard(AskResult.class), "only one answer");
  }

  private void withdrawn(FakeProxy.Connection from, AskTarget question) {
    assertEquals(question.question(), from.next(AskCancel.class).number());
    from.say(new Answer(question.question(), Decision.YES));
    assertFalse(ann.heard(AskResult.class));
  }

  @Test
  void theAnswerCrossesServers() {
    long request = 10;
    for (var decision : new Decision[] {Decision.YES, Decision.NO, Decision.BUSY}) {
      ann.ask(++request, "bob", 30);
      var question = bob.next(AskTarget.class);
      assertEquals("Ann", question.askerName());
      assertEquals("lobby", question.askerServer());
      assertEquals("Trade?", question.text());
      assertEquals(30_000, question.millis());
      bob.say(new Answer(question.question(), decision));
      result(request, decision);
      bob.say(new Answer(question.question(), Decision.YES));
      assertFalse(ann.heard(AskResult.class), "answered once");
    }
  }

  @Test
  void onlyTheConnectionThatWasAskedMayAnswer() {
    var dan = proxy.join("Dan", "pvp");
    ann.ask(1, "Bob", 30);
    long question = bob.next(AskTarget.class).question();
    dan.say(new Answer(question, Decision.YES));
    ann.say(new Answer(question, Decision.YES));
    assertFalse(ann.heard(AskResult.class));
    var moved = bob.player.moveTo("games");
    moved.next(AskTarget.class);
    moved.say(new Answer(question, Decision.NO));
    result(1, Decision.NO);
  }

  @Test
  void someoneWhoMayNotBeKnownAboutLooksLikeSomeoneWhoIsNotThere() {
    ann.ask(1, "Nobody", 30);
    result(1, Decision.NOT_THERE);
    proxy.servers.get("pvp").vanished.add("Bob");
    bob.report();
    ann.ask(2, "Bob", 30);
    result(2, Decision.NOT_THERE);
    proxy.servers.get("pvp").vanished.clear();
    bob.report();
    proxy.restricted.add("pvp");
    ann.ask(3, "Bob", 30);
    result(3, Decision.NOT_THERE);
    assertFalse(bob.heard(AskTarget.class));
  }

  @Test
  void theAskersServerIsNotNamedToSomeoneWhoMayNotKnowIt() {
    proxy.write("config.yml", "servers: { lobby: { hidden: true } }");
    proxy.reload();
    ann.ask(1, "Bob", 30);
    assertEquals("", bob.next(AskTarget.class).askerServer());
  }

  @Test
  void timesOutOnBothSides() {
    ann.ask(1, "Bob", 1);
    var question = bob.next(AskTarget.class);
    assertEquals(1_000, question.millis());
    proxy.advance(999);
    assertFalse(ann.heard(AskResult.class));
    proxy.advance(1);
    result(1, Decision.TIMED_OUT);
    withdrawn(bob, question);
  }

  @Test
  void aQuestionThatMayTakeLongTimesOutToo() {
    ann.ask(1, "Bob", 150);
    proxy.advance(149_999);
    assertFalse(ann.heard(AskResult.class));
    proxy.advance(1);
    result(1, Decision.TIMED_OUT);
    assertEquals(0, proxy.waiting());
  }

  /** A server that has too much open gets no answer to anything. */
  @Test
  void anAnsweredQuestionDoesNotCountAsOpenForItsWholeTime() {
    for (int i = 0; i < 200; i++) {
      ann.ask(i, "Bob", 3_600);
      bob.say(new Answer(bob.next(AskTarget.class).question(), Decision.YES));
      result(i, Decision.YES);
    }
    ann.ask(200, "Bob", 3_600);
    assertFalse(bob.heard(AskTarget.class), "too much is open");
    proxy.advance(60_000);
    assertEquals(0, proxy.waiting());
    ann.ask(201, "Bob", 3_600);
    assertTrue(bob.heard(AskTarget.class));
  }

  @Test
  void aLimitNobodyExpectsIsBroughtIntoRange() {
    ann.say(new Ask(1, "Bob", "Trade?", -7, false));
    assertEquals(1, bob.next(AskTarget.class).millis());
    ann.say(new Ask(2, "Bob", "Trade?", Integer.MAX_VALUE, false));
    assertEquals(3_600_000, bob.next(AskTarget.class).millis());
  }

  @Test
  void theQuestionFollowsTheTargetWithTheTimeThatIsLeft() {
    ann.ask(1, "Bob", 30);
    var first = bob.next(AskTarget.class);
    proxy.advance(10_500);
    var moved = bob.player.moveTo("games");
    var second = moved.next(AskTarget.class);
    assertEquals(first.question(), second.question());
    assertEquals(19_500, second.millis());
    moved.say(new Answer(second.question(), Decision.YES));
    result(1, Decision.YES);
  }

  @Test
  void itWaitsWhereItCannotBeShownUntilTheTimeIsUp() {
    proxy.servers.get("games").plugin = false;
    ann.ask(1, "Bob", 30);
    bob.next(AskTarget.class);
    bob.player.moveTo("games");
    proxy.advance(5_000);
    assertFalse(ann.heard(AskResult.class));
    assertEquals(25_000, bob.player.moveTo("pvp").next(AskTarget.class).millis());
    bob.player.moveTo("games");
    proxy.advance(25_000);
    result(1, Decision.TIMED_OUT);
  }

  @Test
  void itEndsWhenTheTargetGoesWhereTheAskerMayNotSeeThem() {
    proxy.write("config.yml", "servers: { games: { hidden: true } }");
    proxy.reload();
    ann.ask(1, "Bob", 30);
    assertFalse(bob.player.moveTo("games").heard(AskTarget.class));
    result(1, Decision.NOT_THERE);
  }

  @Test
  void itEndsWhenTheTargetLeaves() {
    ann.ask(1, "Bob", 30);
    bob.player.quit();
    result(1, Decision.NOT_THERE);
  }

  @Test
  void someoneWhoWasJustHereIsAskedOnceTheyArrive() {
    proxy.servers.get("games").reports = false;
    var late = bob.player.moveTo("lobby").player.moveTo("games");
    ann.ask(1, "Bob", 30);
    result(1, Decision.NOT_THERE);
    ann.say(new Ask(2, "Bob", "Trade?", 30_000, true));
    proxy.advance(1_000);
    late.report();
    assertEquals(29_000, late.next(AskTarget.class).millis());
    late.report();
    assertFalse(late.heard(AskTarget.class), "a later report does not ask again");

    late = bob.player.moveTo("lobby").player.moveTo("games");
    proxy.advance(5_000);
    ann.say(new Ask(3, "Bob", "Trade?", 30_000, true));
    ann.next(AskResult.class); // that server says nothing any more
  }

  @Test
  void theAskerCanTakeItBackOrAskSomeoneElse() {
    ann.ask(1, "Bob", 30);
    var question = bob.next(AskTarget.class);
    ann.say(new AskCancel(99));
    assertFalse(bob.heard(AskCancel.class), "another request");
    ann.say(new AskCancel(1));
    withdrawn(bob, question);

    ann.ask(2, "Bob", 30);
    question = bob.next(AskTarget.class);
    var dan = proxy.join("Dan", "games");
    ann.ask(3, "Dan", 30);
    withdrawn(bob, question);
    dan.say(new Answer(dan.next(AskTarget.class).question(), Decision.YES));
    result(3, Decision.YES);
    proxy.advance(60_000);
    assertFalse(ann.heard(AskResult.class));
  }

  @Test
  void anotherServersNumberDoesNotTakeAQuestionBack() {
    ann.ask(1, "Bob", 30);
    proxy.join("Dan", "games").say(new AskCancel(1));
    assertFalse(bob.heard(AskCancel.class));
  }

  @Test
  void itIsWithdrawnWhenTheAskerMovesOrLeaves() {
    ann.ask(1, "Bob", 30);
    var question = bob.next(AskTarget.class);
    ann.player.moveTo("games");
    withdrawn(bob, question);
    ann = ann.player.at;
    ann.ask(1, "Bob", 30);
    question = bob.next(AskTarget.class);
    ann.player.quit();
    withdrawn(bob, question);
  }

  @Test
  void aReloadWithdrawsEveryQuestion() {
    ann.ask(1, "Bob", 30);
    var question = bob.next(AskTarget.class);
    proxy.reload();
    withdrawn(bob, question);
    assertFalse(bob.heard(AskTarget.class));
  }

  @Test
  void aGreetingThatIsAnsweredAgainShowsTheQuestionAgain() {
    var pvp = proxy.servers.get("pvp");
    ann.ask(1, "Bob", 30);
    var question = bob.next(AskTarget.class);
    pvp.refuses = dev.cyr1en.promptnetwork.Message.Refuse.Reason.SWITCHED_OFF;
    bob.greeted(bob.frames.get(0));
    pvp.refuses = null;
    bob.greeted(bob.frames.get(0));
    assertEquals(question.question(), bob.next(AskTarget.class).question());
  }

  @Test
  void aServerThatIsSwitchedOffTakesItsQuestionsBack() {
    ann.ask(1, "Bob", 30);
    var question = bob.next(AskTarget.class);
    proxy.servers.get("lobby").refuses =
        dev.cyr1en.promptnetwork.Message.Refuse.Reason.SWITCHED_OFF;
    ann.greeted(ann.frames.get(0));
    withdrawn(bob, question);
  }

  @Test
  void aConnectionThatHasJustClosedDoesNotHoldUpAnyoneElse() {
    ann.ask(1, "Bob", 30);
    var player = bob.player;
    proxy.core.joined(
        player,
        "games",
        frame -> {
          throw new IllegalStateException("Not connected to server!");
        });
    assertTrue(ann.player.moveTo("games").greeting != null, "she is greeted all the same");
  }

  @Test
  void someoneWhoWasJustElsewhereIsNotGivenAway() {
    proxy.write("config.yml", "servers: { games: { hidden: true } }");
    proxy.reload();
    var dan = proxy.join("Dan", "pvp");
    proxy.servers.get("lobby").reports = false;
    bob.player.moveTo("lobby");
    ann.say(new Ask(1, "Bob", "Trade?", 30_000, true));
    result(1, Decision.NOT_THERE);
    dan.say(new Ask(1, "Bob", "Trade?", 30_000, true));
    assertFalse(dan.heard(AskResult.class), "that server has just seen them leave");
    proxy.servers.get("games").reports = false;
    bob.player.moveTo("pvp").player.moveTo("games");
    assertEquals(1, dan.next(AskResult.class).request(), "they are where Dan may not see them");
    dan.say(new Ask(2, "Bob", "Trade?", 30_000, true));
    assertEquals(new AskResult(2, Decision.NOT_THERE), dan.next(AskResult.class));
  }

  @Test
  void itEndsAtOnceWhenTheAskerMayNoLongerSeeTheTarget() {
    ann.ask(1, "Bob", 30);
    var question = bob.next(AskTarget.class);
    bob.report();
    assertFalse(ann.heard(AskResult.class));
    proxy.servers.get("pvp").vanished.add("Bob");
    bob.report();
    result(1, Decision.NOT_THERE);
    withdrawn(bob, question);
  }

  @Test
  void itEndsAtOnceOnAHiddenServerThatDoesNotAnswer() {
    proxy.write("config.yml", "servers: { games: { hidden: true } }");
    proxy.reload();
    proxy.servers.get("games").plugin = false;
    ann.ask(1, "Bob", 30);
    bob.player.moveTo("games");
    result(1, Decision.NOT_THERE);
  }

  @Test
  void aQuestionThatIsAskedInTheMiddleOfAReloadIsWithdrawn() {
    var first = new FakeProxy.Connection[1];
    proxy.onGreeted =
        connection -> {
          if (first[0] != null) return;
          first[0] = connection;
          // Their server has not been greeted again yet.
          (connection == ann ? bob : ann).ask(7, connection.player.name, 30);
        };
    proxy.reload();
    var question = first[0].next(AskTarget.class);
    assertEquals(question.question(), first[0].next(AskCancel.class).number());
  }

  @Test
  void aQuestionToSomeoneWhoIsNotGreetedAgainYetIsShownOnceTheyAre() {
    var target = new FakeProxy.Connection[1];
    proxy.onGreeted =
        connection -> {
          if (target[0] != null) return;
          target[0] = connection == ann ? bob : ann;
          connection.ask(7, target[0].player.name, 30);
        };
    proxy.reload();
    long first = target[0].next(AskTarget.class).question();
    assertEquals(first, target[0].next(AskTarget.class).question(), "on the new link too");
    target[0].say(new Answer(first, Decision.YES));
    var asker = target[0] == ann ? bob : ann;
    assertEquals(new AskResult(7, Decision.YES), asker.next(AskResult.class));
  }

  @Test
  void aQuestionRightAfterAReloadIsShownOnce() {
    var pvp = proxy.servers.get("pvp");
    pvp.reports = false;
    proxy.reload();
    ann.ask(1, "Bob", 30);
    var question = bob.next(AskTarget.class);
    bob.report();
    assertFalse(bob.heard(AskTarget.class));
    bob.say(new Answer(question.question(), Decision.YES));
    result(1, Decision.YES);
  }

  @Test
  void aQuestionThatAServerCouldNotReadIsShownOnceItHasTheKey() {
    var pvp = proxy.servers.get("pvp");
    pvp.plugin = false; // it reads the greeting a little later
    proxy.reload();
    ann.ask(1, "Bob", 30);
    pvp.plugin = true;
    pvp.secret = "other";
    var greeting = bob.frames.get(bob.frames.size() - 2);
    bob.greeted(greeting);
    assertFalse(bob.heard(AskTarget.class));
    pvp.secret = FakeProxy.SECRET;
    bob.greeted(greeting);
    bob.say(new Answer(bob.next(AskTarget.class).question(), Decision.NO));
    result(1, Decision.NO);
  }

  @Test
  void aTextThatIsTooLargeCountsAgainstTheOneWhoAsks() {
    proxy.log.clear();
    for (int i = 0; i < 10; i++) ann.say(new Ask(i, "Bob", "x".repeat(40_000), 30_000, false));
    assertEquals(5, proxy.log.size());
    assertTrue(proxy.log.stream().allMatch(line -> line.contains("Ann on lobby")));
  }

  @Test
  void aTargetWhoMovesWhileTheQuestionIsFiledIsAskedThere() throws InterruptedException {
    var move = new Thread(() -> bob.player.moveTo("games"));
    proxy.onServers =
        () -> {
          // Their old seat has been found, and the question is not there yet.
          move.start();
          while (move.isAlive() && move.getState() != Thread.State.BLOCKED) Thread.onSpinWait();
        };
    ann.ask(1, "Bob", 30);
    move.join();
    bob.player.at.next(AskTarget.class);
  }

  /**
   * One question and one move at the same time. Either Bob sees it where they are now, or Ann hears
   * that they are not there, because their new server has not reported yet.
   */
  @Test
  void aQuestionThatMeetsAMoveIsNotLost() throws Exception {
    var target = bob.player;
    var start = new CyclicBarrier(2);
    int shown = 0;
    var mover = Executors.newSingleThreadExecutor();
    try {
      for (int i = 0; i < 5_000; i++) {
        var next = i % 2 == 0 ? "games" : "pvp";
        var move =
            mover.submit(
                () -> {
                  start.await();
                  return target.moveTo(next);
                });
        start.await();
        ann.ask(i, "Bob", 30);
        var there = move.get(10, TimeUnit.SECONDS);
        if (there.heard(AskTarget.class)) {
          there.say(new Answer(there.next(AskTarget.class).question(), Decision.YES));
          result(i, Decision.YES);
          shown++;
        } else result(i, Decision.NOT_THERE);
        there.inbox.clear();
        proxy.advance(30_000); // or too many would count as open
      }
    } finally {
      mover.shutdownNow();
    }
    assertTrue(shown > 0);
  }
}

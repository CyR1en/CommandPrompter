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
      assertEquals(30, question.seconds());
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
    assertEquals(1, question.seconds());
    proxy.advance(999);
    assertFalse(ann.heard(AskResult.class));
    proxy.advance(1);
    result(1, Decision.TIMED_OUT);
    withdrawn(bob, question);
  }

  @Test
  void aLimitNobodyExpectsIsBroughtIntoRange() {
    ann.ask(1, "Bob", -7);
    assertEquals(1, bob.next(AskTarget.class).seconds());
    ann.ask(2, "Bob", Integer.MAX_VALUE);
    assertEquals(3600, bob.next(AskTarget.class).seconds());
  }

  @Test
  void theQuestionFollowsTheTargetWithTheTimeThatIsLeft() {
    ann.ask(1, "Bob", 30);
    var first = bob.next(AskTarget.class);
    proxy.advance(10_500);
    var moved = bob.player.moveTo("games");
    var second = moved.next(AskTarget.class);
    assertEquals(first.question(), second.question());
    assertEquals(20, second.seconds());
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
    assertEquals(25, bob.player.moveTo("pvp").next(AskTarget.class).seconds());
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
    var late = bob.player.moveTo("games");
    ann.ask(1, "Bob", 30);
    result(1, Decision.NOT_THERE);
    ann.say(new Ask(2, "Bob", "Trade?", 30, true));
    proxy.advance(1_000);
    late.report();
    assertEquals(29, late.next(AskTarget.class).seconds());
    late.report();
    assertFalse(late.heard(AskTarget.class), "a later report does not ask again");

    late = bob.player.moveTo("games");
    proxy.advance(5_000);
    ann.say(new Ask(3, "Bob", "Trade?", 30, true));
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
}

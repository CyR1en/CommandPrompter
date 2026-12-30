package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.FollowResult.Stayed;
import dev.cyr1en.promptnetwork.Message.Outcome;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A player stays on their server while it still has something to do for a command that ran. It
 * drops what is left to do for a player who has gone.
 */
class LeavingTest {
  @TempDir Path folder;
  private FakeProxy proxy;
  private FakeProxy.Connection ann;

  @BeforeEach
  void start() {
    proxy = new FakeProxy(folder).start("menu-commands: [send, warp]", null);
    ann = proxy.join("Ann", "lobby");
  }

  /** What an adapter asks when a move starts. */
  private CompletableFuture<Boolean> leave() {
    return proxy.core.mayLeave(ann.player);
  }

  /** Asks the same for a move that has to go on at once if nothing keeps the player. */
  private void assertFree(String why) {
    assertTrue(leave().getNow(false), why);
  }

  private void assertGoes(CompletableFuture<Boolean> move) {
    assertTrue(move.getNow(false));
  }

  private void assertWaits(CompletableFuture<Boolean> move) {
    assertFalse(move.isDone());
  }

  private void assertOver(CompletableFuture<Boolean> move) {
    assertFalse(move.getNow(true));
  }

  private void runs(long number) {
    ann.propose(number, "send Ann");
    assertEquals(Outcome.ACCEPTED, ann.go(number).outcome());
  }

  private void isDone(long number) {
    ann.say(new Message.MayLeave(number));
  }

  // ---- What keeps a player ------------------------------------------------------------------

  @Test
  void aPlayerStaysUntilTheirServerIsDoneWithTheirCommand() {
    assertFree("there is no command");
    ann.propose(7, "send Ann");
    assertFree("it does not run yet");
    proxy.onRun = line -> assertWaits(leave());
    ann.go(7);
    var move = leave();
    isDone(8);
    assertWaits(move);
    isDone(7);
    assertGoes(move);
    assertFree("the server is done");
  }

  @Test
  void aPlayerStaysForTheLastOfSeveralCommands() {
    runs(7);
    runs(8);
    var move = leave();
    isDone(7);
    assertWaits(move);
    isDone(8);
    assertGoes(move);
  }

  @Test
  void aPlayerStaysFiveSecondsForAServerThatHangs() {
    runs(7);
    var move = leave();
    proxy.advance(4_999);
    assertWaits(move);
    proxy.advance(1);
    assertGoes(move);
    assertFree("the time is up");
    assertEquals(0, proxy.waiting());
  }

  @Test
  void aServerCannotKeepItsPlayerWithMoreAndMoreCommands() {
    runs(7);
    proxy.advance(4_000);
    var move = leave();
    ann.propose(8, "send Ann");
    assertEquals(Outcome.REFUSED, ann.go(8).outcome());
    assertEquals(List.of("Ann: send Ann"), proxy.ran);
    proxy.join("Bob", "pvp");
    ann.follow("Bob", "warp Bob");
    assertEquals(Stayed.REFUSED, ann.next(Message.FollowResult.class).why());
    proxy.advance(1_000);
    assertGoes(move);
  }

  /** Through BungeeCord's own plugin channel, a hacked server can start a move at any time. */
  @Test
  void aServerKeepsNobodyOnceAMoveHadToMakeWay() {
    runs(7);
    leave();
    proxy.advance(4_000);
    var move = leave();
    proxy.advance(999);
    assertWaits(move);
    proxy.advance(1);
    assertGoes(move);
    runs(8);
    assertFree("a move had to make way before");
    ann = ann.player.moveTo("pvp");
    runs(9);
    leave();
    proxy.core.leaves(ann.player);
    runs(10);
    move = leave();
    assertWaits(move);
    isDone(9);
    assertGoes(move);
    assertFree("only the command from before still counted");
  }

  @Test
  void aCommandDoesNotRunIfAMoveStartsToWaitWhileThePluginsAreAsked() {
    runs(7);
    ann.propose(8, "send Ann");
    var said = new CompletableFuture<String>();
    proxy.others = line -> said;
    ann.say(new Message.Go(9, 8));
    var move = leave();
    said.complete("send Ann");
    assertEquals(Outcome.REFUSED, ann.next(Message.RunResult.class).outcome());
    assertEquals(List.of("Ann: send Ann"), proxy.ran);
    isDone(7);
    assertGoes(move);
  }

  @Test
  void nobodyStaysForACommandThatDoesNotRun() {
    ann.go(7);
    assertFree("refused");
    runs(8);
    ann = ann.player.moveTo("pvp");
    assertFree("on another server already");
    runs(9);
    ann.player.quit();
    assertFree("gone");
  }

  /** The server goes on with what belongs to the command. */
  @Test
  void aReloadChangesNothing() {
    runs(7);
    var before = leave();
    proxy.reload();
    assertWaits(before);
    var move = leave();
    assertOver(before);
    isDone(7);
    assertGoes(move);
    ann = ann.player.moveTo("pvp");
    runs(8);
    proxy.reload();
    var last = leave();
    proxy.advance(4_999);
    assertWaits(last);
    proxy.advance(1);
    assertGoes(last);
  }

  // ---- What ends a move that waits ----------------------------------------------------------

  @Test
  void onlyTheLastMoveWaits() {
    runs(7);
    var first = leave();
    var second = leave();
    assertOver(first);
    var third = leave();
    assertOver(second);
    isDone(7);
    assertGoes(third);
    assertOver(first);
  }

  @Test
  void aMoveThatCannotWaitTakesTheirPlace() {
    runs(7);
    var move = leave();
    proxy.core.leaves(ann.player);
    assertOver(move);
    assertWaits(leave());
  }

  @Test
  void aMoveIsOverOnceThePlayerIsElsewhere() {
    runs(7);
    var move = leave();
    ann.player.moveTo("pvp");
    assertOver(move);
    assertFree("this server has done nothing yet");
  }

  @Test
  void aMoveIsOverWhenThePlayerQuits() {
    runs(7);
    var move = leave();
    ann.player.quit();
    assertOver(move);
  }

  @Test
  void aMoveIsOverWhenTheSameAccountComesBackBeforeTheOldConnectionEnds() {
    runs(7);
    var old = ann.player;
    var move = leave();
    var back = proxy.login("Ann");
    assertTrue(proxy.core.mayLeave(back).getNow(false), "they are on no server yet");
    proxy.core.leaves(back);
    assertWaits(move);
    ann = back.moveTo("lobby");
    assertOver(move);
    runs(8);
    var next = leave();
    proxy.core.quit(old);
    assertWaits(next);
    isDone(8);
    assertGoes(next);
  }

  /** Whoever hears that a move goes on may start another one at once. */
  @Test
  void aMoveMayStartWhileAnotherOneGoesOn() {
    runs(7);
    leave().thenAccept(goes -> assertFree("the server is done"));
    isDone(7);
    assertFree("and still is");
  }
}

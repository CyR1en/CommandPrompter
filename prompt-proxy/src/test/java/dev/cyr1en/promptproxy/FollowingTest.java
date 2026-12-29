package dev.cyr1en.promptproxy;

import static dev.cyr1en.promptproxy.CommandsTest.order;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.FollowResult;
import dev.cyr1en.promptnetwork.Message.FollowResult.Stayed;
import dev.cyr1en.promptnetwork.Message.RanHere;
import dev.cyr1en.promptnetwork.Message.RunHere;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FollowingTest {
  @TempDir Path folder;
  private FakeProxy proxy;
  private FakeProxy.Connection ann;
  private FakeProxy.Connection bob;

  @BeforeEach
  void start() {
    proxy = new FakeProxy(folder).start("menu-commands: [home]", CommandsTest.PRESETS);
    ann = proxy.join("Ann", "lobby");
    bob = proxy.join("Bob", "pvp");
    ann.player.types("tpa <p:n:Who? -follow>");
  }

  /** The server reports how the command went that it was told to run. */
  private static RanHere ran(FakeProxy.Connection there, boolean succeeded) {
    var report = new RanHere(there.next(RunHere.class).number(), succeeded);
    there.say(report);
    return report;
  }

  private FollowResult stayed(Stayed why) {
    var result = ann.next(FollowResult.class);
    assertEquals(why, result.why());
    assertEquals(5, result.request());
    assertEquals(ann, ann.player.at);
    return result;
  }

  @Test
  void theLineRunsOnTheOtherServerOnce() {
    ann.follow("Bob", "tpa Bob");
    var there = ann.player.at;
    assertEquals("pvp", there.server.name);
    assertEquals("tpa Bob", there.next(RunHere.class).line());
    proxy.reload();
    assertFalse(there.heard(RunHere.class));
    assertFalse(ann.heard(FollowResult.class), "nobody is left there to be told");
  }

  @Test
  void theOtherServerLearnsThatTheLineIsSensitive() {
    ann.say(new Message.Follow(5, bob.player.id, "tpa Bob", true, Message.Orders.NONE));
    assertEquals(
        new RunHere(1, 0, bob.player.id, "tpa Bob", true), ann.player.at.next(RunHere.class));
  }

  @Test
  void onTheSameServerItSimplyRuns() {
    var dan = proxy.join("Dan", "lobby").player;
    ann.follow("Dan", "tpa Dan");
    assertEquals(ann, ann.player.at);
    assertEquals(new RunHere(1, 5, dan.id, "tpa Dan", false), ann.next(RunHere.class));
  }

  @Test
  void aTargetWhoCannotBeSeenIsGoneLikeOneWhoIsOffline() {
    ann.follow("Nobody", "tpa Nobody");
    var offline = stayed(Stayed.GONE);
    proxy.servers.get("pvp").vanished.add("Bob");
    bob.report();
    ann.follow("Bob", "tpa Bob");
    assertEquals(offline, stayed(Stayed.GONE));
    proxy.servers.get("pvp").vanished.clear();
    bob.report();
    proxy.restricted.add("pvp");
    ann.follow("Bob", "tpa Bob");
    assertEquals(offline, stayed(Stayed.GONE));
    proxy.restricted.clear();
    ann.follow("Bob", "tpa Bob");
    assertTrue(ann.player.at.heard(RunHere.class), "none of that used up the typed line");
  }

  @Test
  void onlyWhatWasTypedOrMayStartFromAMenuIsCarriedOver() {
    ann.follow("Bob", "op Ann");
    assertTrue(
        stayed(Stayed.REFUSED)
            .reason()
            .contains("add op to menu-commands in the proxy's config.yml"));
    ann.follow("Bob", "home Bob\nop Ann");
    assertTrue(stayed(Stayed.REFUSED).reason().contains("control characters"));
    ann.follow("Bob", "tpa Bob", order("tell"));
    assertTrue(stayed(Stayed.REFUSED).reason().contains("placeholders"));
    ann.follow("Bob", "home Bob");
    assertEquals("home Bob", ann.player.at.next(RunHere.class).line());
  }

  @Test
  void aTypedCommandDoesNotGetAroundALostServerCommand() {
    proxy.withoutServerCommand.add("Ann");
    ann.follow("Bob", "tpa Bob");
    var reason = stayed(Stayed.REFUSED).reason();
    assertTrue(reason.contains("may not use /server"), reason);
    assertTrue(reason.contains("add tpa to menu-commands in the proxy's config.yml"), reason);

    proxy.withoutServerCommand.clear();
    ann.follow("Bob", "tpa Bob");
    assertTrue(ann.player.at.heard(RunHere.class), "the typed line still counts");
  }

  @Test
  void aCommandOnTheListTakesEveryoneAlong() {
    proxy.withoutServerCommand.add("Ann");
    ann.follow("Bob", "tpa Bob");
    stayed(Stayed.REFUSED);

    proxy.write("config.yml", "menu-commands: [tpa]");
    proxy.reload();
    ann.follow("Bob", "tpa Bob");
    assertTrue(ann.player.at.heard(RunHere.class));
  }

  @Test
  void theListDoesNotGiveBackAServerCommandThatWasTakenAway() {
    proxy.withoutServerCommand.add("Ann");
    proxy.forbidden.add("send");
    proxy.write("config.yml", "menu-commands: [server, send]");
    proxy.reload();
    for (var command : List.of("server", "send")) {
      ann.player.types(command + " <p:n:Who? -follow>");
      ann.follow("Bob", command + " Bob");
      assertEquals("the player may not use /server", stayed(Stayed.REFUSED).reason());
    }
    proxy.commands.remove("server");
    ann.follow("Bob", "server Bob");
    assertEquals("the player may not use /server", stayed(Stayed.REFUSED).reason());
  }

  @Test
  void nobodyNeedsTheServerCommandToStay() {
    proxy.withoutServerCommand.add("Ann");
    proxy.join("Dan", "lobby");
    ann.follow("Dan", "tpa Dan");
    assertEquals("tpa Dan", ann.next(RunHere.class).line());
  }

  @Test
  void aCommandOfTheProxyIsRefused() {
    ann.player.types("msg <p:n:Who? -follow>");
    ann.follow("Bob", "msg Bob");
    assertTrue(stayed(Stayed.REFUSED).reason().contains("the proxy runs msg"));
  }

  @Test
  void aServerThatDoesNotLetThemInIsReported() {
    proxy.refusesConnections = true;
    ann.follow("Bob", "tpa Bob");
    stayed(Stayed.CANNOT_JOIN);
    assertFalse(ann.player.moveTo("pvp").heard(RunHere.class), "the command is dropped");
  }

  @Test
  void theCommandIsDroppedWhenArrivingTakesTenSeconds() {
    proxy.hanging.add("pvp");
    ann.follow("Bob", "tpa Bob");
    proxy.advance(9_999);
    proxy.reload();
    assertTrue(ann.player.moveTo("pvp").heard(RunHere.class), "a reload changes nothing");

    ann = ann.player.moveTo("lobby");
    ann.player.types("tpa <p:n:Who? -follow>");
    ann.follow("Bob", "tpa Bob");
    proxy.advance(10_000);
    assertFalse(ann.player.moveTo("pvp").heard(RunHere.class));
  }

  @Test
  void theCommandIsDroppedWhenTheyEndUpSomewhereElse() {
    proxy.hanging.add("pvp");
    ann.follow("Bob", "tpa Bob");
    ann.player.moveTo("games");
    assertFalse(ann.player.moveTo("pvp").heard(RunHere.class));
  }

  @Test
  void theCommandIsDroppedWhenTheyLeave() {
    proxy.hanging.add("pvp");
    ann.follow("Bob", "tpa Bob");
    ann.player.quit();
    assertFalse(proxy.join("Ann", "pvp").heard(RunHere.class));
  }

  @Test
  void itWaitsForTheServerToAnswerTheGreeting() {
    proxy.servers.get("pvp").reports = false;
    ann.follow("Bob", "tpa Bob");
    var there = ann.player.at;
    proxy.advance(5_000);
    assertFalse(there.heard(RunHere.class));
    there.report();
    assertTrue(there.heard(RunHere.class));
  }

  @Test
  void ordersWaitForTheCommandToSucceedThere() {
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    var there = ann.player.at;
    assertEquals(List.of(), proxy.ran);
    there.say(ran(there, true));
    assertEquals(List.of("console: alert Ann"), proxy.ran, "only once");
  }

  @Test
  void ordersAreSkippedWhenItFailed() {
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    var report = ran(ann.player.at, false);
    ann.player.at.say(new RanHere(report.number(), true));
    assertEquals(List.of(), proxy.ran);
  }

  @Test
  void aLateArrivalStillLeavesTimeForTheCommandToRun() {
    proxy.hanging.add("pvp");
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    proxy.advance(9_900);
    var there = ann.player.moveTo("pvp");
    proxy.advance(500);
    ran(there, true);
    assertEquals(List.of("console: alert Ann"), proxy.ran);
  }

  @Test
  void onlyTheServerTheyWentToCanSayThatItRan() {
    proxy.hanging.add("pvp");
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    ann.say(new RanHere(1, true));
    var there = ann.player.moveTo("pvp");
    long number = there.next(RunHere.class).number();
    assertEquals(1, number);
    bob.say(new RanHere(number, true));
    there.say(new RanHere(number + 1, true));
    assertEquals(List.of(), proxy.ran);
    there.say(new RanHere(number, true));
    assertEquals(List.of("console: alert Ann"), proxy.ran);
  }

  @Test
  void aSecondFollowLeavesTheOrdersOfTheFirstAlone() {
    ann.follow("Bob", "tpa Bob", order("tell", "first"));
    var there = ann.player.at;
    var first = there.next(RunHere.class);
    ann.player.types("tpa <p:n:Who? -follow>");
    there.follow("Bob", "tpa Bob", order("tell", "second"));
    var second = there.next(RunHere.class);
    there.say(new RanHere(first.number(), true));
    assertEquals(List.of("console: alert first"), proxy.ran);
    there.say(new RanHere(second.number(), true));
    assertEquals(List.of("console: alert first", "console: alert second"), proxy.ran);
  }

  @Test
  void aSecondFollowThatFailsDoesNotTakeOrdersAlong() {
    ann.follow("Bob", "tpa Bob", order("tell", "first"));
    var there = ann.player.at;
    var first = there.next(RunHere.class);
    ann.player.types("tpa <p:n:Who? -follow>");
    proxy.join("Dan", "games");
    proxy.hanging.add("games");
    there.follow("Dan", "tpa Dan", order("tell", "second"));
    there.say(new RanHere(first.number(), true));
    assertEquals(List.of("console: alert first"), proxy.ran);
    assertFalse(there.heard(FollowResult.class), "the second is still on its way");
  }

  @Test
  void aServerTheyHaveLeftSinceCannotSayThatItRan() {
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    long number = ann.player.at.next(RunHere.class).number();
    ann.player.moveTo("lobby").say(new RanHere(number, true));
    ann.player.moveTo("pvp").say(new RanHere(number, true));
    assertEquals(List.of(), proxy.ran);
  }

  @Test
  void nothingIsLeftBehind() {
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    proxy.advance(20_000);
    assertEquals(0, proxy.waiting());
    ran(ann.player.at, true);
    assertEquals(List.of(), proxy.ran);
  }

  @Test
  void aServerThatKicksThemAtTheLoginIsReportedAtOnce() {
    proxy.kicking.add("pvp");
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    assertFalse(ann.heard(FollowResult.class), "the proxy calls this a success");
    proxy.core.refused(bob.player, "pvp");
    proxy.core.refused(ann.player, "games");
    assertFalse(ann.heard(FollowResult.class), "someone else, or somewhere else");
    proxy.core.refused(ann.player, "pvp");
    stayed(Stayed.CANNOT_JOIN);
    assertFalse(ann.player.moveTo("pvp").heard(RunHere.class));
    proxy.advance(20_000);
    assertFalse(ann.heard(FollowResult.class), "answered once");
  }

  @Test
  void silenceIsReportedAfterTenSeconds() {
    for (var how : List.of(proxy.kicking, proxy.hanging)) {
      how.add("pvp");
      ann.player.types("tpa <p:n:Who? -follow>");
      ann.follow("Bob", "tpa Bob");
      proxy.advance(9_999);
      assertFalse(ann.heard(FollowResult.class));
      proxy.advance(1);
      stayed(Stayed.CANNOT_JOIN);
      how.clear();
    }
  }

  @Test
  void aSecondFollowAnswersTheFirst() {
    proxy.hanging.add("pvp");
    ann.follow("Bob", "tpa Bob");
    ann.player.types("tpa <p:n:Who? -follow>");
    ann.follow("Bob", "tpa Bob");
    stayed(Stayed.CANNOT_JOIN);
    assertFalse(ann.heard(FollowResult.class), "the second is still on its way");
    assertTrue(ann.player.moveTo("pvp").heard(RunHere.class));
  }

  @Test
  void nobodyIsToldAfterTheyMoved() {
    proxy.servers.get("pvp").reports = false;
    ann.follow("Bob", "tpa Bob");
    var there = ann.player.at;
    proxy.advance(10_000);
    assertFalse(ann.heard(FollowResult.class));
    there.report();
    assertFalse(there.heard(FollowResult.class));
  }

  @Test
  void aTargetOnAServerThatIsNotLinkedIsGone() {
    proxy.write("config.yml", "{ menu-commands: [home], show-unreported-players: true }");
    proxy.reload();
    proxy.servers.get("games").plugin = false;
    proxy.join("Dan", "games");
    proxy.advance(5_000);
    assertEquals(List.of("Bob", "Dan"), ann.names(""), "listed, but nobody there can run it");
    ann.follow("Dan", "tpa Dan");
    stayed(Stayed.GONE);
  }

  @Test
  void ordersStayTheOnesThatWereCheckedWhenTheFileChanges() {
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    proxy.write("presets.json", CommandsTest.PRESETS.replace("alert", "msg"));
    proxy.reload();
    ran(ann.player.at, true);
    assertEquals(List.of("console: alert Ann"), proxy.ran);
  }

  /** The seat was looked up before the reload, and the report handled after it. */
  @Test
  void aReportThatMeetsAReloadDoesNotUseUpTheCommand() throws InterruptedException {
    proxy.servers.get("pvp").reports = false;
    ann.follow("Bob", "tpa Bob");
    var there = ann.player.at;
    var report = new Thread(there::report);
    synchronized (proxy.core) {
      report.start();
      while (report.isAlive() && report.getState() != Thread.State.BLOCKED) Thread.sleep(1);
      proxy.reload();
    }
    report.join();
    assertFalse(there.heard(RunHere.class));
    there.report();
    assertEquals("tpa Bob", there.next(RunHere.class).line());
  }
}

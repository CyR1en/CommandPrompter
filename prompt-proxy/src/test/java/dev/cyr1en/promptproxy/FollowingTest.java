package dev.cyr1en.promptproxy;

import static dev.cyr1en.promptproxy.CommandsTest.order;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
  void onTheSameServerItSimplyRuns() {
    proxy.join("Dan", "lobby");
    ann.follow("Dan", "tpa Dan");
    assertEquals(ann, ann.player.at);
    assertEquals("tpa Dan", ann.next(RunHere.class).line());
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
    assertTrue(stayed(Stayed.REFUSED).reason().contains("op is not on menu-commands"));
    ann.follow("Bob", "home Bob\nop Ann");
    assertTrue(stayed(Stayed.REFUSED).reason().contains("control characters"));
    ann.follow("Bob", "tpa Bob", order("tell"));
    assertTrue(stayed(Stayed.REFUSED).reason().contains("placeholders"));
    ann.follow("Bob", "home Bob");
    assertEquals("home Bob", ann.player.at.next(RunHere.class).line());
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
    there.say(new RanHere(true));
    there.say(new RanHere(true));
    assertEquals(List.of("console: alert Ann"), proxy.ran);
  }

  @Test
  void ordersAreSkippedWhenItFailed() {
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    ann.player.at.say(new RanHere(false));
    ann.player.at.say(new RanHere(true));
    assertEquals(List.of(), proxy.ran);
  }

  @Test
  void aLateArrivalStillLeavesTimeForTheCommandToRun() {
    proxy.hanging.add("pvp");
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    proxy.advance(9_900);
    var there = ann.player.moveTo("pvp");
    proxy.advance(500);
    there.say(new RanHere(true));
    assertEquals(List.of("console: alert Ann"), proxy.ran);
  }

  @Test
  void onlyTheServerTheyWentToCanSayThatItRan() {
    proxy.hanging.add("pvp");
    ann.follow("Bob", "tpa Bob", order("tell", "Ann"));
    ann.say(new RanHere(true));
    bob.say(new RanHere(true));
    assertEquals(List.of(), proxy.ran);
    ann.player.moveTo("pvp").say(new RanHere(true));
    assertEquals(List.of("console: alert Ann"), proxy.ran);
  }

  @Test
  void nothingIsLeftBehind() {
    ann.follow("Bob", "tpa Bob");
    proxy.advance(20_000);
    assertEquals(0, proxy.waiting());
    ann.player.at.say(new RanHere(true));
    assertEquals(List.of(), proxy.ran);
  }
}

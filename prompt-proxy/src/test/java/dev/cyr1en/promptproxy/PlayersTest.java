package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.ListPlayers;
import dev.cyr1en.promptnetwork.Message.ListResult;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a player gets to see, and who may be picked. */
class PlayersTest {
  private static final String VIP = "lpgvip;";

  @TempDir Path folder;
  private FakeProxy proxy;
  private FakeProxy.Connection ann;
  private FakeProxy.Connection bob;

  @BeforeEach
  void start() {
    proxy = new FakeProxy(folder).start("groups: { fun: [pvp, games] }", null);
    ann = proxy.join("Ann", "lobby");
    bob = proxy.join("Bob", "pvp");
  }

  private FakeProxy.Server server(String name) {
    return proxy.servers.get(name);
  }

  @Test
  void listsEveryServerSortedByNameWithWhatTheirServerSaysAboutThem() {
    proxy.join("cleo", "games");
    proxy.join("Dan", "lobby");
    assertEquals(List.of("Bob", "cleo", "Dan"), ann.names(""));
    var row = ann.list("bob", 0, 45, false, "").rows().get(0);
    assertEquals(
        new ListResult.Row(FakeProxy.idOf("Bob"), "Bob", "pvp", "skin-Bob", "label of Bob"), row);
  }

  @Test
  void leavesOutTheViewerOnlyWhenAsked() {
    ann.say(new ListPlayers(9, "", 0, 45, false, false, List.of(), ""));
    var all = ann.next(ListResult.class);
    assertEquals(9, all.request());
    assertEquals(2, all.total());
    assertEquals(1, ann.list("", 0, 45, false, "").total());
  }

  @Test
  void searchMatchesPlayersAndServersInAnyCase() {
    proxy.join("Pvpfan", "games");
    assertEquals(2, ann.list("PVP", 0, 45, false, "").total());
    assertEquals(0, ann.list("nobody", 0, 45, false, "").total());
  }

  @Test
  void aPageHoldsAtMost45AndTheTotalCountsAll() {
    for (int i = 10; i < 70; i++) proxy.join("P" + i, "games");
    var first = ann.list("", 0, 1000, false, "", "games");
    assertEquals(Message.PAGE, first.rows().size());
    assertEquals(60, first.total());
    assertEquals("P10", first.rows().get(0).name());
    var second = ann.list("", 45, 45, false, "", "games");
    assertEquals(15, second.rows().size());
    assertEquals("P55", second.rows().get(0).name());
  }

  @Test
  void numbersNobodyExpectsGiveAnEmptyOrTheFirstPage() {
    assertEquals(1, ann.list("", -5, 45, false, "").rows().size());
    assertEquals(0, ann.list("", 0, -1, false, "").rows().size());
    assertEquals(0, ann.list("", Integer.MAX_VALUE, Integer.MAX_VALUE, false, "").rows().size());
    assertEquals(0, ann.list("", Integer.MIN_VALUE, Integer.MIN_VALUE, false, "").rows().size());
    assertEquals(List.of(), proxy.log);
  }

  @Test
  void aServerNameAGroupOrSeveralSayWhere() {
    proxy.join("Cleo", "games");
    proxy.join("Dan", "lobby");
    assertEquals(List.of("Bob"), ann.names("", "PVP"));
    assertEquals(List.of("Bob", "Cleo"), ann.names("", "Fun"));
    assertEquals(List.of("Cleo", "Dan"), ann.names("", "games", "lobby"));
    assertEquals("nowhere", ann.list("", 0, 45, false, "", "pvp", "nowhere").unknownServer());
    assertEquals(List.of(), server("pvp").asked, "this never leaves the proxy");
  }

  @Test
  void aVanishedPlayerIsNeitherListedNorCountedNorPicked() {
    server("pvp").vanished.add("Bob");
    bob.report();
    assertEquals(0, ann.list("", 0, 45, false, "").total());
    assertNull(ann.confirm("Bob", ""));
    server("pvp").vanished.clear();
    bob.report();
    assertEquals("pvp", ann.confirm("Bob", ""));
  }

  @Test
  void aVanishedPlayerIsHiddenOnTheirOwnServerToo() {
    var dan = proxy.join("Dan", "pvp");
    assertEquals(List.of("Ann", "Bob"), dan.names(""));
    server("pvp").vanished.add("Bob");
    bob.report();
    assertEquals(List.of("Ann"), dan.names(""));
  }

  @Test
  void playersOnAServerThatIsNotLinkedAreLeftOutUnlessAllowed() {
    server("games").plugin = false;
    proxy.join("Cleo", "games");
    assertEquals(List.of("Bob"), ann.names(""));
    assertNull(ann.confirm("Cleo", ""));

    proxy.write("config.yml", "show-unreported-players: true");
    proxy.reload();
    assertEquals(List.of("Bob"), ann.names(""), "their server may still say they are vanished");
    proxy.advance(5_000);
    assertEquals(List.of("Bob", "Cleo"), ann.names(""));
    assertEquals("games", ann.confirm("Cleo", ""));
    assertNull(ann.confirm("Cleo", VIP), "nobody there can check a filter");
    assertEquals(List.of("games"), ann.list("", 0, 45, true, VIP).silent());
  }

  @Test
  void hiddenPermittedAndRestrictedServersHideTheirPlayers() {
    proxy.join("Cleo", "games");
    proxy.write("config.yml", "servers: { pvp: { hidden: true }, games: { permission: see } }");
    proxy.reload();
    assertEquals(List.of(), ann.names(""));
    assertEquals(List.of(), ann.names("", "pvp"), "not even when a tag names it");
    assertNull(ann.confirm("Bob", ""));
    ann.player.permissions.add("see");
    assertEquals(List.of("Cleo"), ann.names(""));
    proxy.restricted.add("games");
    assertEquals(List.of(), ann.names(""));
  }

  @Test
  void playersOnTheSameServerAlwaysSeeEachOther() {
    proxy.join("Dan", "pvp");
    proxy.write("config.yml", "servers: { pvp: { hidden: true } }");
    proxy.reload();
    proxy.restricted.add("pvp");
    assertEquals(List.of("Ann", "Dan"), bob.names(""));
    assertEquals("pvp", bob.confirm("Dan", ""));
  }

  @Test
  void aServerAnswersOnlyForItsOwnPlayers() {
    proxy.join("Cleo", "games");
    server("pvp").passing.put(VIP, Set.of("Cleo", "Ann"));
    server("games").passing.put(VIP, Set.of());
    assertEquals(List.of(), ann.names(VIP));
    server("pvp").passing.put(VIP, Set.of("Bob"));
    assertEquals(List.of("Bob"), ann.names(VIP));
  }

  @Test
  void onlyServersThatCouldHaveAMatchAreAsked() {
    proxy.join("Cleo", "games");
    proxy.write("config.yml", "servers: { games: { hidden: true } }");
    proxy.reload();
    ann.names(VIP);
    assertEquals(List.of(VIP), server("pvp").asked);
    assertEquals(List.of(), server("games").asked);
    assertEquals(List.of(), server("lobby").asked, "there is only the viewer");
  }

  @Test
  void answersAreReusedForFiveSecondsUnlessAskedAgain() {
    server("pvp").passing.put(VIP, Set.of("Bob"));
    ann.list("", 0, 45, false, VIP);
    proxy.advance(4_999);
    ann.list("b", 0, 45, false, VIP);
    assertEquals(1, server("pvp").asked.size());
    ann.list("", 0, 45, true, VIP);
    assertEquals(2, server("pvp").asked.size());
    ann.list("", 0, 45, false, "tt");
    assertEquals(3, server("pvp").asked.size(), "another filter");
    proxy.advance(5_000);
    ann.list("", 0, 45, false, "tt");
    assertEquals(4, server("pvp").asked.size());
  }

  @Test
  void aServerThatMakesTheOthersSearchAllTheTimeGetsNoAnswerForAWhile() {
    for (int i = 0; i < 25; i++) {
      ann.names("tt");
      ann.confirm("Bob", "");
    }
    ann.say(new ListPlayers(1, "", 0, 45, true, true, List.of(), "tt"));
    ann.say(new Message.Confirm(2, "Bob", List.of(), ""));
    assertEquals(50, server("pvp").asked.size());
    assertEquals(List.of(), ann.inbox, "none is better than a wrong one");
    assertTrue(proxy.log.get(0).contains("asks others too often (Ann on lobby)"));
    ann.list("b", 0, 45, false, "tt");
    ann.names("");
    assertEquals(50, server("pvp").asked.size(), "these need no other server");
    proxy.join("Dan", "lobby").names("tt");
    proxy.advance(1_000);
    ann.names("tt");
    assertEquals("pvp", ann.confirm("Bob", ""));
  }

  @Test
  void aServerThatStaysSilentIsLeftOutAndNamedAfter750Millis() {
    proxy.join("Cleo", "games");
    server("pvp").passing.put(VIP, Set.of("Bob"));
    server("games").answers = false;
    ann.say(new ListPlayers(1, "", 0, 45, true, true, List.of(), VIP));
    proxy.advance(749);
    assertFalse(ann.heard(ListResult.class));
    proxy.advance(1);
    var result = ann.next(ListResult.class);
    assertEquals(List.of("games"), result.silent());
    assertEquals(1, result.total());
  }

  @Test
  void aServerThatCouldNotAskAllOfItsPlayersIsNamedNextToThoseItListed() {
    server("pvp").passing.put(VIP, Set.of("Bob"));
    server("pvp").complete = false;

    var result = ann.list("", 0, 45, true, VIP);

    assertEquals(List.of("pvp"), result.silent());
    assertEquals(List.of("Bob"), result.rows().stream().map(ListResult.Row::name).toList());
  }

  @Test
  void clientsThatKeepTheirServerFromAnsweringDoNotSilenceItForLong() {
    server("pvp").passing.put(VIP, Set.of("Bob"));
    for (int i = 0; i < 5; i++) proxy.join("Early" + i, "pvp").muted = true;
    int silent = 0;
    while (silent <= 5 && isSilent()) silent++;
    assertTrue(silent <= 5, "each of them once at most");
    for (int i = 0; i < 5; i++) proxy.join("Late" + i, "pvp").muted = true;
    for (int i = 0; i < 5; i++) assertFalse(isSilent(), "Bob's connection is known to work");
    server("pvp").answers = false;
    for (int i = 0; i < 3; i++) assertTrue(isSilent());
    server("pvp").answers = true;
    silent = 0;
    while (silent <= 10 && isSilent()) silent++;
    assertTrue(silent <= 10, "each of them once at most, although Bob's went unanswered as well");
    for (int i = 0; i < 5; i++) assertFalse(isSilent(), "and Bob's is known to work again");
  }

  private boolean isSilent() {
    ann.say(new ListPlayers(1, "", 0, 45, true, true, List.of("pvp"), VIP));
    proxy.advance(750);
    var result = ann.next(ListResult.class);
    assertEquals(result.silent().isEmpty() ? 1 : 0, result.total());
    return !result.silent().isEmpty();
  }

  @Test
  void aPickIsCheckedOnThePlayersOwnServer() {
    server("pvp").passing.put(VIP, Set.of("Bob"));
    assertEquals("pvp", ann.confirm("bob", VIP));
    assertEquals("pvp", ann.confirm(FakeProxy.idOf("Bob").toString(), VIP, "fun"));
    assertNull(ann.confirm("Bob", VIP, "games"));
    assertNull(ann.confirm("Bob", VIP, "nowhere"));
    assertNull(ann.confirm("Bob", "tt"));
    assertNull(ann.confirm("Nobody", ""));
    server("pvp").vanished.add("Bob"); // and has not reported it yet
    assertNull(ann.confirm("Bob", ""));
  }

  @Test
  void aPickThatIsNotCheckedInTimeHasNoAnswer() {
    server("pvp").answers = false;
    ann.say(new Message.Confirm(1, "Bob", List.of(), ""));
    proxy.advance(749);
    assertFalse(ann.heard(Message.ConfirmResult.class));
    proxy.advance(1);
    assertEquals(Message.ConfirmResult.noAnswer(1), ann.next(Message.ConfirmResult.class));
    // The late answer changes nothing.
    bob.say(new Message.CheckResult(bob.next(Message.Check.class).question(), true));
    assertFalse(ann.heard(Message.ConfirmResult.class));
  }

  @Test
  void aSilentServerDoesNotGiveAwayWhoHasGone() {
    var refused = new Message.ConfirmResult(1, null);
    server("pvp").answers = false;
    ann.say(new Message.Confirm(1, "Bob", List.of(), ""));
    server("pvp").vanished.add("Bob");
    bob.report();
    proxy.advance(750);
    assertEquals(refused, ann.next(Message.ConfirmResult.class), "as if offline");

    server("pvp").vanished.clear();
    bob.report();
    ann.say(new Message.Confirm(1, "Bob", List.of(), ""));
    bob.player.quit();
    proxy.advance(750);
    assertEquals(refused, ann.next(Message.ConfirmResult.class));
  }

  @Test
  void aPlayerWhoMovesOrVanishesDuringTheCheckIsRefused() {
    server("pvp").answers = false;
    ann.say(new Message.Confirm(1, "Bob", List.of(), ""));
    long question = bob.next(Message.Check.class).question();
    server("pvp").vanished.add("Bob");
    bob.report();
    bob.say(new Message.CheckResult(question, true));
    assertNull(ann.next(Message.ConfirmResult.class).found());

    server("pvp").vanished.clear();
    bob.report();
    ann.say(new Message.Confirm(1, "Bob", List.of("pvp"), ""));
    bob.player.moveTo("games");
    proxy.advance(750);
    assertNull(ann.next(Message.ConfirmResult.class).found());
  }

  /** The answer can come over the connection of somebody else, who is still there. */
  @Test
  void aPlayerWhoHasLeftWhenTheirServerSaysYesIsRefused() {
    proxy.write("config.yml", "servers: { games: { hidden: true } }");
    assertEquals("pvp", ann.confirm("Bob", ""), "and from now on Bob's connection is asked");
    server("pvp").answers = false;
    List<Consumer<FakeProxy.Player>> ways =
        List.of(who -> who.moveTo("lobby"), who -> who.moveTo("games"), FakeProxy.Player::quit);
    for (int i = 0; i < ways.size(); i++) {
      var picked = proxy.join("Eve" + i, "pvp").player;
      ann.say(new Message.Confirm(1, picked.name, List.of(), ""));
      long question = bob.next(Message.Check.class).question();
      ways.get(i).accept(picked);
      bob.say(new Message.CheckResult(question, true));
      assertEquals(
          new Message.ConfirmResult(1, null), ann.next(Message.ConfirmResult.class), picked.name);
    }
  }

  @Test
  void aClientThatStopsReadingCannotKeepItsPlayerFromBeingPicked() {
    for (var muted : List.of(bob, proxy.join("Dan", "pvp"))) {
      for (int i = 0; i < 5; i++) proxy.join(muted.player.name + i, "pvp");
      muted.muted = true;
      int unanswered = 0;
      for (int i = 0; i < 20; i++) if (!stands(muted.player.name)) unanswered++;
      assertTrue(unanswered <= 1, unanswered + " clicks on " + muted.player.name);
    }
  }

  private boolean stands(String target) {
    ann.say(new Message.Confirm(1, target, List.of(), ""));
    proxy.advance(750);
    var result = ann.next(Message.ConfirmResult.class);
    assertEquals(result.silent(), result.found() == null);
    return !result.silent();
  }

  @Test
  void onlyTheConnectionThatWasAskedMayAnswerAndOnlyWhatWasAsked() {
    assertEquals("pvp", ann.confirm("Bob", ""));
    server("pvp").answers = false;
    var dan = proxy.join("Dan", "pvp");
    ann.say(new Message.Confirm(1, "Bob", List.of(), ""));
    long question = bob.next(Message.Check.class).question();
    dan.say(new Message.CheckResult(question, true));
    bob.say(new Message.QueryResult(question, true, List.of()));
    assertFalse(ann.heard(Message.ConfirmResult.class));
    bob.say(new Message.CheckResult(question, true));
    assertEquals("Bob", ann.next(Message.ConfirmResult.class).found().name());
  }

  @Test
  void whatAServerSaysAboutItsPlayerCannotBreakAPage() {
    bob.say(new Message.State(true, "s".repeat(60_000), "\u2605".repeat(151), "<", ">"));
    var row = ann.list("", 0, 45, false, "").rows().get(0);
    assertEquals("", row.skin());
    assertEquals("", row.label());
    bob.say(new Message.State(true, "f".repeat(64), "\u2605".repeat(150), "<", ">"));
    row = ann.list("", 0, 45, false, "").rows().get(0);
    assertEquals(64, row.skin().length());
    assertEquals(150, row.label().length());
  }

  @Test
  void aFullPageOfTheLongestRowsIsSent() {
    for (int i = 10; i < 60; i++) {
      var player = proxy.join("LongestNameIs_" + i, "games");
      player.say(new Message.State(true, "f".repeat(64), "\u2605".repeat(150), "<", ">"));
    }
    assertEquals(45, ann.list("", 0, 45, false, "", "games").rows().size());
    assertTrue(ann.frames.stream().allMatch(frame -> frame.length <= Link.TO_SERVER));
  }

  @Test
  void aVanishedPlayerIsNotListedWhereUnreportedOnesAre() {
    proxy.write("config.yml", "show-unreported-players: true");
    server("pvp").vanished.add("Bob");
    proxy.reload();
    proxy.advance(60_000);
    assertEquals(List.of(), ann.names(""));
    assertNull(ann.confirm("Bob", ""));
    assertEquals(1, ann.servers(0, 1).rows().size());
  }

  @Test
  void anAnswerIsNotReusedForOtherServers() {
    proxy.join("Cleo", "games");
    server("pvp").passing.put(VIP, Set.of("Bob"));
    server("games").passing.put(VIP, Set.of("Cleo"));
    assertEquals(1, ann.list("", 0, 45, false, VIP, "pvp").total());
    assertEquals(2, ann.list("", 0, 45, false, VIP, "fun").total());
    assertEquals(List.of(VIP, VIP), server("pvp").asked);
  }

  @Test
  void aServerThatMayNotBeKnownAboutLooksLikeOneThatDoesNotExist() {
    proxy.write(
        "config.yml",
        "servers: { games: { hidden: true } }\n"
            + "groups: { secret: [games], fun: [pvp, games], none: [nowhere] }");
    proxy.reload();
    proxy.join("Cleo", "games");
    for (var name : List.of("nowhere", "games", "Games", "secret", "none")) {
      assertEquals(name, ann.list("", 0, 45, false, "", "pvp", name).unknownServer(), name);
      assertNull(ann.confirm("Bob", "", name), name);
      assertNull(ann.confirm("Cleo", "", name), name);
    }
    assertEquals(List.of("Bob"), ann.names("", "fun"), "the part they may know about");
    assertEquals(List.of(), ann.names("", "lobby"));
  }

  @Test
  void aFilterThatIsTooLongCountsAgainstTheOneWhoAsks() {
    proxy.log.clear();
    var who = "x".repeat(5_000);
    for (int i = 0; i < 10; i++) {
      ann.say(new Message.Confirm(i, "Bob", List.of(), who));
      ann.say(new ListPlayers(i, "", 0, 45, true, true, List.of(), who));
    }
    assertEquals(5, proxy.log.size());
    assertTrue(proxy.log.stream().allMatch(line -> line.contains("Ann on lobby")));
    assertEquals(List.of(), server("pvp").asked);
    proxy.core.received(bob.player, new byte[60]);
    assertTrue(proxy.log.get(5).contains("Bob on pvp"), "Bob's own problems are still logged");
  }

  @Test
  void aReloadTakesNobodyOffTheLists() {
    proxy.join("Cleo", "pvp");
    server("pvp").vanished.add("Cleo");
    proxy.players.get(FakeProxy.idOf("Cleo")).at.report();
    server("pvp").reports = false;
    var before = ann.list("", 0, 45, true, "");
    proxy.reload();
    assertEquals(before, ann.list("", 0, 45, true, ""));
    assertEquals(List.of("Bob"), ann.names(""), "someone vanished stays so");
    assertEquals("pvp", ann.confirm("Bob", ""));
  }

  @Test
  void aReloadForgetsWhoPassedAFilter() {
    server("pvp").passing.put(VIP, Set.of("Bob"));
    assertEquals(1, ann.list("", 0, 45, false, VIP).total());
    proxy.write("config.yml", "servers: { pvp: { hidden: true } }");
    proxy.reload();
    assertEquals(0, ann.list("", 0, 45, false, VIP).total());
    assertEquals(List.of(VIP), server("pvp").asked);
  }
}

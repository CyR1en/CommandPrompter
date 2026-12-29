package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Order;
import dev.cyr1en.promptnetwork.Message.Outcome;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Prompts in proxy commands, and the {@code run_on} commands that go with a finished one. */
class CommandsTest {
  static final String PRESETS =
      """
      { "post_commands": [
          { "id": "tell", "command": "alert {0}", "execute_as": "console", "run_on": "proxy" },
          { "id": "slow", "command": "/alert slow", "execute_as": "console", "run_on": "proxy",
            "delay_ticks": 10 },
          { "id": "self", "command": "/server {0}", "execute_as": "player", "run_on": "proxy" },
          { "id": "there", "command": "say {0} %x%", "execute_as": "console",
            "run_on": "{0.server}", "delay_ticks": 20 }] }
      """;

  /** What a server that read this file calls its commands. */
  private static final Map<String, String> HASHES =
      Map.of(
          "tell", Order.hashOf("proxy", true, true, 0, "alert {0}"),
          "slow", Order.hashOf("proxy", true, true, 10, "/alert slow"),
          "self", Order.hashOf("proxy", false, false, 0, "/server {0}"),
          "there", Order.hashOf("{0.server}", true, true, 20, "say {0} %x%"));

  private static final String NOT_THERE =
      "the proxy has no such command, did not allow it, or could not run it";

  private static final String OTHERWISE =
      "the server's copy of presets.json says something else there";

  @TempDir Path folder;
  private FakeProxy proxy;
  private FakeProxy.Connection ann;

  @BeforeEach
  void start() {
    proxy = new FakeProxy(folder).start("menu-commands: [send]", PRESETS);
    ann = proxy.join("Ann", "lobby");
  }

  static Order order(String id, String... values) {
    return new Order("post_commands/" + id, HASHES.get(id), null, List.of(values));
  }

  static Order there(String picked, String... values) {
    var id = FakeProxy.idOf(picked);
    return new Order("post_commands/there", HASHES.get("there"), id, List.of(values));
  }

  /** Checks that the console says why this shared command did not run, and nothing else. */
  private void didNotRun(String id, String reason) {
    var said = "post_commands/" + id + " did not run: " + reason + " (Ann on lobby)";
    assertEquals(List.of(said), proxy.log);
    proxy.log.clear();
  }

  private void refused(String reason, String line, Order... orders) {
    int before = proxy.ran.size();
    var result = ann.run(line, orders);
    assertEquals(Outcome.REFUSED, result.outcome(), line);
    assertTrue(result.reason().contains(reason), result.reason());
    assertEquals(before, proxy.ran.size());
  }

  // ---- Prompts ------------------------------------------------------------------------------

  @Test
  void aTagInAProxyCommandGoesToTheServerAndRunsOnceWhenFinished() {
    assertTrue(ann.player.types("server <srv:Where to?>"));
    assertEquals("server <srv:Where to?>", ann.next(Message.Prompt.class).line());
    assertEquals(Outcome.ACCEPTED, ann.run("server pvp").outcome());
    assertEquals(List.of("Ann: server pvp"), proxy.ran);
    refused("did not type", "server pvp");
  }

  @Test
  void anAcceptedCommandRunsOnlyWhenTheServerSaysGo() {
    assertEquals(Outcome.ACCEPTED, ann.propose(7, "send Bob", order("tell", "x")).outcome());
    assertEquals(Outcome.ACCEPTED, ann.propose(8, "send Cleo").outcome());
    assertEquals(Outcome.REFUSED, ann.go(9).outcome());
    assertEquals(List.of(), proxy.ran);
    assertEquals(Outcome.ACCEPTED, ann.go(7).outcome());
    assertEquals(Outcome.REFUSED, ann.go(7).outcome(), "it runs once");
    assertEquals(List.of("Ann: send Bob", "console: alert x"), proxy.ran);
  }

  /** Only then does the server know whether it may run what is for a finished prompt. */
  @Test
  void theServerHearsHowACommandWentOnceItIsOver() {
    var pending = new CompletableFuture<Boolean>();
    proxy.slow.put("send", pending);
    ann.propose(7, "send Bob", order("tell", "x"));
    ann.say(new Message.Go(8, 7));
    proxy.advance(999);
    assertEquals(List.of("Ann: send Bob"), proxy.ran);
    assertFalse(ann.heard(Message.RunResult.class), "nobody knows yet");
    proxy.onRun = line -> assertTrue(ann.heard(Message.RunResult.class), line);
    pending.complete(true);
    assertEquals(Outcome.ACCEPTED, ann.next(Message.RunResult.class).outcome());
    assertEquals(List.of("Ann: send Bob", "console: alert x"), proxy.ran);
  }

  /** The player may go only after the server has heard of it. A command could wait for that. */
  @Test
  void aCommandThatTakesASecondCountsAsOneThatWentWell() {
    var pending = new CompletableFuture<Boolean>();
    proxy.slow.put("send", pending);
    ann.propose(7, "send Bob", order("tell", "x"));
    ann.say(new Message.Go(8, 7));
    proxy.advance(1_000);
    assertEquals(Outcome.ACCEPTED, ann.next(Message.RunResult.class).outcome());
    assertEquals(List.of("Ann: send Bob"), proxy.ran, "but it is not over yet");
    pending.complete(false);
    assertFalse(ann.heard(Message.RunResult.class));
    assertEquals(List.of("Ann: send Bob", "console: alert x"), proxy.ran, "like on the server");
  }

  @Test
  void aCommandThatIsRefusedDoesNotRunWhateverTheServerSays() {
    assertEquals(Outcome.REFUSED, ann.propose(7, "server pvp").outcome());
    assertEquals(Outcome.REFUSED, ann.go(7).outcome());
    assertEquals(List.of(), proxy.ran);
  }

  /** The server waits for five seconds before it gives up. The command may not run after that. */
  @Test
  void anAcceptedCommandIsForgottenAfterThreeSeconds() {
    ann.propose(7, "send Bob");
    proxy.advance(2_999);
    ann.propose(8, "send Cleo");
    proxy.advance(1);
    assertEquals(Outcome.REFUSED, ann.go(7).outcome());
    assertEquals(List.of(), proxy.ran);
    assertEquals(Outcome.ACCEPTED, ann.go(8).outcome());
    assertEquals(List.of("Ann: send Cleo"), proxy.ran);
    proxy.advance(5_000);
    assertEquals(0, proxy.waiting());
  }

  @Test
  void anAcceptedCommandIsForgottenWithTheConnection() {
    var bob = proxy.join("Bob", "lobby");
    ann.propose(7, "send Ann");
    assertEquals(Outcome.REFUSED, bob.go(7).outcome());
    ann.propose(8, "send Bob");
    var there = ann.player.moveTo("pvp");
    assertEquals(Outcome.REFUSED, there.go(7).outcome());
    assertEquals(Outcome.REFUSED, there.go(8).outcome());
    there.propose(9, "send Bob");
    proxy.reload();
    assertEquals(Outcome.REFUSED, there.go(9).outcome());
    assertEquals(List.of(), proxy.ran);
  }

  /** Every plugin has its say before the server runs what is for a finished prompt. */
  @Test
  void anotherPluginOnTheProxyMayCancelACommand() {
    proxy.others = line -> CompletableFuture.completedFuture(null);
    assertEquals(Outcome.ACCEPTED, ann.propose(7, "send Bob", order("tell", "x")).outcome());
    assertEquals(Outcome.CANCELLED, ann.go(7).outcome());
    assertEquals(Outcome.REFUSED, ann.go(7).outcome());
    assertEquals(List.of(), proxy.ran);
    assertTrue(proxy.core.mayLeave(ann.player).isDone(), "nobody stays for it");
  }

  @Test
  void anotherPluginOnTheProxyMayChangeACommand() {
    proxy.others = line -> CompletableFuture.completedFuture(line + " pvp");
    ann.run("send Bob", order("tell", "x"));
    assertEquals(List.of("Ann: send Bob pvp", "console: alert x"), proxy.ran);
  }

  @Test
  void aCommandDoesNotRunIfAnotherPluginMakesItOneThatIsNotThereForThePlayer() {
    proxy.forbidden.add("alert");
    for (var changed : List.of("warp spawn", "alert hi")) {
      proxy.others = line -> CompletableFuture.completedFuture(changed);
      assertEquals(Outcome.NOT_MINE, ann.run("send Bob", order("tell", "x")).outcome());
      assertTrue(proxy.core.mayLeave(ann.player).isDone(), "nobody stays for it");
    }
    assertEquals(List.of(), proxy.ran);
  }

  @Test
  void aCommandDoesNotRunOnceThreeSecondsHavePassedWhateverTookSoLong() {
    var said = new CompletableFuture<String>();
    proxy.others = line -> said;
    ann.propose(7, "send Bob");
    proxy.advance(2_000);
    ann.say(new Message.Go(8, 7));
    proxy.advance(999);
    assertFalse(ann.heard(Message.RunResult.class), "nobody knows yet");
    proxy.advance(1);
    assertEquals(Outcome.REFUSED, ann.next(Message.RunResult.class).outcome());
    said.complete("send Bob");
    assertEquals(List.of(), proxy.ran);
    assertFalse(ann.heard(Message.RunResult.class));
    assertEquals(0, proxy.waiting());
  }

  /** The server has given up on it then, or is not the player's any more. */
  @Test
  void aCommandDoesNotRunWhenTheConnectionEndsWhileThePluginsAreAsked() {
    for (var ends : List.<Runnable>of(() -> ann.player.moveTo("pvp"), proxy::reload)) {
      var said = new CompletableFuture<String>();
      proxy.others = line -> said;
      ann.propose(7, "send Bob");
      ann.say(new Message.Go(8, 7));
      ends.run();
      said.complete("send Bob");
      assertTrue(proxy.core.mayLeave(ann.player).isDone(), "nobody stays for it");
      ann = ann.player.at;
    }
    assertEquals(List.of(), proxy.ran);
  }

  @Test
  void theWordToGoCountsHoweverMuchTheServerHasOpen() {
    proxy.slow.put("send", new CompletableFuture<>());
    for (int i = 0; i < 199; i++) {
      if (i % 50 == 0) proxy.advance(1_000);
      ann.propose(i, "send " + i);
      ann.say(new Message.Go(1_000 + i, i));
    }
    proxy.slow.clear();
    proxy.advance(1_000);
    ann.inbox.clear();
    assertEquals(Outcome.ACCEPTED, ann.propose(200, "send Bob").outcome());
    assertEquals(Outcome.ACCEPTED, ann.go(200).outcome());
    assertEquals("Ann: send Bob", proxy.ran.get(199));
  }

  @Test
  void aLineThatIsHandedBackRunsAsItWasTyped() {
    ann.player.types("alert <red>Hi");
    assertEquals(Outcome.ACCEPTED, ann.run("alert <red>Hi").outcome());
    assertEquals(List.of("Ann: alert <red>Hi"), proxy.ran);
  }

  @Test
  void otherCommandsAreLeftAlone() {
    assertFalse(ann.player.types("server pvp"));
    assertFalse(ann.player.types("warp <Where?>"), "the server's own command");
    assertFalse(ann.heard(Message.Prompt.class));
    proxy.servers.get("games").plugin = false;
    assertFalse(proxy.join("Bob", "games").player.types("server <Where?>"));
  }

  @Test
  void aCommandTheProxyDoesNotHaveIsHandedBack() {
    ann.player.types("warp <Where?>");
    assertEquals(Outcome.NOT_MINE, ann.run("warp spawn").outcome());
    assertEquals(Outcome.NOT_MINE, ann.run("").outcome());
    assertEquals(List.of(), proxy.ran);
  }

  @Test
  void aServerCannotFinishWhatWasNotTyped() {
    refused("add server to menu-commands in the proxy's config.yml", "server pvp");
    ann.player.types("server <Where?> now");
    refused("did not type", "server pvp");
    refused("did not type", "alert pvp now");
    refused("did not type", "server now then");
    assertEquals(Outcome.ACCEPTED, ann.run("server pvp now").outcome());
  }

  @Test
  void anotherLineTypedMeanwhileDoesNotSpoilAnOpenPrompt() {
    ann.player.types("msg <p:Who?>");
    ann.player.types("alert <red>Hi");
    ann.player.types("warp <Where?>");
    ann.player.types("msg <p:Who?> <What?> now");
    assertEquals(Outcome.ACCEPTED, ann.run("alert <red>Hi").outcome());
    proxy.reload();
    assertEquals(Outcome.ACCEPTED, ann.run("msg Bob").outcome());
    assertEquals(Outcome.ACCEPTED, ann.run("msg Bob hi now").outcome());
    refused("did not type", "msg Bob");
    refused("did not type", "alert <red>Hi");
  }

  @Test
  void eachTypedLineAllowsOneFinishedCommand() {
    ann.player.types("server <Where?>");
    ann.player.types("server <Where?>");
    ann.run("server pvp");
    proxy.reload();
    ann.run("server games");
    refused("did not type", "server pvp");
    assertEquals(List.of("Ann: server pvp", "Ann: server games"), proxy.ran);
  }

  @Test
  void onlyTheLastEightTypedLinesAreRemembered() {
    ann.player.types("server <Where?>");
    ann.player.types("msg <Who?>");
    for (int i = 0; i < 7; i++) ann.player.types("warp <Where?>");
    refused("did not type", "server pvp");
    assertEquals(Outcome.ACCEPTED, ann.run("msg Bob").outcome());
  }

  @Test
  void theOwnersListLetsMenusStartACommand() {
    assertEquals(Outcome.ACCEPTED, ann.run("Send Bob pvp").outcome());
  }

  @Test
  void aLineWithControlCharactersIsRefusedAndStaysTyped() {
    ann.player.types("alert <What?>");
    refused("control characters", "alert hi\nstop");
    refused("control characters", "send a\u0000b");
    assertEquals(Outcome.ACCEPTED, ann.run("alert hi").outcome());
  }

  @Test
  void aServerCannotCallOrdinaryCharactersTags() {
    var server = proxy.servers.get("lobby");
    for (var tags :
        List.of(
            List.of("", ""),
            List.of("e", "r"),
            List.of(" ", " "),
            List.of("#", " "),
            List.of("e", "#"),
            List.of("7", "7"))) {
      server.open = tags.get(0);
      server.close = tags.get(1);
      ann.report();
      assertFalse(ann.player.types("server # e77e server"), tags::toString);
      assertTrue(ann.player.types("server <x>"), "the ones before still count");
    }
    server.open = "[[";
    server.close = "]]";
    ann.report();
    assertFalse(ann.player.types("server <x>"));
    assertTrue(ann.player.types("server [[x]]"));
  }

  @Test
  void anotherPlayersCommandCannotBeFinished() {
    var bob = proxy.join("Bob", "lobby");
    ann.player.types("server <Where?>");
    assertEquals(Outcome.REFUSED, bob.run("server pvp").outcome());
  }

  @Test
  void aPromptSurvivesAReloadButNotAServerChange() {
    ann.player.types("server <Where?>");
    proxy.reload();
    assertEquals(Outcome.ACCEPTED, ann.run("server pvp").outcome());
    ann.player.types("server <Where?>");
    var there = ann.player.moveTo("pvp");
    assertEquals(Outcome.REFUSED, there.run("server pvp").outcome());
    there.player.moveTo("lobby");
    assertEquals(Outcome.REFUSED, there.player.at.run("server pvp").outcome());
  }

  @Test
  void completesProxyCommandsWithAtMost100Suggestions() {
    proxy.suggestions = IntStream.range(0, 150).mapToObj(i -> "s" + i).toList();
    ann.say(new Message.Complete(8, "server s"));
    var result = ann.next(Message.CompleteResult.class);
    assertEquals(8, result.request());
    assertEquals(proxy.suggestions.subList(0, 100), result.suggestions());
  }

  @Test
  void suggestionsDoNotNameWhatThePlayerMayNotKnow() {
    var bob = proxy.join("Bob", "pvp");
    proxy.join("Cleo", "games");
    proxy.join("Dan", "lobby");
    proxy.write("config.yml", "servers: { games: { hidden: true } }");
    proxy.reload();
    proxy.servers.get("pvp").vanished.add("Bob");
    bob.report();
    proxy.suggestions = List.of("lobby", "Games", "pvp", "all", "Ann", "bob", "Cleo", "Dan");
    ann.say(new Message.Complete(8, "send "));
    assertEquals(
        List.of("lobby", "pvp", "all", "Ann", "Dan"),
        ann.next(Message.CompleteResult.class).suggestions());
  }

  @Test
  void suggestionsDoNotNameSomeoneWhoIsStillConnecting() {
    var eve = proxy.login("Eve");
    proxy.suggestions = List.of("Ann", "Eve");
    assertEquals(List.of("Ann"), suggestions());
    eve.moveTo("pvp");
    assertEquals(List.of("Ann", "Eve"), suggestions());
  }

  @Test
  void aHiddenPlayerWithTheNameOfAServerDoesNotHideTheServer() {
    proxy.servers.get("games").vanished.add("PVP");
    proxy.join("PVP", "games");
    proxy.login("lobby");
    proxy.suggestions = List.of("lobby", "pvp", "games");
    assertEquals(proxy.suggestions, suggestions());
    proxy.write("config.yml", "servers: { pvp: { hidden: true } }");
    proxy.reload();
    proxy.join("Pvp", "lobby");
    assertEquals(List.of("lobby", "games"), suggestions(), "a player does not reveal it either");
  }

  private List<String> suggestions() {
    ann.say(new Message.Complete(8, "send "));
    return ann.next(Message.CompleteResult.class).suggestions();
  }

  // ---- Orders -------------------------------------------------------------------------------

  @Test
  void aCommandCountsTogetherWithItsOrders() {
    var most = Collections.nCopies(49, order("tell", "x"));
    assertEquals(Outcome.ACCEPTED, ann.run("send Bob", most.toArray(Order[]::new)).outcome());
    refused("more than 50 commands", "send Bob");
    proxy.advance(1_000);
    var tooMany = Collections.nCopies(50, order("tell", "x"));
    refused("more than 50 commands", "send Bob", tooMany.toArray(Order[]::new));
  }

  @Test
  void aServerThatStartsCommandsAllTheTimeIsRefusedForAWhile() {
    var some = Collections.nCopies(20, order("tell", "x")).toArray(Order[]::new);
    assertEquals(Outcome.ACCEPTED, ann.act(some).outcome());
    assertEquals(Outcome.ACCEPTED, ann.act(some).outcome());
    var result = ann.act(some);
    assertEquals(Outcome.REFUSED, result.outcome());
    assertTrue(result.reason().contains("more than 50 commands within a second"));
    assertEquals(40, proxy.ran.size(), "all or nothing");
    for (int i = 0; i < 10; i++) assertEquals(Outcome.ACCEPTED, ann.run("send Bob").outcome());
    ann.player.types("server <Where?>");
    refused("more than 50 commands", "server pvp");
    assertTrue(proxy.log.get(0).contains("more than 50 commands within a second (Ann on lobby)"));
    assertEquals(Outcome.ACCEPTED, proxy.join("Dan", "lobby").act(some).outcome());
    proxy.advance(1_000);
    assertEquals(Outcome.ACCEPTED, ann.run("server pvp").outcome(), "the typed line still counts");
  }

  @Test
  void ordersRunAfterTheCommandEvenWhenItMovedThePlayer() {
    var pending = new CompletableFuture<Boolean>();
    proxy.slow.put("server", pending);
    ann.player.types("server <Where?>");
    ann.propose(7, "server pvp", order("tell", "Ann"), order("self", "games"));
    ann.say(new Message.Go(8, 7));
    assertEquals(List.of("Ann: server pvp"), proxy.ran, "not before it has run");
    ann.player.moveTo("pvp");
    pending.complete(true);
    assertEquals(List.of("Ann: server pvp", "console: alert Ann", "Ann: server games"), proxy.ran);
  }

  /** Such as one with an argument that is wrong. */
  @Test
  void nothingThatIsForAFinishedPromptRunsWhenTheCommandFails() {
    proxy.slow.put("send", CompletableFuture.completedFuture(false));
    assertEquals(Outcome.CANCELLED, ann.run("send Bob", order("tell", "Ann")).outcome());
    proxy.slow.put("send", CompletableFuture.failedFuture(new IllegalStateException()));
    assertEquals(Outcome.CANCELLED, ann.run("send Bob", order("tell", "Ann")).outcome());
    proxy.slow.clear();
    proxy.onRun =
        line -> {
          throw new IllegalStateException();
        };
    assertEquals(Outcome.CANCELLED, ann.run("send Bob", order("tell", "Ann")).outcome());
    assertEquals(Collections.nCopies(3, "Ann: send Bob"), proxy.ran);
    assertTrue(proxy.core.mayLeave(ann.player).isDone(), "nobody stays for it");
  }

  @Test
  void anOrderThatIsRefusedStopsTheCommandToo() {
    ann.player.types("server <Where?>");
    refused("number of placeholders", "server pvp", order("tell"));
    refused("one argument", "server pvp", order("tell", "a"), order("tell", "a b"));
    assertEquals(
        Outcome.ACCEPTED, ann.run("server pvp").outcome(), "the typed line is not used up");
  }

  @Test
  void ordersOfACommandThatRanOnTheServerAreCheckedToo() {
    assertEquals(Outcome.ACCEPTED, ann.act(order("tell", "Ann")).outcome());
    assertEquals(List.of("console: alert Ann"), proxy.ran);
    var refused = ann.act(order("tell", "Ann"), order("tell"));
    assertEquals(Outcome.REFUSED, refused.outcome());
    assertTrue(refused.reason().contains("post_commands/tell"));
    assertEquals(1, proxy.ran.size(), "all or nothing");
  }

  /** The file there is an older one, or has been changed by hand. */
  @Test
  void aCommandThatIsNotTheSameHereIsLeftOutAndNamed() {
    var tell = order("tell", "x");
    var others =
        List.of(
            new Order("post_commands/tell", HASHES.get("self"), null, List.of("x")),
            new Order("post_commands/other", tell.hash(), null, List.of("x")));
    for (var other : others) {
      assertEquals(Outcome.ACCEPTED, ann.act(other, tell).outcome());
      assertEquals(List.of("console: alert x"), proxy.ran);
      didNotRun(other.path().substring("post_commands/".length()), OTHERWISE);
      proxy.ran.clear();
      assertEquals(Outcome.ACCEPTED, ann.run("send Bob", other, tell).outcome());
      assertEquals(List.of("Ann: send Bob", "console: alert x"), proxy.ran);
      didNotRun(other.path().substring("post_commands/".length()), OTHERWISE);
      proxy.ran.clear();
    }
  }

  @Test
  void ordersRunInTheirOrderWithTheirDelays() {
    ann.act(
        order("tell", "1"), order("slow"), order("tell", "2"), order("slow"), order("tell", "3"));
    assertEquals(List.of("console: alert 1"), proxy.ran);
    proxy.advance(499);
    assertEquals(1, proxy.ran.size());
    proxy.advance(1);
    assertEquals(List.of("console: alert 1", "console: alert slow", "console: alert 2"), proxy.ran);
    proxy.advance(500);
    assertEquals("console: alert 3", proxy.ran.get(4));
  }

  @Test
  void anOrderWaitsUntilTheOneBeforeHasFinishedEvenIfThatFails() {
    var pending = new CompletableFuture<Boolean>();
    proxy.slow.put("server", pending);
    ann.act(order("self", "pvp"), order("tell", "after"));
    assertEquals(List.of("Ann: server pvp"), proxy.ran);
    pending.completeExceptionally(new IllegalStateException("broken"));
    assertEquals(List.of("Ann: server pvp", "console: alert after"), proxy.ran);
    didNotRun(
        "self",
        "java.util.concurrent.CompletionException: java.lang.IllegalStateException: broken");
  }

  /** Such as one with a typo, or one that only the servers have. */
  @Test
  void theConsoleNamesAnOrderThatTheProxyDoesNotHave() {
    proxy.slow.put("alert", CompletableFuture.completedFuture(false));
    ann.act(order("tell", "1"));
    didNotRun("tell", NOT_THERE);
    proxy.slow.put("server", CompletableFuture.completedFuture(false));
    ann.act(order("self", "pvp"));
    didNotRun("self", NOT_THERE);
    proxy.slow.clear();
    ann.act(order("tell", "2"), order("self", "pvp"));
    assertEquals(List.of(), proxy.log);
  }

  @Test
  void anotherPluginOnTheProxyMayCancelAnOrderAsThePlayer() {
    proxy.others = line -> CompletableFuture.completedFuture(null);
    ann.act(order("tell", "1"), order("self", "pvp"), order("tell", "2"));
    assertEquals(List.of("console: alert 1", "console: alert 2"), proxy.ran);
    didNotRun("self", "another plugin on the proxy cancelled it, or the player may not use it");
  }

  @Test
  void anotherPluginOnTheProxyMayLeaveAnOrderAsThePlayerToTheServer() {
    proxy.others = line -> CompletableFuture.completedFuture("");
    ann.act(order("tell", "1"), order("self", "pvp"), order("tell", "2"));
    assertEquals(List.of("console: alert 1", "console: alert 2"), proxy.ran);
    didNotRun("self", "another plugin on the proxy left it to the player's server");
  }

  @Test
  void anOrderAsThePlayerIsSkippedOnceTheyLeftEvenIfTheyComeBack() {
    for (boolean back : List.of(false, true)) {
      ann.act(order("slow"), order("self", "pvp"), order("tell", "bye"));
      ann.player.quit();
      if (back) proxy.join("Ann", "lobby");
      proxy.advance(500);
      assertEquals(List.of("console: alert slow", "console: alert bye"), proxy.ran);
      didNotRun("self", "the player has left");
      proxy.ran.clear();
      ann = proxy.join("Ann", "lobby");
    }
  }

  @Test
  void anOrderAsThePlayerRunsAfterTheyChangedServers() {
    ann.act(order("slow"), order("self", "pvp"));
    ann.player.moveTo("games");
    proxy.advance(500);
    assertEquals(List.of("console: alert slow", "Ann: server pvp"), proxy.ran);
  }

  @Test
  void anOrderGoesToTheServerWhereThePickedPlayerIsWhenItsDelayIsOver() {
    var before = proxy.join("Bob", "pvp");
    ann.act(there("Bob", "Bob", "two words"), order("tell", "x"));
    proxy.advance(999);
    var now = before.player.moveTo("games");
    assertEquals(List.of(), proxy.ran, "the next one waits too");
    proxy.advance(1);
    assertFalse(before.heard(Message.ActionsHere.class));
    var here = now.next(Message.ActionsHere.class);
    assertEquals("post_commands/there", here.path());
    assertEquals(HASHES.get("there"), here.hash());
    assertEquals("Ann", here.startedBy());
    assertEquals(List.of("Bob", "two words"), here.values());
    assertEquals(List.of("console: alert x"), proxy.ran);
  }

  @Test
  void anOrderForAPlayerWhoIsGoneIsLogged() {
    assertEquals(Outcome.ACCEPTED, ann.act(there("Bob", "Bob", "x")).outcome());
    proxy.advance(1_000);
    didNotRun("there", "the picked player is not on a linked server");
  }

  @Test
  void ordersUnderWayStayAsTheyWereWhenTheFileChanges() {
    ann.act(order("slow"), order("tell", "old"));
    share(PRESETS.replace("alert", "msg"), "");
    ann.act(order("tell", "new"));
    didNotRun("tell", OTHERWISE);
    proxy.advance(500);
    assertEquals(List.of("console: alert slow", "console: alert old"), proxy.ran);
  }

  /** The servers find mistakes in the file that the proxy does not. */
  @Test
  void theCommandsOfTheFileBeforeRunUntilAServerCanUseTheNewOne() {
    share(PRESETS, "");
    share(PRESETS.replace("alert {0}", "msg {0}"), "prompts/x: type is missing");
    proxy.log.clear();
    ann.act(order("tell", "x"), order("self", "pvp"));
    assertEquals(List.of("console: alert x", "Ann: server pvp"), proxy.ran);
    share(PRESETS.replace("alert {0}", "send {0}"), "prompts/x: type is missing");
    ann.act(order("tell", "y"));
    assertEquals("console: alert y", proxy.ran.get(2), "however often it changes");

    proxy.join("Bob", "pvp").say(new Message.PresetsResult(""));
    proxy.ran.clear();
    proxy.log.clear();
    ann.act(order("tell", "x"), order("self", "pvp"));
    assertEquals(List.of("Ann: server pvp"), proxy.ran, "this one is the same in both files");
    didNotRun("tell", OTHERWISE);
    var hash = Order.hashOf("proxy", true, true, 0, "send {0}");
    ann.act(new Order("post_commands/tell", hash, null, List.of("x")));
    assertEquals("console: send x", proxy.ran.get(1));
  }

  /** Has the proxy share another file, and Ann's server say this about it. */
  private void share(String file, String problem) {
    proxy.write("presets.json", file);
    proxy.reload();
    ann.say(new Message.PresetsResult(problem));
  }

  @Test
  void aServerCannotTurnAnOrdinaryCommandIntoAnotherOne() {
    proxy.commands.addAll(List.of("lp", "login"));
    var lobby = proxy.servers.get("lobby");
    for (var tags : List.of("_ _", "_ .", ": =", "- -", ". .", "= ,", "a_ _p")) {
      lobby.open = tags.split(" ")[0];
      lobby.close = tags.split(" ")[1];
      ann.report();
      assertFalse(ann.player.types("lp user dream_eater parent add vip_plus.x server=lobby,a:b"));
      assertFalse(ann.player.types("login my_secret_1"));
      assertEquals(Outcome.REFUSED, ann.run("lp user Evil permission set * true").outcome(), tags);
      assertFalse(ann.heard(Message.Prompt.class));
    }
  }

  @Test
  void theOwnerIsToldOnceAboutTagsThatCannotBeUsed() {
    var lobby = proxy.servers.get("lobby");
    lobby.open = "_";
    lobby.close = "~\n";
    proxy.log.clear();
    ann.report();
    ann.report();
    proxy.join("Dan", "lobby");
    assertEquals(1, proxy.log.size(), proxy.log::toString);
    assertTrue(proxy.log.get(0).contains("lobby: no prompts in proxy commands"));
    assertTrue(status("lobby").startsWith("lobby: linked, no prompts in proxy commands"));
    assertTrue(status("lobby").contains("\"_\" and \"~\""), status("lobby"));
    lobby.open = "<";
    lobby.close = ">";
    ann.report();
    assertEquals("lobby: linked", status("lobby"));
  }

  private String status(String server) {
    return proxy.admin("status").stream().filter(l -> l.startsWith(server)).findFirst().get();
  }

  @Test
  void aCommandThatIsTooLongIsRefused() {
    ann.player.types("server <Where?>");
    assertEquals(Outcome.REFUSED, ann.run("server " + "x".repeat(4096)).outcome());
    assertEquals(Outcome.ACCEPTED, ann.run("server pvp").outcome());
  }

  @Test
  void aLineThatCannotBeHandedOverIsLeftToTheProxy() {
    assertFalse(ann.player.types("server <" + "x".repeat(40_000) + ">"));
  }
}

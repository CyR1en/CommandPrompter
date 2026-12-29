package dev.cyr1en.promptpaper.screen.playerui;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.plugin.DuelCommand;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Query;
import dev.cyr1en.promptnetwork.Message.QueryResult;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.TestProxy;
import dev.cyr1en.promptpaper.network.TestProxy.Person;
import dev.cyr1en.promptpaper.testutil.QueuedPlayerMock;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptui.api.PromptNetwork;
import dev.cyr1en.promptui.api.PromptNetwork.NetworkPlayer;
import dev.cyr1en.promptui.api.PromptNetwork.Page;
import dev.cyr1en.promptui.api.PromptNetworkException;
import dev.cyr1en.promptui.api.PromptNetworkException.Reason;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * What other plugins hear about the network. Ann asks on this server, where Al is as well. Bob is
 * on {@code survival} and Cy on {@code creative}, behind the real proxy logic.
 */
class PlayerLookupTest extends MockBukkitTest {
  @TempDir Path folder;
  private final Set<Player> vanished = new HashSet<>();
  private PromptNetwork lookup;
  private TestProxy proxy;
  private PlayerMock ann;
  private PlayerMock al;
  private Person bob;
  private Person cy;

  @BeforeEach
  void setUpPlayers() {
    when(promptConfig.skullNameFormat()).thenReturn("%s");
    when(promptConfig.sorted()).thenReturn(true);
    hooks.replace(VanishProvider.class, vanished::contains);
    var heads = new HeadCache(plugin, scheduler);
    heads.registerBuiltInFilters();
    when(plugin.getHeadCache()).thenReturn(heads);
    // One object for the whole test: a plugin keeps it, whatever happens to the proxy.
    lookup = new PlayerLookup(plugin);
    ann = createPlayer("Ann");
    al = createPlayer("Al");
  }

  private void startProxy() throws Exception {
    proxy = new TestProxy(plugin, folder);
    new PlayerAnswers(plugin).listen(plugin.network());
    proxy.join(ann);
    proxy.join(al);
    bob = proxy.join("Bob", "survival");
    cy = proxy.join("Cy", "creative");
  }

  private CompletableFuture<Page> ask(String search, String filter, int offset, int limit) {
    return lookup
        .players(ann, new PromptNetwork.Query(search, filter, offset, limit))
        .toCompletableFuture();
  }

  private CompletableFuture<Page> ask(String filter) {
    return ask("", filter, 0, 45);
  }

  private static String names(CompletableFuture<Page> answer) {
    assertTrue(answer.isDone(), "nothing is silent, so the answer must be there");
    return String.join(" ", answer.join().players().stream().map(NetworkPlayer::name).toList());
  }

  private CompletableFuture<Optional<NetworkPlayer>> find(String nameOrId) {
    return lookup.find(ann, nameOrId).toCompletableFuture();
  }

  /** What a plugin's own callback gets, which has to be the exception itself. */
  private static Reason failure(CompletionStage<?> answer) {
    var seen = new AtomicReference<Throwable>();
    answer.whenComplete((value, failure) -> seen.set(failure));
    return assertInstanceOf(PromptNetworkException.class, seen.get()).reason();
  }

  /** The other servers say that these players of theirs pass every filter. */
  private void pass(String server, Person... players) {
    var ids = Arrays.stream(players).map(player -> player.id).toList();
    proxy.server(server).answer(Query.class, query -> new QueryResult(query.question(), true, ids));
  }

  // ---- Without a proxy ----------------------------------------------------------------------

  @ParameterizedTest
  @CsvSource({"'', Al Ann", "n, Al Ann", "ns, Al", "srv;, Al Ann", "s, Al", "npermduels.join;, Al"})
  void withoutAProxyItListsThisServer(String filter, String expected) {
    al.addAttachment(plugin, "duels.join", true);

    assertFalse(lookup.linked(ann));
    assertEquals(expected, names(ask(filter)));
    assertTrue(ask(filter).join().players().stream().allMatch(p -> p.server().isEmpty()));
  }

  @Test
  void withoutAProxyItFindsPlayersOfThisServer() {
    var expected = Optional.of(new NetworkPlayer(al.getUniqueId(), "Al", ""));

    assertEquals(expected, find("aL").join());
    assertEquals(expected, find(al.getUniqueId().toString()).join());
    assertEquals(Optional.empty(), find("A").join(), "only a full name counts");
    vanished.add(al);
    assertEquals(Optional.empty(), find("Al").join());
  }

  @Test
  void withoutAProxyAPageIsAPartOfTheList() {
    createPlayer("Abe");

    var page = ask("a", "", 1, 1).join();

    assertEquals(List.of("Al"), page.players().stream().map(NetworkPlayer::name).toList());
    assertEquals(3, page.total());
  }

  @Test
  void withoutAProxyAFilterWithAServerNameFails() {
    assertEquals(Reason.NO_PROXY, failure(ask("srvsurvival;")));
  }

  // ---- With a proxy -------------------------------------------------------------------------

  @ParameterizedTest
  @CsvSource({
    "'', Al Ann Bob Cy",
    "n, Al Ann Bob Cy",
    "s, Al Bob Cy",
    "srvsurvival;, Bob",
    "'srvsurvival,creative;', Bob Cy",
    "srv;, Al Ann",
    "w, Al Ann",
  })
  void theFilterSaysWhoIsListedAsInATag(String filter, String expected) throws Exception {
    startProxy();

    assertTrue(lookup.linked(ann));
    assertEquals(expected, names(ask(filter)));
  }

  @Test
  void everyPlayerComesWithTheirServer() throws Exception {
    startProxy();

    assertEquals(
        List.of(
            new NetworkPlayer(al.getUniqueId(), "Al", TestProxy.HERE),
            new NetworkPlayer(ann.getUniqueId(), "Ann", TestProxy.HERE),
            new NetworkPlayer(bob.id, "Bob", "survival"),
            new NetworkPlayer(cy.id, "Cy", "creative")),
        ask("").join().players());
    assertEquals(TestProxy.HERE, ask("srv;").join().players().getFirst().server());
  }

  @Test
  void aPluginMayAskWhoHoldsAPermission() throws Exception {
    startProxy();
    al.addAttachment(plugin, "duels.join", true);
    pass("survival", bob);
    pass("creative");

    assertEquals("Al Bob", names(ask("permduels.join;s")));
    assertEquals("permduels.join;", proxy.server("survival").heard(Query.class).getFirst().who());
  }

  @Test
  void aSearchAndAPageAreAPartOfTheList() throws Exception {
    startProxy();

    assertEquals("Bob", names(ask("SURV", "", 0, 45)));
    var second = ask("", "", 1, 2);
    assertEquals("Ann Bob", names(second));
    assertEquals(4, second.join().total());
    var past = ask("", "", 40, 2);
    assertEquals("", names(past));
    assertEquals(4, past.join().total());
  }

  @Test
  void onlyTheFirstPageAsksTheServersAgain() throws Exception {
    startProxy();
    pass("survival", bob);
    pass("creative", cy);
    var survival = proxy.server("survival");

    ask("", "lpgvip;", 0, 1);
    ask("", "lpgvip;", 1, 1);
    assertEquals(1, survival.heard(Query.class).size());

    ask("", "lpgvip;", 0, 1);
    assertEquals(2, survival.heard(Query.class).size());
  }

  @Test
  void aServerThatStaysSilentIsNamed() throws Exception {
    startProxy();
    pass("survival", bob);

    var answer = ask("lpgvip;");
    assertFalse(answer.isDone());
    performTicks(15);

    assertEquals("Bob", names(answer));
    assertEquals(List.of("creative"), answer.join().silentServers());
  }

  @Test
  void aPlayerIsFoundOnAnyServer() throws Exception {
    startProxy();
    var expected = Optional.of(new NetworkPlayer(bob.id, "Bob", "survival"));

    assertEquals(expected, find("bob").join());
    assertEquals(expected, find(bob.id.toString()).join());
    assertEquals(TestProxy.HERE, find("Al").join().orElseThrow().server());
    assertEquals(Optional.empty(), find("Nobody").join());
  }

  @Test
  void someoneWhoseServerIsSilentDoesNotLookOffline() throws Exception {
    startProxy();
    proxy.server("survival").answer(Message.Check.class, check -> null);

    var answer = find("Bob");
    assertFalse(answer.isDone());
    performTicks(15);

    assertEquals(Reason.NO_ANSWER, failure(answer));
  }

  @Test
  void whoeverTheViewerMayNotKnowAboutIsNeitherListedNorFound() throws Exception {
    startProxy();
    proxy.write("config.yml", "servers: {creative: {permission: network.creative}}");
    proxy.server("survival").show(bob, false, "", "");

    assertEquals("Al Ann", names(ask("")));
    assertEquals(Optional.empty(), find("Bob").join());
    assertEquals(Optional.empty(), find("Cy").join());
    assertEquals(Reason.UNKNOWN_SERVER, failure(ask("srvcreative;")));

    proxy.person(ann).permissions.add("network.creative");
    assertEquals("Al Ann Cy", names(ask("")));
    assertEquals("creative", find("Cy").join().orElseThrow().server());
  }

  @Test
  void someoneHereWhoHasJustVanishedIsNotFound() throws Exception {
    startProxy();
    vanished.add(al); // The proxy has not heard of it.

    assertEquals(Optional.empty(), find("Al").join());
  }

  @Test
  void anUnknownServerFailsAndIsNamed() throws Exception {
    startProxy();

    var answer = ask("srvsurvival,survva;");

    assertEquals(Reason.UNKNOWN_SERVER, failure(answer));
    var wrapped = assertThrows(CompletionException.class, answer::join);
    assertTrue(wrapped.getCause().getMessage().contains("'survva'"), wrapped::toString);
  }

  // ---- Mistakes -----------------------------------------------------------------------------

  @ParameterizedTest
  @ValueSource(strings = {"nw", "srvsurvival;r5", "srvsurvival", "lpgvip", "srvsurvival;qqq"})
  void aFilterThatCannotWorkIsRefusedAtOnce(String filter) throws Exception {
    assertThrows(IllegalArgumentException.class, () -> ask(filter));
    startProxy();
    assertThrows(IllegalArgumentException.class, () -> ask(filter));
  }

  @Test
  void aFilterThatTheProxyWouldNotAnswerIsRefusedAtOnce() throws Exception {
    var tooLong = "perm" + "x".repeat(252) + ";";

    assertThrows(IllegalArgumentException.class, () -> ask(tooLong), "without a proxy as well");
    startProxy();
    assertThrows(IllegalArgumentException.class, () -> ask(tooLong));
  }

  @Test
  void aMissingPluginIsLoggedOnceUntilTheNextReload() {
    var logger = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);

    ask("lpgvip;");
    ask("lpgvip;s");
    verify(logger).warn(contains("'lpgvip;' needs a plugin"));

    var reloaded = mock(PromptConfig.class);
    when(reloaded.skullNameFormat()).thenReturn("%s");
    when(configLoader.getPromptConfig()).thenReturn(reloaded);
    ask("lpgvip;");
    verify(logger, times(2)).warn(contains("'lpgvip;' needs a plugin"));
  }

  @Test
  void nullIsRefusedAtOnce() {
    var query = new PromptNetwork.Query("", "", 0, 45);

    assertThrows(NullPointerException.class, () -> lookup.linked(null));
    assertThrows(NullPointerException.class, () -> lookup.players(null, query));
    assertThrows(NullPointerException.class, () -> lookup.players(ann, null));
    assertThrows(NullPointerException.class, () -> lookup.find(null, "Al"));
    assertThrows(NullPointerException.class, () -> lookup.find(ann, null));
  }

  /** Both have the same UUID, but nobody answers for the old one any more. */
  @Test
  void aPlayerObjectFromBeforeARejoinIsNotLinked() throws Exception {
    startProxy();
    var person = proxy.person(ann);
    assertTrue(lookup.linked(ann));
    proxy.move(person, "survival");
    assertFalse(lookup.linked(ann));
    proxy.move(person, TestProxy.HERE);

    assertTrue(lookup.linked(person.player()));
    assertFalse(lookup.linked(ann));
    assertEquals(Reason.NO_ANSWER, failure(find("Al")));
  }

  @Test
  void aFilterMayHave256CharactersCountedWithASpaceBetweenItsParts() throws Exception {
    startProxy();
    var longest = "srvhere;permab;perm" + "x".repeat(243) + ";";
    assertEquals(List.of(), ask(longest).get().players());
    var longer = longest.replace("ab;", "abc;");
    assertThrows(IllegalArgumentException.class, () -> ask(longer));
  }

  @Test
  void aPageOfTheApiIsAPageOfTheProxy() {
    assertEquals(Message.PAGE, PromptNetwork.Query.MAX_LIMIT);
  }

  // ---- When it completes, and where ---------------------------------------------------------

  @Test
  void aProxyThatStaysSilentFailsTheAnswer() throws Exception {
    startProxy();
    ann = createPlayer("Eve"); // The proxy is expected to greet her, but never does.
    assertFalse(lookup.linked(ann));

    var page = ask("");
    var found = find("Al");
    assertFalse(page.isDone() || found.isDone());
    performTicks(30);

    assertEquals(Reason.NO_ANSWER, failure(page));
    assertEquals(Reason.NO_ANSWER, failure(found));
  }

  @Test
  void someoneWhoHasJustJoinedWaitsForTheProxy() throws Exception {
    startProxy();
    ann = createPlayer("Eve");

    var answer = ask("srvsurvival;");
    assertFalse(answer.isDone());
    proxy.join(ann);

    assertEquals("Bob", names(answer));
  }

  @Test
  void aViewerWhoLeavesFailsTheAnswer() throws Exception {
    startProxy();
    var waiting = ask("lpgvip;");
    assertFalse(waiting.isDone());

    ann.disconnect();

    assertEquals(Reason.NO_ANSWER, failure(waiting));
    assertEquals(Reason.NO_ANSWER, failure(ask("")));
    assertEquals(Reason.NO_ANSWER, failure(find("Al")));
  }

  @Test
  void aViewerWhoIsGoneGetsNoAnswerWithoutAProxyEither() {
    ann.disconnect();

    assertEquals(Reason.NO_ANSWER, failure(ask("")));
  }

  private static void onAnotherThread(Runnable task) throws InterruptedException {
    var thread = new Thread(task);
    thread.start();
    thread.join();
  }

  /** Asks from another thread, so that the question waits for the viewer's scheduler. */
  private CompletableFuture<Page> queue() throws InterruptedException {
    ann = new QueuedPlayerMock(server, "Ann");
    server.addPlayer(ann);
    var answers = new ArrayList<CompletableFuture<Page>>();
    onAnotherThread(() -> answers.add(ask("")));
    assertFalse(answers.getFirst().isDone());
    return answers.getFirst();
  }

  /** The scheduler of someone who is gone takes no task, and says so by returning null. */
  @Test
  void aViewerWhoLeavesBeforeTheQuestionIsAskedFailsTheAnswer() throws Exception {
    ann =
        new TestPlayerMock(server, "Ann") {
          @Override
          public EntityScheduler getScheduler() {
            return mock(EntityScheduler.class);
          }
        };
    var answers = new ArrayList<CompletableFuture<Page>>();

    onAnotherThread(() -> answers.add(ask("")));

    assertEquals(Reason.NO_ANSWER, failure(answers.getFirst()));
  }

  /** The server drops the task of a disabled plugin, so nothing else would end the question. */
  @Test
  void aQuestionThatWaitsWhenThePluginIsDisabledFails() throws Exception {
    var answer = queue();

    ((PlayerLookup) lookup).stop();

    assertEquals(Reason.NO_ANSWER, failure(answer));
  }

  /** Nothing knows any more who is vanished. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aDisabledPluginNamesNobody(boolean linked) throws Exception {
    if (linked) startProxy();
    vanished.add(al);
    assertEquals("Ann", names(ask("srv;")));
    vanished.clear();
    when(plugin.isEnabled()).thenReturn(false);

    assertFalse(lookup.linked(ann));
    assertEquals(Reason.NO_ANSWER, failure(ask("")));
    assertEquals(Reason.NO_ANSWER, failure(ask("srvsurvival;")));
    assertEquals(Reason.NO_ANSWER, failure(find("Al")));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aFilterThatBreaksFailsTheAnswerWithItsCause(boolean withThePlayer) {
    var broken = new IllegalStateException("broken");
    plugin
        .getHeadCache()
        .registerFilter(
            new CacheFilter(Pattern.compile("broken;"), "Broken") {
              @Override
              public CacheFilter reConstruct(String key) {
                return this;
              }

              @Override
              public Predicate<Player> matcher(Viewer viewer) {
                if (!withThePlayer) throw broken;
                return player -> {
                  throw broken;
                };
              }
            });

    var answer = ask("broken;");

    assertEquals(Reason.FAILED, failure(answer));
    assertSame(broken, answer.exceptionNow().getCause());
  }

  /** Also when a plugin asks from a thread of its own. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anAnswerArrivesOnTheViewersScheduler(boolean linked) throws Exception {
    ann = new QueuedPlayerMock(server, "Ann");
    server.addPlayer(ann);
    if (linked) startProxy();
    var threads = new CompletableFuture<?>[3];
    onAnotherThread(
        () -> {
          threads[0] = ask("").thenApply(page -> Thread.currentThread());
          threads[1] = find("Al").thenApply(found -> Thread.currentThread());
          threads[2] = ask("srvnowhere;").handle((page, failure) -> Thread.currentThread());
        });
    for (var thread : threads) assertFalse(thread.isDone());

    performTicks(1);

    for (var thread : threads) assertSame(Thread.currentThread(), thread.join());
  }

  @Test
  void theSameObjectFollowsTheProxyAsItComesAndGoes() throws Exception {
    assertEquals("Al Ann", names(ask("")));
    startProxy();
    assertEquals("Al Ann Bob Cy", names(ask("")));

    when(config.networkEnabled()).thenReturn(false);
    proxy.link().reload();

    assertFalse(lookup.linked(ann));
    assertEquals("Al Ann", names(ask("")));
    assertEquals("", find("Al").join().orElseThrow().server());
  }

  // ---- The documented example ---------------------------------------------------------------

  @Test
  void theDocumentedExampleIsTheOneTestedHere() throws Exception {
    var example = Files.readString(Path.of("src/test/java/com/example/plugin/DuelCommand.java"));
    var guide = Files.readString(Path.of("../docs/custom-screens.md"));

    assertTrue(guide.contains("```java\n" + example + "```"));
  }

  @Test
  void theDocumentedExampleWorks() throws Exception {
    var duel = new DuelCommand(lookup);
    al.addAttachment(plugin, "duels.join", true);
    duel.onCommand(ann, null, "duel", new String[0]);
    assertEquals("1 can duel: Al", ann.nextMessage());
    duel.onCommand(ann, null, "duel", new String[] {"Al"});
    assertEquals("Al is here.", ann.nextMessage());

    startProxy();
    pass("survival", bob);
    pass("creative");
    duel.onCommand(ann, null, "duel", new String[0]);
    assertEquals("2 can duel: Al, Bob", ann.nextMessage());
    duel.onCommand(ann, null, "duel", new String[] {"Bob"});
    assertEquals("Bob is on survival.", ann.nextMessage());
    duel.onCommand(ann, null, "duel", new String[] {"Zoe"});
    assertEquals("Zoe is not online.", ann.nextMessage());

    proxy.server("survival").answer(Message.Check.class, check -> null);
    ann = createPlayer("Eve");
    duel.onCommand(ann, null, "duel", new String[] {"Bob"});
    performTicks(30);
    assertEquals("The network did not answer. Try again.", ann.nextMessage());
  }
}

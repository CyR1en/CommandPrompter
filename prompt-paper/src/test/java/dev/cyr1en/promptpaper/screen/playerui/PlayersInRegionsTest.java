package dev.cyr1en.promptpaper.screen.playerui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.testutil.QueuedPlayerMock;
import dev.cyr1en.promptpaper.testutil.QueuedServerMock;
import dev.cyr1en.promptpaper.testutil.TestServerMock;
import dev.cyr1en.promptui.api.PromptNetwork;
import dev.cyr1en.promptui.api.PromptNetworkException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.SkullMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Ann lists the players of a Folia server on which everyone has a thread of their own. Whatever is
 * known about a player has to be read on theirs.
 */
class PlayersInRegionsTest extends MockBukkitTest {
  private QueuedServerMock regions;
  private QueuedPlayerMock ann;
  private QueuedPlayerMock bob;
  private QueuedPlayerMock cid;

  @Override
  protected TestServerMock newServer() {
    return regions = new QueuedServerMock(true);
  }

  @BeforeEach
  void setUpPlayers() {
    when(promptConfig.skullNameFormat()).thenReturn("%s at %x%");
    when(promptConfig.sorted()).thenReturn(true);
    // Reads the player, as the placeholders of many plugins do.
    when(mockPlaceholders().expand(any(), anyString()))
        .thenAnswer(
            call -> {
              int x = call.<Player>getArgument(0).getLocation().getBlockX();
              return call.<String>getArgument(1).replace("%x%", "" + x);
            });
    var heads = new HeadCache(plugin, scheduler);
    heads.registerBuiltInFilters();
    when(plugin.getHeadCache()).thenReturn(heads);
    new PlayerAnswers(plugin).listen(network);
    ann = join("Ann", 0);
    bob = join("Bob", 5);
    cid = join("Cid", 50);
  }

  @AfterEach
  void nothingWasReadOnAnotherThread() {
    assertEquals(List.of(), regions.strays);
  }

  private QueuedPlayerMock join(String name, int x) {
    var player = new QueuedPlayerMock(server, name);
    server.addPlayer(player);
    player.teleport(new Location(player.getWorld(), x, 5, 0));
    player.addAttachment(plugin, "duels.join", x < 20);
    return player;
  }

  /** Lets Ann ask something, and waits as long as it takes to ask everyone. */
  private <T> CompletableFuture<T> ask(Supplier<CompletionStage<T>> question) {
    var answer = new AtomicReference<CompletableFuture<T>>();
    regions.as(ann, () -> answer.set(question.get().toCompletableFuture()));
    assertFalse(answer.get().isDone(), "nobody else is on this thread");
    performTicks(3);
    assertTrue(answer.get().isDone());
    return answer.get();
  }

  private List<String> heads(String filter, String search) {
    var source = new LocalPlayerSource(plugin, ann, filter, false);
    var answer = ask(() -> source.page(search, 0, 45)).join();
    var rows = assertInstanceOf(PlayerSource.Page.class, answer).rows();
    return rows.stream().map(PlayersInRegionsTest::title).toList();
  }

  private static String title(PlayerSource.Row row) {
    var name = row.head().get().getItemMeta().displayName();
    return PlainTextComponentSerializer.plainText().serialize(name);
  }

  @Test
  void placeholdersAreFilledInForPlayersElsewhere() {
    assertEquals(List.of("Ann at 0", "Bob at 5", "Cid at 50"), heads(null, null));
    assertEquals(List.of("Bob at 5", "Cid at 50"), heads("s", "AT 5"));
  }

  @ParameterizedTest
  @CsvSource({"w, 3", "r10, 2", "s, 2", "permduels.join;, 2", "r10spermduels.join;, 1"})
  void everyFilterWorks(String filter, int matching) {
    assertEquals(matching, heads(filter, null).size());
  }

  @Test
  void aClickIsCheckedOnTheThreadOfThePickedPlayer() {
    var source = new LocalPlayerSource(plugin, ann, "r10", false);

    assertTrue(ask(() -> source.confirm(picked(bob))).join().isPresent());
    assertTrue(ask(() -> source.confirm(picked(cid))).join().isEmpty());
  }

  private static PickedPlayer picked(Player player) {
    return new PickedPlayer(player.getUniqueId(), player.getName(), "");
  }

  /** Whoever was refused is still on that list. */
  @Test
  void aListBegunBeforeARefusedClickIsNotUsedForTheNextPage() {
    plugin.getHeadCache().registerFilter(new Look());
    var source = new LocalPlayerSource(plugin, ann, "look", false);
    var click = new AtomicReference<CompletableFuture<Optional<PickedPlayer>>>();
    regions.as(ann, () -> source.page(null, 0, 1));
    regions.as(ann, () -> click.set(source.confirm(picked(bob)).toCompletableFuture()));
    performTicks(3);
    assertTrue(click.get().join().isEmpty());

    var next = ask(() -> source.page(null, 1, 1)).join();

    var row = assertInstanceOf(PlayerSource.Page.class, next).rows().getFirst();
    assertEquals("Cid", row.player().name());
  }

  /** Bob passes only at the first look. */
  private final class Look extends CacheFilter {
    private int looks;

    private Look() {
      super(Pattern.compile("look"), "Look");
    }

    @Override
    public CacheFilter reConstruct(String text) {
      return this;
    }

    @Override
    public Predicate<Player> matcher(Viewer viewer) {
      return player -> player != bob || ++looks == 1;
    }
  }

  @Test
  void theProxyHearsWhoPassesAFilter() {
    network.link(ann, "here");
    var id = ann.getUniqueId();
    var who = "permduels.join;";

    regions.as(ann, () -> network.receive(ann, new Message.Query(1, id, "Ann", who)));
    regions.as(
        ann, () -> network.receive(ann, new Message.Check(2, cid.getUniqueId(), id, "", who)));
    performTicks(2);

    assertEquals(
        List.of(new Message.QueryResult(1, true, List.of(id, bob.getUniqueId()))),
        network.sent(Message.QueryResult.class));
    assertEquals(
        List.of(new Message.CheckResult(2, false)), network.sent(Message.CheckResult.class));
  }

  /** The proxy asks over the connection of anyone who is here. */
  @Test
  void aFilterReadsTheViewerOnTheThreadOfTheViewer() {
    plugin.getHeadCache().registerFilter(new Near());
    network.link(cid, "here");
    var id = ann.getUniqueId();

    regions.as(cid, () -> network.receive(cid, new Message.Query(1, id, "Ann", "near")));
    regions.as(
        cid, () -> network.receive(cid, new Message.Check(2, bob.getUniqueId(), id, "", "near")));
    performTicks(3);

    assertEquals(
        List.of(new Message.QueryResult(1, true, List.of(id, bob.getUniqueId()))),
        network.sent(Message.QueryResult.class));
    assertEquals(
        List.of(new Message.CheckResult(2, true)), network.sent(Message.CheckResult.class));
  }

  /** As a filter of another plugin may work. */
  private static final class Near extends CacheFilter {
    private Near() {
      super(Pattern.compile("near"), "Near");
    }

    @Override
    public CacheFilter reConstruct(String text) {
      return this;
    }

    @Override
    public Predicate<Player> matcher(Viewer viewer) {
      int x = Bukkit.getPlayer(viewer.id()).getLocation().getBlockX();
      return player -> Math.abs(player.getLocation().getBlockX() - x) < 20;
    }
  }

  /** A plugin may use the viewer in what it attaches, whoever was asked last. */
  @Test
  void anotherPluginGetsItsAnswerOnTheThreadOfTheViewer() {
    var lookup = new PlayerLookup(plugin);
    var query = new PromptNetwork.Query("", "", 0, 45);

    var x =
        ask(
            () ->
                lookup
                    .players(ann, query)
                    .thenApply(page -> page.players().size() + ann.getLocation().getBlockX()));

    assertEquals(3, x.join());
    assertEquals(0, plugin.getHeadCache().size(), "a plugin gets no heads");
  }

  @Test
  void aViewerWhoLeavesMeanwhileGetsNoAnswer() {
    var lookup = new PlayerLookup(plugin);
    var answer = new AtomicReference<CompletableFuture<?>>();
    var query = new PromptNetwork.Query("", "", 0, 45);
    regions.as(ann, () -> answer.set(lookup.players(ann, query).toCompletableFuture()));

    ann.disconnect();
    performTicks(3);

    var failure = assertInstanceOf(PromptNetworkException.class, answer.get().exceptionNow());
    assertEquals(PromptNetworkException.Reason.NO_ANSWER, failure.reason());
  }

  @Test
  void whoeverLeavesBeforeTheyAreAskedIsLeftOut() {
    var source = new LocalPlayerSource(plugin, ann, null, false);
    var answer = new AtomicReference<CompletableFuture<PlayerSource.Answer>>();
    regions.as(ann, () -> answer.set(source.page(null, 0, 45).toCompletableFuture()));

    bob.disconnect();
    performTicks(3);

    var page = assertInstanceOf(PlayerSource.Page.class, answer.get().join());
    assertEquals(
        List.of("Ann", "Cid"), page.rows().stream().map(row -> row.player().name()).toList());
  }

  @Test
  void whoeverLeavesOrVanishesBeforeThePageIsShownHasNoHead() {
    var source = new LocalPlayerSource(plugin, ann, null, false);
    var answer = ask(() -> source.page(null, 0, 45)).join();
    var rows = assertInstanceOf(PlayerSource.Page.class, answer).rows();

    bob.disconnect();
    hooks.replace(VanishProvider.class, player -> player == cid);

    var shown = new ArrayList<String>();
    regions.as(
        ann,
        () -> {
          for (var row : rows) if (row.head().get() != null) shown.add(row.player().name());
        });
    assertEquals(List.of("Ann"), shown);
  }

  @Test
  void whoeverVanishesWhileOthersAreAskedIsLeftOut() {
    var lookup = new PlayerLookup(plugin);
    var answer = new AtomicReference<CompletableFuture<PromptNetwork.Page>>();
    var query = new PromptNetwork.Query("", "", 0, 45);
    regions.as(ann, () -> answer.set(lookup.players(ann, query).toCompletableFuture()));

    hooks.replace(VanishProvider.class, player -> player == ann);
    performTicks(3);

    var page = answer.get().join();
    assertEquals(List.of("Bob", "Cid"), names(page));
    assertEquals(2, page.total());
  }

  private static List<String> names(PromptNetwork.Page page) {
    return page.players().stream().map(PromptNetwork.NetworkPlayer::name).toList();
  }

  /**
   * The thread of a region can hang while the others go on, and a player who changes worlds has
   * none for a moment. Here no tick passes, so nobody but Ann answers.
   */
  @Nested
  class WhenTheOthersDoNotAnswer {
    @ParameterizedTest
    @CsvSource({"'', Ann Bob Cid", "s, Bob Cid"})
    void theyAreListedWithTheirPlainNames(String filter, String listed) throws Exception {
      var source = new LocalPlayerSource(plugin, ann, filter, false);

      var page = page(source);

      assertEquals(listed, String.join(" ", names(page)));
      assertEquals(List.of(), page.silentServers());
      assertEquals("Cid", title(page.rows().getLast()));
    }

    /** They are sorted and searched by it, too. */
    @Test
    void aHeadFromBeforeGetsThePlainName() throws Exception {
      assertEquals(List.of("Ann at 0", "Bob at 5", "Cid at 50"), heads(null, null));

      var cidNow = page(new LocalPlayerSource(plugin, ann, null, false)).rows().getLast();

      assertEquals("Cid", title(cidNow));
      var skull = assertInstanceOf(SkullMeta.class, cidNow.head().get().getItemMeta());
      assertTrue(skull.hasOwner(), "the skin stays");
    }

    @Test
    void aFilterThatNeedsThemNamesThisServer() throws Exception {
      network.link(ann, "here");

      var page = page(new LocalPlayerSource(plugin, ann, "permduels.join;", false));

      assertEquals(List.of("Ann"), names(page));
      assertEquals(List.of("here"), page.silentServers());
    }

    @Test
    void aClickOnOneCountsUnlessTheFilterNeedsThem() {
      var everyoneElse = new LocalPlayerSource(plugin, ann, "s", false);
      var near = new LocalPlayerSource(plugin, ann, "r10", false);

      assertTrue(asAnn(() -> everyoneElse.confirm(picked(bob))).getNow(null).isPresent());
      var answer = asAnn(() -> near.confirm(picked(bob)));

      var failure = assertThrows(ExecutionException.class, () -> answer.get(10, TimeUnit.SECONDS));
      assertInstanceOf(TimeoutException.class, failure.getCause());
    }

    @Test
    void afterSuchAClickTheListIsMadeAnew() throws Exception {
      var source = new LocalPlayerSource(plugin, ann, "r100", false);
      ask(() -> source.page(null, 0, 1));

      var click = asAnn(() -> source.confirm(picked(bob)));
      assertThrows(ExecutionException.class, () -> click.get(10, TimeUnit.SECONDS));

      var second = asAnn(() -> source.page(null, 1, 1)).get(10, TimeUnit.SECONDS);
      var page = assertInstanceOf(PlayerSource.Page.class, second);
      assertEquals(List.of(), names(page));
      assertEquals(List.of(""), page.silentServers());
    }

    @Test
    void aPluginFindsThemAtOnce() {
      var found = asAnn(() -> new PlayerLookup(plugin).find(ann, "Bob"));

      assertEquals("Bob", found.getNow(null).orElseThrow().name());
    }

    @Test
    void aPluginGetsThemAtOnceIfTheirNamesDoNotMatter() {
      when(promptConfig.sorted()).thenReturn(false);
      var query = new PromptNetwork.Query("", "s", 0, 45);

      var found = asAnn(() -> new PlayerLookup(plugin).players(ann, query));

      assertEquals(List.of("Bob", "Cid"), PlayersInRegionsTest.names(found.getNow(null)));
    }

    @Test
    void aPluginHearsThatSomeCouldNotBeAsked() {
      var query = new PromptNetwork.Query("", "permduels.join;", 0, 45);
      int before = tasks();

      var found = asAnn(() -> new PlayerLookup(plugin).players(ann, query));
      // One task waits for each of the others. Once their time is up, one waits for Ann as well.
      await(() -> tasks() == before + 3);
      performTicks(1);

      var page = found.getNow(null);
      assertEquals(List.of("Ann"), PlayersInRegionsTest.names(page));
      assertEquals(List.of(""), page.silentServers());
    }

    @Test
    void theProxyHearsThatSomeCouldNotBeAsked() {
      network.link(ann, "here");
      var id = ann.getUniqueId();
      var who = "permduels.join;";
      regions.as(
          ann,
          () -> {
            network.receive(ann, new Message.Check(1, bob.getUniqueId(), id, "Ann", ""));
            network.receive(ann, new Message.Check(2, bob.getUniqueId(), id, "Ann", who));
            network.receive(ann, new Message.Query(3, id, "Ann", who));
          });
      awaitQueryResults(1);
      // An answer to the second check would come long before the one to this.
      regions.as(ann, () -> network.receive(ann, new Message.Query(4, id, "Ann", who)));
      awaitQueryResults(2);

      assertEquals(
          List.of(
              new Message.CheckResult(1, true),
              new Message.QueryResult(3, false, List.of(id)),
              new Message.QueryResult(4, false, List.of(id))),
          network.sent);
    }

    private int tasks() {
      return server.getScheduler().getPendingTasks().size();
    }

    private void awaitQueryResults(int count) {
      await(() -> network.sent(Message.QueryResult.class).size() >= count);
    }

    private static void await(BooleanSupplier done) {
      assertTimeoutPreemptively(
          Duration.ofSeconds(10),
          () -> {
            while (!done.getAsBoolean()) Thread.sleep(10);
          });
    }

    private <T> CompletableFuture<T> asAnn(Supplier<CompletionStage<T>> question) {
      var answer = new AtomicReference<CompletableFuture<T>>();
      regions.as(ann, () -> answer.set(question.get().toCompletableFuture()));
      return answer.get();
    }

    private PlayerSource.Page page(PlayerSource source) throws Exception {
      var answer = asAnn(() -> source.page(null, 0, 45)).get(10, TimeUnit.SECONDS);
      return assertInstanceOf(PlayerSource.Page.class, answer);
    }

    private List<String> names(PlayerSource.Page page) {
      return page.rows().stream().map(row -> row.player().name()).toList();
    }
  }
}

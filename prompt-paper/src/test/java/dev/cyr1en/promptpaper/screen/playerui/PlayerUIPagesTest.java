package dev.cyr1en.promptpaper.screen.playerui;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.preset.PlayerUiPrompt;
import dev.cyr1en.promptpaper.preset.UIButton;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.gui.Gui;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.MockedStatic;

/** PlayerUI shows pages that a source answers with, now, later or never. */
class PlayerUIPagesTest extends MockBukkitTest {

  private static final String NO_ANSWER = "The list of players did not load.";

  /** Keeps every question until the test answers it. */
  private static final class HeldSource implements PlayerSource {
    record Asked(String search, int offset, int limit, CompletableFuture<Answer> answer) {}

    record Clicked(PickedPlayer player, CompletableFuture<Optional<PickedPlayer>> answer) {}

    final List<Asked> pages = new ArrayList<>();
    final List<Clicked> clicks = new ArrayList<>();

    @Override
    public CompletionStage<Answer> page(String search, int offset, int limit) {
      var asked = new Asked(search, offset, limit, new CompletableFuture<>());
      pages.add(asked);
      return asked.answer();
    }

    @Override
    public CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player) {
      var clicked = new Clicked(player, new CompletableFuture<>());
      clicks.add(clicked);
      return clicked.answer();
    }

    void answerPage(Answer answer) {
      pages.getLast().answer().complete(answer);
    }
  }

  /** Answers at once from a list of names, and builds a head only when asked for it. */
  private static final class ListedSource implements PlayerSource {
    final List<String> names;
    final Map<String, Integer> built = new HashMap<>();

    ListedSource(int count) {
      names =
          new ArrayList<>(IntStream.range(0, count).mapToObj(i -> "P%03d".formatted(i)).toList());
    }

    @Override
    public CompletionStage<Answer> page(String search, int offset, int limit) {
      var matching = names.stream().filter(n -> search == null || n.contains(search)).toList();
      var rows =
          matching.stream()
              .skip(offset)
              .limit(limit)
              .map(
                  name ->
                      new Row(
                          player(name),
                          () -> {
                            built.merge(name, 1, Integer::sum);
                            return head(name);
                          }))
              .toList();
      return CompletableFuture.completedFuture(new Page(rows, matching.size(), List.of()));
    }

    @Override
    public CompletionStage<Optional<PickedPlayer>> confirm(PickedPlayer player) {
      return CompletableFuture.completedFuture(
          Optional.of(player).filter(p -> names.contains(p.name())));
    }
  }

  private MockedStatic<Bukkit> bukkit;
  private PlayerMock viewer;
  private final PromptTag tag = new PromptTag("<p:Choose>", "p", null, "Choose");
  private final List<ScreenResult> results = new ArrayList<>();
  private final List<Throwable> failures = new ArrayList<>();
  private PlayerUIScreen screen;

  @BeforeEach
  void setUpPicker() {
    // MockBukkit implements chest creation only for legacy titles.
    bukkit = mockStatic(Bukkit.class, CALLS_REAL_METHODS);
    bukkit
        .when(
            () ->
                Bukkit.createInventory(any(InventoryHolder.class), anyInt(), any(Component.class)))
        .thenAnswer(
            call ->
                server.createInventory(
                    call.<InventoryHolder>getArgument(0), call.<Integer>getArgument(1)));
    // The first menu registers the listener that all menus share. Another test may have done so on
    // a server that is gone, and with two of them every click would count twice.
    HandlerList.unregisterAll();
    Gui.closeAllGuis();
    viewer = createPlayer("Viewer");

    when(promptConfig.playerUISize()).thenReturn(54);
    when(promptConfig.skullNameFormat()).thenReturn("%s");
    when(promptConfig.emptyMessage()).thenReturn("No players found!");
    when(promptConfig.previousItem()).thenReturn("FEATHER");
    when(promptConfig.previousColumn()).thenReturn(3);
    when(promptConfig.previousText()).thenReturn("Previous");
    when(promptConfig.nextItem()).thenReturn("FEATHER");
    when(promptConfig.nextColumn()).thenReturn(7);
    when(promptConfig.nextText()).thenReturn("Next");
    when(promptConfig.pageLine()).thenReturn("&8%page%/%pages%");
    when(promptConfig.cancelItem()).thenReturn("BARRIER");
    when(promptConfig.cancelColumn()).thenReturn(5);
    when(promptConfig.cancelText()).thenReturn("Cancel");
    when(promptConfig.searchItem()).thenReturn("NAME_TAG");
    when(promptConfig.searchColumn()).thenReturn(9);
    when(promptConfig.searchText()).thenReturn("Search");
  }

  @AfterEach
  void clearPicker() {
    Gui.clearRegistry();
    bukkit.close();
  }

  private static PickedPlayer player(String name) {
    return new PickedPlayer(UUID.nameUUIDFromBytes(name.getBytes()), name, "");
  }

  private static ItemStack head(String name) {
    var head = new ItemStack(Material.PLAYER_HEAD);
    var meta = head.getItemMeta();
    meta.displayName(Component.text(name));
    head.setItemMeta(meta);
    return head;
  }

  private static PlayerSource.Page page(int total, String... names) {
    return new PlayerSource.Page(
        Arrays.stream(names)
            .map(name -> new PlayerSource.Row(player(name), () -> head(name)))
            .toList(),
        total,
        List.of());
  }

  private PlayerUIScreen screen(PlayerSource source, PlayerUiPrompt preset) {
    screen = new PlayerUIScreen(plugin, viewer, tag, preset, List.of(), source);
    screen.onResult(results::add);
    screen.onOpenFailure(failures::add);
    return screen;
  }

  private void open(PlayerSource source) {
    open(source, null);
  }

  private void open(PlayerSource source, PlayerUiPrompt preset) {
    screen(source, preset).open();
  }

  /** The names on the items of the menu the viewer sees, by slot. */
  private Map<Integer, String> shown() {
    var top = viewer.getOpenInventory().getTopInventory();
    var names = new HashMap<Integer, String>();
    for (int slot = 0; top != null && slot < top.getSize(); slot++) {
      var item = top.getItem(slot);
      if (item != null && !item.isEmpty()) names.put(slot, plain(item.getItemMeta().displayName()));
    }
    return names;
  }

  private List<String> heads() {
    int row = viewer.getOpenInventory().getTopInventory().getSize() - 9;
    return IntStream.range(0, row).mapToObj(shown()::get).filter(Objects::nonNull).toList();
  }

  private static String plain(Component text) {
    return PlainTextComponentSerializer.plainText().serialize(text);
  }

  private ItemStack button(String name) {
    return viewer.getOpenInventory().getTopInventory().getItem(slotOf(name));
  }

  private int slotOf(String name) {
    return shown().entrySet().stream()
        .filter(entry -> entry.getValue().equals(name))
        .map(Map.Entry::getKey)
        .findFirst()
        .orElseThrow(() -> new AssertionError(name + " is not in " + shown()));
  }

  private List<String> lore(String button) {
    var lore = button(button).getItemMeta().lore();
    return lore == null ? List.of() : lore.stream().map(PlayerUIPagesTest::plain).toList();
  }

  private void click(String name) {
    click(slotOf(name));
  }

  private void click(int slot) {
    click(slot, ClickType.LEFT);
  }

  private void click(int slot, ClickType type) {
    server
        .getPluginManager()
        .callEvent(
            new InventoryClickEvent(
                viewer.getOpenInventory(),
                InventoryType.SlotType.CONTAINER,
                slot,
                type,
                InventoryAction.PICKUP_ALL));
  }

  /** Searches through the chat, which is used when no anvil is there. */
  private void search(String text) {
    click("Search");
    assertTrue(screen.onChat(Component.text(text)));
    drainMessages();
  }

  private List<String> drainMessages() {
    var texts = new ArrayList<String>();
    for (var next = viewer.nextComponentMessage();
        next != null;
        next = viewer.nextComponentMessage()) {
      texts.add(plain(next));
    }
    return texts;
  }

  @Test
  void openingWithFiveHundredPlayersBuildsOnePageOfHeads() {
    IntStream.range(0, 499)
        .forEach(
            i -> {
              var other = new TestPlayerMock(server, "Player" + i);
              server.getPlayerList().addPlayer(other);
            });
    var cache = new HeadCache(plugin, scheduler);
    when(plugin.getHeadCache()).thenReturn(cache);
    assertEquals(500, server.getOnlinePlayers().size());

    open(new LocalPlayerSource(plugin, viewer, null, true));

    assertEquals(45, heads().size());
    assertEquals(45, cache.size(), "only the heads of the page are built");
    assertEquals(List.of("1/12"), lore("Next"));
  }

  @Test
  void turningThePageBuildsOnlyTheNewPage() {
    var source = new ListedSource(100);
    open(source);
    assertEquals(45, source.built.size());

    click("Next");

    assertEquals("P045", heads().getFirst());
    assertEquals(90, source.built.size());
  }

  private void openWithSilentServers(List<String> silent, String... names) {
    when(i18n.get(eq("player_ui.silent_servers"), any(Player.class)))
        .thenReturn(Component.text("No answer"));
    var answer = page(names.length, names);
    var source = new HeldSource();
    open(source);
    source.answerPage(new PlayerSource.Page(answer.rows(), answer.total(), silent));
  }

  @Test
  void theMenuNamesTheServersThatDidNotAnswer() {
    openWithSilentServers(List.of("<red>creative", "pvp"), "Bob");

    assertEquals(Material.CLOCK, button("No answer").getType());
    assertEquals(List.of("<red>creative", "pvp"), lore("No answer"));
    click("No answer");
    assertEquals(List.of(), results);
    assertEquals(List.of("Bob"), heads());
  }

  @Test
  void anEmptyListNamesThemAsWell() {
    openWithSilentServers(List.of("creative"));

    assertEquals(List.of("creative"), lore("No answer"));
    assertEquals(List.of("No players found!"), heads());
  }

  @Test
  void onlySomeOfManySilentServersAreNamed() {
    openWithSilentServers(IntStream.range(0, 40).mapToObj(i -> "s" + i).toList(), "Bob");

    assertEquals(11, lore("No answer").size());
    assertEquals("…", lore("No answer").getLast());
  }

  @Test
  void nothingIsSaidWhenEveryServerAnswered() {
    openWithSilentServers(List.of(), "Bob");

    assertFalse(shown().containsValue("No answer"));
  }

  @Test
  void withoutAProxyTheMenuOnlySaysThatPlayersAreMissing() {
    when(i18n.get(eq("player_ui.players_missing"), any(Player.class)))
        .thenReturn(Component.text("Some are missing"));

    openWithSilentServers(List.of(""), "Bob");

    assertEquals(Material.CLOCK, button("Some are missing").getType());
    assertFalse(button("Some are missing").getItemMeta().hasLore());
  }

  @Test
  void aSlotBelongsToAUuidNotToTheNameOnItsHead() {
    var first = new PickedPlayer(UUID.randomUUID(), "Bob", "survival");
    var second = new PickedPlayer(UUID.randomUUID(), "Bob", "lobby");
    var source = new HeldSource();
    open(source);
    source.answerPage(
        new PlayerSource.Page(
            List.of(
                new PlayerSource.Row(first, () -> head("Bob")),
                new PlayerSource.Row(second, () -> head("Bob"))),
            2,
            List.of()));

    click(1);

    assertEquals(second, source.clicks.getFirst().player());
  }

  @Test
  void aPageThatIsThereAtOnceOpensTheMenuAtOnce() {
    open(new ListedSource(2));

    assertTrue(screen.isOpen());
    assertEquals(List.of("P000", "P001"), heads());
  }

  @Test
  void theMenuIsNotOpenUntilTheFirstPageArrives() {
    var source = new HeldSource();
    open(source);

    assertFalse(screen.isOpen());
    assertEquals(Map.of(), shown());
    assertEquals(0, source.pages.getFirst().offset());
    assertEquals(45, source.pages.getFirst().limit());

    source.answerPage(page(1, "Bob"));

    assertTrue(screen.isOpen());
    assertEquals(List.of("Bob"), heads());
    performTicks(PlayerUIScreen.REPLY_TICKS + 1);
    assertTrue(screen.isOpen(), "the time limit ends with the answer");
    assertEquals(List.of(), failures);
  }

  @Test
  void aSourceThatNeverAnswersFailsTheOpenAfterTheLimit() {
    assertEquals(Network.REPLY.toMillis(), PlayerUIScreen.REPLY_TICKS * 50);
    var source = new HeldSource();
    open(source);

    performTicks(PlayerUIScreen.REPLY_TICKS - 1);
    assertEquals(List.of(), failures);
    performTicks(1);

    assertEquals(1, failures.size());
    assertEquals(List.of(NO_ANSWER), drainMessages());
    source.answerPage(page(1, "Bob"));
    assertFalse(screen.isOpen(), "an answer after the limit is dropped");
    assertEquals(List.of(), results);
  }

  @Test
  void aSourceThatFailsFailsTheOpen() {
    var source = new HeldSource();
    open(source);

    source.pages.getFirst().answer().completeExceptionally(new IllegalStateException("broken"));

    assertEquals(1, failures.size());
    assertEquals(List.of(NO_ANSWER), drainMessages());
  }

  @Test
  void theReasonForHavingNoPageIsShownToThePlayer() {
    var source = new HeldSource();
    open(source);

    source.answerPage(new PlayerSource.NoPage(Component.text("Not linked.")));

    assertEquals(1, failures.size());
    assertEquals(List.of("Not linked."), drainMessages());
    assertFalse(screen.isOpen());
  }

  @Test
  void aPageAfterTheMenuClosedIsDropped() {
    var source = new HeldSource();
    open(source);
    screen.close();

    source.answerPage(page(1, "Bob"));
    performTicks(PlayerUIScreen.REPLY_TICKS + 1);

    assertFalse(screen.isOpen());
    assertEquals(Map.of(), shown());
    assertEquals(List.of(), failures);
    assertEquals(List.of(), drainMessages());
  }

  @Test
  void aNewPageAfterThePlayerClosedTheMenuIsDropped() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(100, "Bob"));
    click("Next");
    viewer.closeInventory();
    assertEquals(1, results.size(), "closing the menu ends the prompt");

    source.answerPage(page(100, "Carl"));
    performTicks(PlayerUIScreen.REPLY_TICKS + 1);

    assertFalse(screen.isOpen());
    assertEquals(1, results.size());
    assertEquals(List.of(), failures);
  }

  @Test
  void onlyTheLastOfTwoQuestionsIsShown() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(200, "Bob"));
    search("b");
    source.answerPage(page(200, "Bob"));
    click("Next");
    click("Clear search");
    var next = source.pages.get(2);
    var everyone = source.pages.get(3);
    assertEquals(45, next.offset());
    assertNull(everyone.search());

    everyone.answer().complete(page(200, "Everyone"));
    next.answer().complete(page(200, "Second"));

    assertEquals(List.of("Everyone"), heads());
    assertEquals(List.of("1/5"), lore("Next"));
  }

  @Test
  void twoClicksOnSomeoneWhoLeftPickNobody() {
    var source = new ListedSource(3);
    open(source);
    source.names.remove("P000");

    click(0);
    click(0);
    performTicks(PlayerUIScreen.REFUSED_TICKS - 1);
    click(0);

    assertEquals("P001", shown().get(0), "someone else has the slot now");
    assertEquals(List.of(), results);

    performTicks(1);
    click(0);
    assertEquals("P001", results.getFirst().answer());
  }

  @Test
  void twoClicksOnSomeoneWhoLeftThisServerPickNobody() {
    var cache = new HeadCache(plugin, scheduler);
    when(plugin.getHeadCache()).thenReturn(cache);
    when(promptConfig.sorted()).thenReturn(true);
    var alan = createPlayer("Alan");
    createPlayer("Bella");
    open(new LocalPlayerSource(plugin, viewer, null, true));
    assertEquals(List.of("Alan", "Bella", "Viewer"), heads());
    alan.disconnect();

    click(0);
    click(0);

    assertEquals(List.of("Bella", "Viewer"), heads());
    assertEquals(List.of(), results);
    assertTrue(screen.isOpen());
  }

  @Test
  void clicksDuringACheckDoNotStartAnother() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(100, "Bob", "Carl"));

    click("Bob");
    click("Bob");
    click("Carl");
    click("Next");

    assertEquals(1, source.clicks.size());
    assertEquals(1, source.pages.size());
    source.clicks.getFirst().answer().complete(Optional.of(player("Bob")));
    assertEquals("Bob", results.getFirst().answer());
  }

  @Test
  void clicksWhileAPageIsFetchedAfterARefusalDoNothing() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(2, "Bob", "Carl"));
    click(0);
    source.clicks.getFirst().answer().complete(Optional.empty());

    click(0);
    source.answerPage(page(1, "Carl"));
    click(0);

    assertEquals(1, source.clicks.size());
    assertEquals(2, source.pages.size());
    performTicks(PlayerUIScreen.REFUSED_TICKS);
    click(0);
    assertEquals("Carl", source.clicks.getLast().player().name());
  }

  @Test
  void twoClicksOnNextTurnOnePage() {
    open(new ListedSource(200));

    click("Next");
    click("Next");
    assertEquals(List.of("2/5"), lore("Next"));
    click(0);
    assertEquals(List.of(), results, "the page has only just changed");

    performTicks(PlayerUIScreen.DOUBLE_CLICK_TICKS);
    click("Next");
    assertEquals(List.of("3/5"), lore("Next"));
  }

  @Test
  void twoClicksOnNextAskALateSourceOnce() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(200, "Bob"));

    click("Next");
    click("Next");

    assertEquals(2, source.pages.size());
    source.answerPage(page(200, "Carl"));
    assertEquals(List.of("2/5"), lore("Next"));
  }

  /** The client reports the two clicks first, and this one when the button is let go. */
  @Test
  void theReportOfADoubleClickIsNotAnotherClick() {
    open(new ListedSource(200));

    click(slotOf("Next"), ClickType.DOUBLE_CLICK);
    click(0, ClickType.DOUBLE_CLICK);

    assertEquals(List.of("1/5"), lore("Next"));
    assertEquals(List.of(), results);
  }

  @Test
  void aSlotClashIsLoggedOnceHoweverManyPagesAreShown() {
    when(promptConfig.cancelColumn()).thenReturn(7);
    when(promptConfig.searchClearColumn()).thenReturn(12);
    var logger = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    open(new ListedSource(200));
    // Cancel has the column of Next, so only Previous turns the page.
    click("Previous");
    performTicks(PlayerUIScreen.DOUBLE_CLICK_TICKS);
    click("Previous");
    assertEquals(List.of("4/5"), lore("Previous"));

    verify(logger).warn(contains("cancel_column uses slot 6 and replaces next_column"));
    verify(logger).warn(contains("search_clear_column out of bounds"));
  }

  @Test
  void aLaterPageOfAListThatIsNowEmptyIsTheFirst() {
    var source = new ListedSource(100);
    open(source);
    click("Next");
    source.names.clear();
    performTicks(PlayerUIScreen.DOUBLE_CLICK_TICKS);

    click("Next");

    assertEquals(List.of("No players found!"), heads());
    assertEquals(List.of("1/1"), lore("Next"));
  }

  @Test
  void aPageTurnWithoutAnAnswerKeepsThePageShown() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(100, "Bob"));
    click("Next");

    performTicks(PlayerUIScreen.REPLY_TICKS);

    assertTrue(screen.isOpen());
    assertEquals(List.of("Bob"), heads());
    assertEquals(List.of(NO_ANSWER), drainMessages());
    assertEquals(List.of(), failures);
    click("Next");
    assertEquals(45, source.pages.getLast().offset(), "the page shown is still the first");
  }

  @Test
  void aPageThatIsGoneShowsTheLastPageThereIs() {
    var source = new ListedSource(100);
    open(source);
    click("Next");
    source.names.subList(10, 100).clear();
    performTicks(PlayerUIScreen.DOUBLE_CLICK_TICKS);

    click("Next");

    assertEquals(10, heads().size());
    assertEquals(List.of("1/1"), lore("Next"));
  }

  @Test
  void aConfirmedClickAnswersWithWhatTheSourceSays() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(1, "Bob"));
    click("Bob");
    assertEquals(List.of(), results);
    assertTrue(screen.isOpen());

    var bob = new PickedPlayer(player("Bob").id(), "Bob", "survival");
    source.clicks.getFirst().answer().complete(Optional.of(bob));

    assertEquals("Bob", results.getFirst().answer());
    assertEquals(1, results.size());
    assertEquals(bob, screen.picked());
    assertFalse(screen.isOpen());
  }

  @Test
  void aRefusedClickAnswersNothingAndFetchesThePageAgain() {
    var source = new ListedSource(3);
    open(source);
    source.names.remove("P001");

    click("P001");

    assertEquals(List.of(), results);
    assertNull(screen.picked());
    assertTrue(screen.isOpen());
    assertEquals(List.of("P000", "P002"), heads());
    assertEquals(List.of(), drainMessages(), "the page shows that they have gone");
  }

  @Test
  void aClickWithoutAnAnswerIsToldToThePlayer() {
    var logger = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    when(i18n.get(eq("network.check.no_answer"), any(Player.class)))
        .thenReturn(Component.text("Try again."));
    var source = new HeldSource();
    open(source);
    source.answerPage(page(1, "Bob"));
    click("Bob");

    performTicks(PlayerUIScreen.REPLY_TICKS);

    assertEquals(List.of("Try again."), drainMessages());
    assertEquals(2, source.pages.size(), "the page is fetched again");
    source.clicks.getFirst().answer().complete(Optional.of(player("Bob")));
    assertEquals(List.of(), results);

    source.answerPage(page(1, "Bob"));
    performTicks(PlayerUIScreen.REFUSED_TICKS);
    click("Bob");
    source.clicks.getLast().answer().completeExceptionally(new TimeoutException());

    assertEquals(List.of("Try again."), drainMessages());
    assertEquals(3, source.pages.size());
    verify(logger, never()).warn(anyString(), any());
  }

  @Test
  void aConfirmationAfterThePlayerClosedTheMenuDoesNotAnswer() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(1, "Bob"));
    click("Bob");
    viewer.closeInventory();

    source.clicks.getFirst().answer().complete(Optional.of(player("Bob")));

    assertEquals(1, results.size());
    assertTrue(results.getFirst().cancelled());
    assertNull(screen.picked());
  }

  @ParameterizedTest
  @ValueSource(ints = {18, 27, 36, 45, 54})
  void theControlRowTellsThePageAndEndsASearchInEverySize(int size) {
    when(promptConfig.playerUISize()).thenReturn(size);
    int perPage = size - 9;
    open(new ListedSource(perPage + 1));
    assertEquals(perPage, heads().size());
    assertEquals(List.of("1/2"), lore("Next"));
    assertEquals(List.of("1/2"), lore("Previous"));

    click("Next");
    assertEquals(List.of("2/2"), lore("Next"));
    assertEquals(1, heads().size());

    search("P000");
    assertEquals(List.of("P000"), heads());
    assertEquals(List.of("1/1"), lore("Next"));
    assertEquals(size - 9 + 7, slotOf("Clear search"));

    click("Clear search");
    assertEquals(perPage, heads().size());
    assertFalse(shown().containsValue("Clear search"));
  }

  @Test
  void clearSearchIsThereOnlyWhileSearching() {
    open(new ListedSource(3));
    assertFalse(shown().containsValue("Clear search"));

    search("P00");
    assertEquals(Material.BARRIER, button("Clear search").getType());

    search(" ");
    assertFalse(shown().containsValue("Clear search"));
    assertEquals(3, heads().size());
  }

  @Test
  void aSearchThatFindsNobodyCanBeCleared() {
    open(new ListedSource(3));

    search("nobody");
    assertEquals(List.of("No players found!"), heads());
    click("Clear search");

    assertEquals(3, heads().size());
  }

  /** The menu goes on with the page it shows, so the next one has to belong to the same search. */
  @Test
  void aSearchThatCannotBeClearedGoesOn() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(1, "P000"));
    search("P0");
    source.answerPage(page(90, "P000"));

    click("Clear search");
    assertNull(source.pages.getLast().search());
    source.answerPage(new PlayerSource.NoPage(Component.text(NO_ANSWER)));
    assertEquals(List.of(NO_ANSWER), drainMessages());
    assertEquals(List.of("P000"), heads());

    click("Next");
    var next = source.pages.getLast();
    assertEquals("P0", next.search());
    assertEquals(45, next.offset());
  }

  @Test
  void aSearchAsksTheSourceForItsFirstPage() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(100, "Bob"));
    click("Next");
    source.answerPage(page(100, "Carl"));

    search("car");

    assertEquals("car", source.pages.getLast().search());
    assertEquals(0, source.pages.getLast().offset());
    assertFalse(screen.isOpen());
    source.answerPage(page(1, "Carl"));
    assertTrue(screen.isOpen());
  }

  @Test
  void aSearchWithoutAnAnswerFailsTheOpen() {
    var source = new HeldSource();
    open(source);
    source.answerPage(page(1, "Bob"));
    search("car");

    performTicks(PlayerUIScreen.REPLY_TICKS);

    assertEquals(1, failures.size());
    assertEquals(List.of(NO_ANSWER), drainMessages());
    assertEquals(List.of(), results);
  }

  @Test
  void anEmptyPageLineShowsNoPageNumbers() {
    when(promptConfig.pageLine()).thenReturn("");
    open(new ListedSource(100));

    assertEquals(List.of(), lore("Next"));
    assertEquals(List.of(), lore("Previous"));
  }

  private static PlayerUiPrompt preset(IntFunction<UIButton> button) {
    return new PlayerUiPrompt(
        "player_ui",
        "pick",
        "Choose",
        null,
        null,
        button.apply(0),
        new UIButton(true, 7, "Onward", "ARROW", "Go on", 0),
        true);
  }

  @Test
  void buttonsOfAPresetTellThePageBelowTheirOwnText() {
    open(new ListedSource(100), preset(slot -> new UIButton(true, slot, "Back", "ARROW", "", 0)));

    assertEquals(List.of("Go on", "1/3"), lore("Onward"));
    assertEquals("1/3", lore("Back").getLast());
    click("Onward");
    assertEquals(List.of("Go on", "2/3"), lore("Onward"));
  }

  /** The preset has the column of Clear search, column 8, for its own Next button. */
  @Test
  void clearSearchMovesAsideForAButtonOfAPreset() {
    open(new ListedSource(100), preset(slot -> null));
    search("P00");

    assertEquals(45 + 7, slotOf("Onward"));
    assertEquals(45 + 6, slotOf("Clear search"));
    click("Clear search");
    assertEquals(45, heads().size());
  }

  /** As a command with a player tag opens it, so that the on-cancel commands run. */
  @Test
  void aPromptWithoutAPageRunsItsOnCancelCommands() {
    var source = new HeldSource();
    var coordinator = managedPrompt(source);

    performTicks(PlayerUIScreen.REPLY_TICKS);

    verify(coordinator).coordinateCancellation(same(viewer), any());
    assertTrue(drainMessages().contains(NO_ANSWER));
  }

  @Test
  void aPageAfterThePromptWasCancelledOpensNothing() {
    var source = new HeldSource();
    var coordinator = managedPrompt(source);
    plugin.getScreenManager().cancelAll(viewer);
    clearInvocations(coordinator);

    source.answerPage(page(1, "Bob"));
    performTicks(PlayerUIScreen.REPLY_TICKS + 1);

    assertEquals(Map.of(), shown());
    verify(coordinator, never()).coordinateCancellation(any(), any());
  }

  private ExecutionCoordinator managedPrompt(HeldSource source) {
    when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("", ScreenType.CHAT, "p", ScreenType.PLAYER));
    var engine = new PromptEngine(plugin, scheduler, null);
    var coordinator = mock(ExecutionCoordinator.class);
    var manager =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            (p, t, context) -> new PlayerUIScreen(plugin, viewer, t, null, List.of(), source),
            p -> (task, retired) -> task.run(),
            null,
            coordinator);
    registerPromptHandlers(manager);
    engine.setExecutionCoordinator(coordinator);
    manager.startSession(viewer, "msg <p:Choose> <!!say failed>");
    assertEquals(1, source.pages.size());
    return coordinator;
  }
}

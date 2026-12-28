package dev.cyr1en.promptpaper.screen.playerui;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.parser.CommandLineParser;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.preset.PlayerUiPrompt;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptui.InputScreen;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** The players of this server, as PlayerUI lists them. */
class LocalPlayerSourceTest extends MockBukkitTest {

  private static final String REFUSED = "A typed filter cannot use perm.";

  private HeadCache heads;
  private PlayerMock viewer;
  private PlayerMock bob;
  private PlayerMock carl;

  @BeforeEach
  void setUpPlayers() {
    when(promptConfig.skullNameFormat()).thenReturn("%s");
    when(promptConfig.sorted()).thenReturn(true);
    heads = new HeadCache(plugin, scheduler);
    heads.registerBuiltInFilters();
    when(plugin.getHeadCache()).thenReturn(heads);
    viewer = createPlayer("Viewer");
    carl = createPlayer("Carl");
    bob = createPlayer("Bob");
  }

  private LocalPlayerSource source(String filter) {
    return new LocalPlayerSource(plugin, viewer, filter, false);
  }

  private static PlayerSource.Page page(PlayerSource source, String search, int offset, int limit) {
    var answer = source.page(search, offset, limit).toCompletableFuture();
    assertTrue(answer.isDone(), "a local page is there at once");
    return assertInstanceOf(PlayerSource.Page.class, answer.join());
  }

  private static List<String> names(PlayerSource source) {
    return page(source, null, 0, 45).rows().stream().map(row -> row.player().name()).toList();
  }

  private static Optional<PickedPlayer> confirm(PlayerSource source, PlayerMock player) {
    var clicked = new PickedPlayer(player.getUniqueId(), player.getName(), "");
    return source.confirm(clicked).toCompletableFuture().join();
  }

  @Test
  void aPageIsAPartOfTheSortedListAndKnowsTheWholeSize() {
    var page = page(source(null), null, 1, 1);

    assertEquals(3, page.total());
    assertEquals(List.of(), page.silentServers());
    assertEquals(carl.getUniqueId(), page.rows().getFirst().player().id());
    assertEquals(1, page.rows().size());
    assertEquals(0, heads.size(), "a head is built when it is shown");
    assertNotNull(page.rows().getFirst().head().get());
    assertEquals(1, heads.size());
  }

  @Test
  void aPageAfterTheLastPlayerIsEmpty() {
    var page = page(source(null), null, 45, 45);

    assertEquals(List.of(), page.rows());
    assertEquals(3, page.total());
  }

  @Test
  void aSearchCountsOnlyWhomItFinds() {
    var page = page(source(null), "AR", 0, 45);

    assertEquals(1, page.total());
    assertEquals("Carl", page.rows().getFirst().player().name());
  }

  private static List<String> names(PlayerSource source, String search, int offset, int limit) {
    return page(source, search, offset, limit).rows().stream()
        .map(row -> row.player().name())
        .toList();
  }

  @Test
  void turningThePageNeitherSkipsNorRepeatsAnyoneWhenPlayersComeAndGo() {
    var source = source(null);
    assertEquals(List.of("Bob", "Carl"), names(source, null, 0, 2));

    createPlayer("Aaron");
    assertEquals(List.of("Viewer"), names(source, null, 2, 2), "Carl was on the page before");
    bob.disconnect();
    assertEquals(List.of("Viewer"), names(source, null, 2, 2), "Viewer was not shown yet");
    assertEquals(3, page(source, null, 2, 2).total());

    assertEquals(List.of("Aaron", "Carl"), names(source, null, 0, 2));
    assertEquals(3, page(source, null, 2, 2).total());
  }

  @Test
  void whoLeftOrVanishedSinceTheListWasMadeIsNotShown() {
    var vanish = mock(VanishProvider.class);
    hooks.replace(VanishProvider.class, vanish);
    var source = source(null);
    names(source, null, 0, 1);

    when(vanish.isVanished(carl)).thenReturn(true);

    assertEquals(List.of("Viewer"), names(source, null, 1, 2));
  }

  @Test
  void aPageThatEveryoneLeftIsLookedUpAgain() {
    var source = source(null);
    names(source, null, 0, 1);
    createPlayer("Dora");

    carl.disconnect();

    assertEquals(List.of("Dora"), names(source, null, 1, 1));
    assertEquals(3, page(source, null, 1, 1).total());
  }

  @Test
  void aNewSearchIsMadeOnEveryPage() {
    var source = source(null);
    names(source, null, 0, 1);

    assertEquals(List.of("Carl"), names(source, "r", 0, 1));
    assertEquals(List.of("Viewer"), names(source, "r", 1, 1));
    assertEquals(List.of("Carl"), names(source, null, 1, 1));
  }

  @Test
  void aRefusedClickEndsTheOldList() {
    var source = source(null);
    names(source, null, 0, 1);
    bob.disconnect();
    assertEquals(List.of("Carl"), names(source, null, 1, 1));

    assertEquals(Optional.empty(), confirm(source, bob));

    assertEquals(List.of("Viewer"), names(source, null, 1, 1));
  }

  @Test
  void aFilterWithoutItsPluginIsLoggedOnce() {
    var logger = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    var source = source("wgrmspawn;");

    assertEquals(List.of(), names(source, null, 0, 1));
    names(source, null, 0, 1);
    names(source, "b", 0, 1);
    confirm(source, bob);

    verify(logger).warn(contains("needs a plugin that is not installed"));
  }

  @Test
  void aPlayerIsOnTheServerThatTheProxyNames() {
    assertEquals("", page(source(null), null, 0, 45).rows().getFirst().player().server());
    assertEquals("", confirm(source(null), bob).orElseThrow().server());

    network.link(viewer, "survival");

    assertEquals("survival", page(source(null), null, 0, 45).rows().getFirst().player().server());
    assertEquals(
        new PickedPlayer(bob.getUniqueId(), "Bob", "survival"),
        confirm(source(null), bob).orElseThrow());
  }

  @Test
  void aClickOnSomeoneWhoLeftIsRefused() {
    var source = source(null);
    assertTrue(confirm(source, bob).isPresent());

    bob.disconnect();

    assertEquals(Optional.empty(), confirm(source, bob));
  }

  @Test
  void aClickOnSomeoneWhoVanishedIsRefused() {
    var vanish = mock(VanishProvider.class);
    hooks.replace(VanishProvider.class, vanish);
    when(vanish.isVanished(bob)).thenReturn(true);

    assertEquals(Optional.empty(), confirm(source(null), bob));
    assertEquals(List.of("Carl", "Viewer"), names(source(null)));
  }

  @Test
  void aClickOnSomeoneTheFilterNoLongerMatchesIsRefused() {
    var staff = bob.addAttachment(plugin, "group.staff", true);
    var source = source("permgroup.staff;");
    assertTrue(confirm(source, bob).isPresent());

    bob.removeAttachment(staff);

    assertEquals(Optional.empty(), confirm(source, bob));
  }

  @Test
  void thePermissionFilterListsWhoHoldsTheNode() {
    bob.addAttachment(plugin, "duels.join", true);
    carl.addAttachment(plugin, "duels.watch", true);

    assertEquals(List.of("Bob"), names(source("permduels.join;")));
    assertEquals(List.of(), names(source("permduels.other;")));
  }

  /** {@code s} leaves out the viewer, {@code r10} is a radius around them, {@code w} a world. */
  @ParameterizedTest
  @CsvSource({
    "permduels.join;s, Bob Carl",
    "spermduels.join;, Bob Carl",
    "r10permduels.join;s, Bob",
    "wpermduels.join;r10s, Bob",
    "permduels.join;permduels.vip;, Viewer",
  })
  void thePermissionFilterCombinesWithTheOthers(String filter, String expected) {
    viewer.addAttachment(plugin, "duels.join", true);
    viewer.addAttachment(plugin, "duels.vip", true);
    bob.addAttachment(plugin, "duels.join", true);
    carl.addAttachment(plugin, "duels.join", true);
    bob.teleport(viewer.getLocation());
    carl.teleport(server.addSimpleWorld("elsewhere").getSpawnLocation());

    assertEquals(expected, String.join(" ", names(source(filter))));
  }

  @Test
  void theNameFormatOfTheFirstFilterAppliesToThePermissionFilter() {
    bob.addAttachment(plugin, "duels.join", true);
    when(promptConfig.getFilterFormat("Permission")).thenReturn("Duelist %s");

    var head = page(source("permduels.join;"), null, 0, 45).rows().getFirst().head().get();

    assertEquals(
        "Duelist Bob",
        PlainTextComponentSerializer.plainText().serialize(head.getItemMeta().displayName()));
  }

  /** Reads the tag as a command line has it, dots, dashes and all. */
  @Test
  void aTagKeepsThePermissionFilterWhole() {
    var tag =
        new CommandLineParser()
            .parse("duel <p:permmy-duels.join_now;s:Against whom?>")
            .promptTags()
            .getFirst();

    assertEquals("permmy-duels.join_now;s", tag.filter());
    assertEquals("Against whom?", tag.displayText());
  }

  /** Opens the picker of a tag and returns why it did not open, or null if it did. */
  private Throwable failureOf(InputScreen screen) {
    var failure = new AtomicReference<Throwable>();
    screen.onOpenFailure(failure::set);
    screen.onResult(result -> {});
    try {
      screen.open();
    } catch (RuntimeException e) {
      // MockBukkit cannot make a chest with a component title, so an accepted filter ends here.
      return null;
    }
    return failure.get();
  }

  private InputScreen fromTag(String filter, boolean trustedOrigin) {
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("p", ScreenType.PLAYER));
    when(promptConfig.playerUISize()).thenReturn(54);
    var tag = new CommandLineParser().parse("duel <p:" + filter + ":Who?>").promptTags().getFirst();
    return new PromptFactory(plugin).createFromTag(viewer, tag, null, trustedOrigin);
  }

  @ParameterizedTest
  @ValueSource(strings = {"permduels.join;", "spermduels.join;", "r10permduels.join;s"})
  void aTypedTagCannotAskWhoHoldsAPermission(String filter) {
    assertNotNull(failureOf(fromTag(filter, false)));
    assertEquals(REFUSED, viewer.nextMessage());
  }

  @Test
  void aTypedTagWithoutThePermissionFilterOpens() {
    assertNull(failureOf(fromTag("s", false)));
    assertNull(viewer.nextMessage());
  }

  @Test
  void aLineTheConsoleWroteMayAskWhoHoldsAPermission() {
    assertNull(failureOf(fromTag("permduels.join;", true)));
    assertNull(viewer.nextMessage());
  }

  @Test
  void aPresetMayAskWhoHoldsAPermission() {
    when(promptConfig.playerUISize()).thenReturn(54);
    var preset =
        new PlayerUiPrompt("player_ui", "duel", "Who?", "permduels.join;", null, null, null, true);

    assertNull(failureOf(new PromptFactory(plugin).create(viewer, preset)));
    assertNull(viewer.nextMessage());
  }
}

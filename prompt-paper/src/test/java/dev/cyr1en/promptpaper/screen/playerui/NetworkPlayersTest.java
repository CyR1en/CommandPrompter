package dev.cyr1en.promptpaper.screen.playerui;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Query;
import dev.cyr1en.promptnetwork.Message.QueryResult;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.Network.Standing;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.network.TestProxy;
import dev.cyr1en.promptpaper.network.TestProxy.Person;
import dev.cyr1en.promptpaper.preset.PlayerUiPrompt;
import dev.cyr1en.promptpaper.util.PluginLogger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * Whose players a picker lists. Ann looks at it on this server, where Al is as well. Bob is on
 * {@code survival} and Cy on {@code creative}, behind the real proxy logic.
 */
class NetworkPlayersTest extends MockBukkitTest {
  @TempDir Path folder;
  private final Set<Player> vanished = new HashSet<>();
  private HeadCache heads;
  private PluginLogger logger;
  private TestProxy proxy;
  private PlayerMock ann;
  private PlayerMock al;
  private Person bob;
  private Person cy;

  @BeforeEach
  void setUpNetwork() throws Exception {
    when(i18n.get(anyString(), any(Player.class), any(Placeholder[].class)))
        .thenAnswer(
            call ->
                Component.text(
                    Stream.concat(
                            Stream.of(call.<String>getArgument(0)),
                            Arrays.stream(call.getArguments())
                                .skip(2)
                                .map(value -> ((Placeholder) value).value()))
                        .reduce((a, b) -> a + " " + b)
                        .orElseThrow()));
    logger = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    when(promptConfig.skullNameFormat()).thenReturn("%s");
    when(promptConfig.serverLine()).thenReturn("&8%server%");
    when(promptConfig.sorted()).thenReturn(true);
    hooks.replace(VanishProvider.class, vanished::contains);
    heads = new HeadCache(plugin, scheduler);
    heads.registerBuiltInFilters();
    when(plugin.getHeadCache()).thenReturn(heads);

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

  private PlayerSource source(String filter, CommandOrigin origin, boolean typed, boolean allowed) {
    var prompt =
        new PlayerUiPrompt(
            "player_ui",
            "target",
            "Who?",
            filter,
            null,
            null,
            null,
            true,
            null,
            null,
            false,
            typed);
    return new PromptPlayerSource(plugin, ann, prompt, origin, typed, allowed);
  }

  /** A preset in a command of this server. */
  private PlayerSource preset(String filter) {
    return source(filter, CommandOrigin.SERVER, false, true);
  }

  private static PlayerSource.Answer answer(PlayerSource source, String search) {
    var answer = source.page(search, 0, 45).toCompletableFuture();
    assertTrue(answer.isDone(), "nothing is silent, so the answer must be there");
    return answer.join();
  }

  private static PlayerSource.Page page(PlayerSource source, String search) {
    return assertInstanceOf(PlayerSource.Page.class, answer(source, search));
  }

  private static String names(PlayerSource source, String search) {
    return String.join(
        " ", page(source, search).rows().stream().map(row -> row.player().name()).toList());
  }

  private static String names(PlayerSource source) {
    return names(source, null);
  }

  private static String reason(PlayerSource source) {
    return plain(assertInstanceOf(PlayerSource.NoPage.class, answer(source, null)).reason());
  }

  private static String plain(Component text) {
    return PlainTextComponentSerializer.plainText().serialize(text);
  }

  private static PickedPlayer picked(Person person) {
    return new PickedPlayer(person.id, person.name, person.server());
  }

  private Optional<PickedPlayer> click(PlayerSource source, Person person) {
    var answer = source.confirm(picked(person)).toCompletableFuture();
    assertTrue(answer.isDone());
    return answer.join();
  }

  /** The other servers say that these players of theirs pass every filter. */
  private void pass(String server, Person... players) {
    var ids = Arrays.stream(players).map(player -> player.id).toList();
    proxy
        .server(server)
        .answer(Query.class, query -> new QueryResult(query.question(), true, ids))
        .answer(
            Message.Check.class,
            check -> new Message.CheckResult(check.question(), ids.contains(check.player())));
  }

  // ---- Where --------------------------------------------------------------------------------

  @ParameterizedTest
  @CsvSource({
    "PROXY, , Al Ann Bob Cy",
    "PROXY, s, Al Bob Cy",
    "PROXY, srv;, Al Ann",
    "PROXY, srv;s, Al",
    "SERVER, , Al Ann",
    "DELEGATE, , Al Ann",
    "SERVER, n, Al Ann Bob Cy",
    "SERVER, ns, Al Bob Cy",
    "SERVER, n;s;, Al Bob Cy",
    "SERVER, srvsurvival;, Bob",
    "SERVER, srvSurvival;, Bob",
    "PROXY, srvsurvival;, Bob",
    "SERVER, 'srvsurvival, creative;', Bob Cy",
    "SERVER, srvhere;s, Al",
    "SERVER, srvgames;, Bob Cy",
  })
  void theFilterAndTheCommandSayWhoIsListed(CommandOrigin origin, String filter, String expected)
      throws Exception {
    startProxy();
    proxy.write("config.yml", "groups: {games: [survival, creative]}");

    assertEquals(expected, names(source(filter, origin, false, true)));
    assertEquals(List.of(), proxy.server("survival").heard(Query.class), "the proxy knows this");
  }

  @Test
  void aNameWithADashIsOneServer() throws Exception {
    startProxy();
    proxy.join("Dan", "survival-1");

    assertEquals("Dan", names(preset("srvsurvival-1;")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"w", "r50", "wgr"})
  void aFilterAboutWhereTheViewerStandsListsThisServerInAProxyCommand(String filter)
      throws Exception {
    startProxy();

    // WorldGuard is not here, so nobody is in the same region.
    var expected = filter.equals("wgr") ? "" : "Al Ann";
    assertEquals(expected, names(source(filter, CommandOrigin.PROXY, false, true)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"nw", "r50n", "nwgr", "srv;n", "srvsurvival;w", "wgrsrvsurvival;"})
  void aFilterAboutWhereTheViewerStandsCannotBeCombinedWithOtherServers(String filter)
      throws Exception {
    assertEquals("player_ui.only_here", reason(preset(filter)));
    startProxy();
    assertEquals("player_ui.only_here", reason(preset(filter)));
  }

  @Test
  void aPresetForTheNetworkListsThisServerWithoutAProxy() throws Exception {
    al.addAttachment(plugin, "duels.join", true);
    ann.addAttachment(plugin, "duels.join", true);
    assertEquals("Al", names(preset("npermduels.join;s")));

    startProxy();
    pass("survival", bob);
    pass("creative");
    assertEquals("Al Bob", names(preset("npermduels.join;s")));
  }

  @Test
  void aPartThatIsTakenOutDoesNotJoinItsNeighbours() {
    al.addAttachment(plugin, "group.vip", true);

    assertEquals("Al Ann", names(preset("penrmgroup.vip;")));
  }

  @Test
  void withoutAProxyTheHeadsAreFormattedByTheFilterAfterN() {
    when(promptConfig.getFilterFormat("Permission")).thenReturn("Duelist %s");
    al.addAttachment(plugin, "duels.join", true);

    var head = page(preset("npermduels.join;"), null).rows().getFirst().head().get();

    assertEquals("Duelist Al", plain(head.getItemMeta().displayName()));
  }

  @Test
  void aNamedServerNeedsTheProxy() {
    assertEquals("player_ui.no_proxy", reason(preset("srvsurvival;")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"n", "srvsurvival;"})
  void someoneWhoHasJustJoinedWaitsForTheProxy(String filter) throws Exception {
    startProxy();
    ann = createPlayer("Eve");
    assertEquals(Standing.JOINING, plugin.network().standing(ann.getUniqueId()));

    var waiting = preset(filter).page(null, 0, 45).toCompletableFuture();
    assertFalse(waiting.isDone());
    proxy.join(ann);

    var page = assertInstanceOf(PlayerSource.Page.class, waiting.join());
    assertTrue(page.rows().stream().anyMatch(row -> row.player().name().equals("Bob")));
  }

  @Test
  void someoneWhoHasJustJoinedIsToldWhenTheProxyStaysSilent() throws Exception {
    startProxy();
    ann = createPlayer("Eve");

    var waiting = preset("n").page(null, 0, 45).toCompletableFuture();
    performTicks(30);

    var answer = assertInstanceOf(PlayerSource.NoPage.class, waiting.join());
    assertEquals("player_ui.no_answer", plain(answer.reason()));
  }

  @ParameterizedTest
  @EnumSource(CommandOrigin.class)
  void aTypedTagListsThisServerWithoutThePermission(CommandOrigin origin) throws Exception {
    startProxy();

    assertEquals("Al Ann", names(source(null, origin, true, false)));
    assertEquals("Al", names(source("ns", origin, true, false)));
    assertEquals("player_ui.no_permission", reason(source("srvsurvival;", origin, true, false)));
    assertEquals("Bob", names(source("srvsurvival;", origin, true, true)));
  }

  @Test
  void anUnknownServerIsNamedToThePlayerAndItsTagInTheLog() throws Exception {
    startProxy();

    assertEquals("player_ui.unknown_server survva", reason(preset("srvsurvva;")));
    assertEquals("player_ui.unknown_server survva", reason(preset("srvsurvva;")));
    verify(logger, times(1)).warn(contains("the preset target names 'survva'"));
  }

  /** The log would otherwise be theirs to fill. */
  @Test
  void anUnknownServerInATypedTagIsNotLogged() throws Exception {
    startProxy();

    var typed = source("srvsurvival,survva;", CommandOrigin.SERVER, true, true);
    assertEquals("player_ui.unknown_server survva", reason(typed));
    verify(logger, never()).warn(anyString());
  }

  @Test
  void aMistakeThatIsStillThereAfterAReloadIsLoggedAgain() throws Exception {
    startProxy();
    source("nvip", CommandOrigin.SERVER, false, true).page(null, 0, 45);
    promptConfig = mock(PromptConfig.class);
    when(configLoader.getPromptConfig()).thenReturn(promptConfig);
    source("nvip", CommandOrigin.SERVER, false, true).page(null, 0, 45);

    verify(logger, times(2)).warn(contains("parts that this server cannot use: 'vip'"));
  }

  /** Bob's server is named survival. LuckPerms is not here. */
  @ParameterizedTest
  @CsvSource({
    "SERVER, nvip, 'vip'",
    "SERVER, nlpgvip;, 'lpgvip;'",
    "SERVER, nttvip lpo, 'tt', 'vip', 'lpo'",
    "SERVER, nsrvsurvival, 'srvsurvival'",
    "SERVER, srvsurvival, 'srvsurvival'",
    "PROXY, vip, 'vip'",
  })
  void aMistakeInAFilterIsLoggedOncePerPromptButNotForATypedTag(ArgumentsAccessor values)
      throws Exception {
    startProxy();
    var origin = CommandOrigin.valueOf(values.getString(0));
    var filter = values.getString(1);
    var mistakes =
        String.join(", ", values.toList().stream().skip(2).map(part -> "'" + part + "'").toList());

    source(filter, origin, true, true).page(null, 0, 45);
    verify(logger, never()).warn(contains("parts that this server cannot use"));

    source(filter, origin, false, true).page(null, 0, 45);
    source(filter, origin, false, true).page(null, 0, 45);
    var expected = "the preset target has parts that this server cannot use: " + mistakes + ". ";
    verify(logger, times(1)).warn(contains(expected));

    source(filter + "zz", origin, false, true).page(null, 0, 45);
    verify(logger, times(2)).warn(contains("parts that this server cannot use"));
  }

  @Test
  void aFilterWithoutMistakesIsNotLogged() throws Exception {
    startProxy();
    pass("survival", bob);
    pass("creative");

    names(preset("n;s; permduels.join;"));
    names(preset("s"));

    verify(logger, never()).warn(anyString());
  }

  @Test
  void aServerNameIsNotReadAsFormattedText() throws Exception {
    startProxy();

    assertEquals("player_ui.unknown_server \\<red>", reason(preset("srv<red>;")));
  }

  // ---- Who ----------------------------------------------------------------------------------

  @ParameterizedTest
  @CsvSource({
    "nlpgvip;, lpgvip;",
    "srvsurvival;lpgvip;, lpgvip;",
    "lpgvip;srvsurvival;s, lpgvip;",
    "ntt, tt",
    "tnn, tn",
    "nhts, ht",
    "nwgrmspawn;, wgrmspawn;",
    "wgrospawn;n, wgrospawn;",
    "srvsurvival;permduels.join;s, permduels.join;",
    "npermduels.join;lpgvip;tt, permduels.join; lpgvip; tt",
    "penrmgroup.vip;, pe rmgroup.vip;",
    "nqqq, qqq",
  })
  void theOtherServerIsAskedForItsPlayersWithTheRestOfTheFilter(String filter, String who)
      throws Exception {
    startProxy();
    pass("survival", bob);
    pass("creative");

    assertEquals("Bob", names(preset(filter)));

    var asked = proxy.server("survival").heard(Query.class).getFirst();
    assertEquals(who, asked.who());
    assertEquals(ann.getUniqueId(), asked.viewer());
    assertEquals("Ann", asked.viewerName());
  }

  @Test
  void aTypedTagCannotAskTheNetworkWhoHoldsAPermission() throws Exception {
    startProxy();

    var typed = source("npermduels.join;", CommandOrigin.SERVER, true, true);
    assertEquals("player_ui.permission_filter", reason(typed));
    assertEquals(List.of(), proxy.server("survival").heard(Query.class));
  }

  @Test
  void aFilterThatTheProxyWouldNotAnswerIsRefusedAtOnce() throws Exception {
    startProxy();
    pass("survival", bob);
    pass("creative");
    var longest = "perm" + "x".repeat(251) + ";";

    assertEquals("Bob", names(preset("n" + longest)));
    assertEquals("player_ui.filter_too_long", reason(preset("n" + longest + "tt")));
  }

  @Test
  void aSearchMatchesPlayersAndServers() throws Exception {
    startProxy();

    assertEquals("Bob", names(preset("n"), "OB"));
    assertEquals("Cy", names(preset("n"), "creat"));
    assertEquals("", names(preset("n"), "nobody"));
  }

  // ---- What a head shows --------------------------------------------------------------------

  private ItemStack headOfBob() {
    return page(preset("srvsurvival;"), null).rows().getFirst().head().get();
  }

  private static Component name(ItemStack head) {
    return head.getItemMeta().displayName();
  }

  @Test
  void aHeadHasTheSkinTheNameAndTheServer() throws Exception {
    startProxy();
    proxy.server("survival").show(bob, true, "abc123", "<red>[VIP] Bob");

    var head = headOfBob();

    assertEquals(Material.PLAYER_HEAD, head.getType());
    assertEquals("[VIP] Bob", plain(name(head)));
    assertTrue(GsonComponentSerializer.gson().serialize(name(head)).contains("red"));
    assertEquals(List.of("survival"), head.lore().stream().map(NetworkPlayersTest::plain).toList());
    var profile = ((SkullMeta) head.getItemMeta()).getPlayerProfile();
    assertEquals(bob.id, profile.getId());
    var textures = profile.getProperties().iterator().next();
    assertEquals("textures", textures.getName());
    assertEquals(
        "{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/abc123\"}}}",
        new String(Base64.getDecoder().decode(textures.getValue()), StandardCharsets.UTF_8));
    assertEquals(0, heads.size(), "a head from elsewhere is not kept");
  }

  @Test
  void aHeadWithoutASkinStaysPlain() throws Exception {
    startProxy();

    var head = headOfBob();

    assertEquals("Bob", plain(name(head)));
    assertNull(((SkullMeta) head.getItemMeta()).getPlayerProfile());
  }

  /** The proxy leaves such a skin out as well, so it is given to the head directly. */
  @ParameterizedTest
  @ValueSource(strings = {"../x", "abc 123", "abc?x", ""})
  void aSkinThatIsNotAnIdIsNotUsed(String skin) {
    var head = heads.remoteHead(UUID.randomUUID(), "Bob", skin, Component.text("Bob"));

    assertNull(((SkullMeta) head.getItemMeta()).getPlayerProfile());
  }

  @Test
  void aNameFromElsewhereBringsNoAction() throws Exception {
    startProxy();
    proxy
        .server("survival")
        .show(
            bob, true, "", "<click:run_command:'/op Bob'><hover:show_text:Hi>Bob</hover></click>");

    var name = name(headOfBob());

    assertEquals("Bob", plain(name));
    var json = GsonComponentSerializer.gson().serialize(name);
    assertFalse(json.contains("click") || json.contains("hover"), json);
  }

  @Test
  void aNameThatIsTooLongFallsBackToThePlainOne() throws Exception {
    startProxy();
    proxy.server("survival").show(bob, true, "", "<red>" + "x".repeat(150));

    assertEquals("Bob", plain(name(headOfBob())));
  }

  @Test
  void theServerLineCanBeHidden() throws Exception {
    startProxy();
    when(promptConfig.serverLine()).thenReturn("");

    assertNull(headOfBob().lore());
  }

  @Test
  void theNameOfAServerIsPlainTextInTheServerLine() throws Exception {
    startProxy();
    var name = "<click:run_command:/op>R&cD";
    proxy.join("Dan", name);
    when(promptConfig.serverLine()).thenReturn("<gradient:red:blue>On %server%</gradient>");

    var head = page(preset("n"), "Dan").rows().getFirst().head().get();

    var line = head.lore().getFirst();
    assertEquals("On " + name, plain(line));
    assertFalse(GsonComponentSerializer.gson().serialize(line).contains("clickEvent"));
    assertFalse(GsonComponentSerializer.gson().serialize(line).contains("click_event"));
  }

  // ---- Time and silence ---------------------------------------------------------------------

  @Test
  void aServerThatStaysSilentIsNamedAndLeftOut() throws Exception {
    startProxy();
    pass("survival", bob);

    var waiting = preset("nlpgvip;").page(null, 0, 45).toCompletableFuture();
    assertFalse(waiting.isDone());
    performTicks(15);

    var page = assertInstanceOf(PlayerSource.Page.class, waiting.join());
    assertEquals(List.of("creative"), page.silentServers());
    assertEquals(List.of("Bob"), page.rows().stream().map(row -> row.player().name()).toList());
  }

  @Test
  void turningThePageDoesNotAskTheServersAgainButANewMenuDoes() throws Exception {
    startProxy();
    pass("survival", bob);
    pass("creative", cy);
    var source = preset("nlpgvip;");
    names(source);
    source.page(null, 45, 45);
    source.page("b", 0, 45);
    assertEquals(1, proxy.server("survival").heard(Query.class).size());

    var dan = proxy.join("Dan", "survival");
    pass("survival", bob, dan);

    assertEquals("Bob Cy Dan", names(preset("nlpgvip;")));
  }

  @Test
  void aPlayerIsListedOnceTheirServerHasAnswered() throws Exception {
    startProxy();
    var eve = createPlayer("Eve");
    assertEquals("Al Ann Bob Cy", names(preset("n")));

    proxy.join(eve);

    assertEquals("Al Ann Bob Cy Eve", names(preset("n")));
  }

  // ---- Clicks -------------------------------------------------------------------------------

  @Test
  void aConfirmedClickHasTheServerThePlayerIsOnNow() throws Exception {
    startProxy();
    var source = preset("n");
    names(source);
    var clicked = picked(bob);
    proxy.move(bob, "creative");

    var confirmed = source.confirm(clicked).toCompletableFuture().join();

    assertEquals(new PickedPlayer(bob.id, "Bob", "creative"), confirmed.orElseThrow());
  }

  /** The menu asks for a page first, but a source does not depend on that. */
  @Test
  void aClickCanBeCheckedBeforeAnyPageWasAskedFor() throws Exception {
    startProxy();

    assertEquals(picked(bob), click(preset("n"), bob).orElseThrow());
  }

  @Test
  void aClickOnSomeoneWhoLeftTheNamedServerIsRefused() throws Exception {
    startProxy();
    var source = preset("srvsurvival;");
    names(source);
    var clicked = picked(bob);
    proxy.move(bob, "creative");

    assertEquals(Optional.empty(), source.confirm(clicked).toCompletableFuture().join());
    assertEquals("", names(source));
  }

  @Test
  void aClickOnSomeoneWhoVanishedIsRefused() throws Exception {
    startProxy();
    var source = preset("n");
    assertEquals("Al Ann Bob Cy", names(source));
    proxy.server("survival").show(bob, false, "", "");

    assertEquals(Optional.empty(), click(source, bob));
    assertEquals("Al Ann Cy", names(source));
  }

  /** The proxy hears of it a tick later, so this server has to say it by itself. */
  @Test
  void aClickOnSomeoneHereWhoHasJustVanishedIsRefused() throws Exception {
    startProxy();
    var source = preset("n");
    names(source);
    vanished.add(al);

    assertEquals(Optional.empty(), click(source, proxy.person(al)));
  }

  @Test
  void aRefusedClickIsFollowedByNewAnswers() throws Exception {
    startProxy();
    pass("survival", bob);
    pass("creative", cy);
    var source = preset("nlpgvip;");
    assertEquals("Bob Cy", names(source));
    pass("survival");

    assertEquals("Bob Cy", names(source), "still the answers from a moment ago");
    assertEquals(Optional.empty(), click(source, bob));
    assertEquals("Cy", names(source));
    names(source);
    assertEquals(2, proxy.server("survival").heard(Query.class).size(), "asked again only once");
  }

  @Test
  void anUnansweredClickIsFollowedByNewAnswers() throws Exception {
    startProxy();
    pass("survival", bob);
    pass("creative", cy);
    var source = preset("nlpgvip;");
    names(source);
    proxy.server("survival").answer(Message.Check.class, check -> null);

    var clicked = source.confirm(picked(bob)).toCompletableFuture();
    assertFalse(clicked.isDone());
    // The menu can give up before the proxy does.
    names(source);

    assertEquals(2, proxy.server("survival").heard(Query.class).size());
    performTicks(15);
    var failure = assertThrows(CompletionException.class, clicked::join);
    assertInstanceOf(TimeoutException.class, failure.getCause(), "not the same as refused");
  }

  @Test
  void aClickIsCheckedWithTheWholeFilter() throws Exception {
    startProxy();
    pass("survival", bob);

    var source = preset("srvsurvival;lpgvip;s");
    names(source);

    assertEquals(picked(bob), click(source, bob).orElseThrow());

    assertEquals("lpgvip;", proxy.server("survival").heard(Message.Check.class).getFirst().who());
  }
}

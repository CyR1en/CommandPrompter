package dev.cyr1en.promptpaper.screen.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Message.ListServers;
import dev.cyr1en.promptnetwork.Message.ServersResult.Row;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.config.sub.ServerUiConfig;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.screen.ScreenManager.DispatchMode;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.gui.Gui;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.ComponentIteratorType;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ServerPickerScreenTest extends ServerPromptTest {
  private static final int PREVIOUS = 45 + 2;
  private static final int CANCEL = 45 + 4;
  private static final int NEXT = 45 + 6;

  private static final String PRESET =
      """
      {"type": "server_ui", "id": "where", "prompt_text": "Pick one"}
      """;

  private void ask() {
    screens.startSession(player, "go <srv:Where to?> <!!sorry>");
  }

  private Inventory menu() {
    return player.getOpenInventory().getTopInventory();
  }

  private boolean menuIsOpen() {
    return menu() != null && Gui.getGui(menu()) != null;
  }

  private void click(int slot) {
    player.simulateInventoryClick(player.getOpenInventory(), slot);
  }

  private ItemStack item(int slot) {
    return menu().getItem(slot);
  }

  private String name(int slot) {
    return plain(item(slot).getItemMeta().displayName());
  }

  private List<String> lore(int slot) {
    var lore = item(slot).getItemMeta().lore();
    return lore == null ? List.of() : lore.stream().map(ServerPromptTest::plain).toList();
  }

  /** The names in the rows above the buttons. */
  private List<String> listed() {
    var items = Arrays.copyOf(menu().getContents(), menu().getSize() - 9);
    return Arrays.stream(items)
        .filter(Objects::nonNull)
        .map(item -> plain(item.getItemMeta().displayName()))
        .toList();
  }

  private void assertEnded(String... messages) {
    assertFalse(menuIsOpen());
    assertFalse(screens.hasActiveScreen(player));
    assertEquals(List.of("sorry"), ran);
    assertEquals(List.of(messages), messages());
  }

  @Test
  void theTagShowsTheServersInTheProxysOrderAndAnswersWithTheName() {
    proxyHas(SURVIVAL, new Row("lobby", "&aThe Lobby", "", true, 3));
    ask();

    assertEquals("Where to?", plain(titles.getLast()));
    assertEquals(54, menu().getSize());
    assertEquals(List.of("survival", "The Lobby"), listed());
    assertEquals(
        "<!italic><green>The Lobby", ComponentUtil.serialize(item(1).getItemMeta().displayName()));

    click(1);

    assertEquals(List.of("go lobby"), ran);
    assertFalse(menuIsOpen());
  }

  @Test
  void aServerShowsItsPlayersAndTheOneYouAreOnIsMarked() {
    proxyHas(LOBBY, SURVIVAL);
    ask();

    assertEquals(List.of("3 online"), lore(0));
    assertEquals(List.of("You are here", "12 online"), lore(1));
  }

  @Test
  void aServerThatIsDownSaysSoAndCanStillBePicked() {
    proxyHas(LOBBY, MINIGAMES);
    ask();

    assertEquals(List.of("Offline"), lore(1));
    click(1);
    assertEquals(List.of("go minigames"), ran);
  }

  @Test
  void aBlankLineIsLeftOut() {
    when(promptConfig.serverUi()).thenReturn(new ServerUiConfig("Compass", "", "Here", ""));
    proxyHas(LOBBY, SURVIVAL, MINIGAMES);
    ask();

    assertEquals(List.of(), lore(0));
    assertEquals(List.of("Here"), lore(1));
    assertEquals(List.of(), lore(2));
  }

  @Test
  void anIconThatThisServerDoesNotKnowBecomesTheDefaultIconAndIsNamed() {
    var console = mock(HeadCache.class);
    when(plugin.getHeadCache()).thenReturn(console);
    when(promptConfig.serverUi()).thenReturn(new ServerUiConfig("Clock", "", "", ""));
    proxyHas(
        new Row("a", "", "diamond_sword", true, 0),
        new Row("b", "", "", true, 0),
        new Row("c", "", "not_a_material", true, 0),
        new Row("d", "", "air", true, 0),
        new Row("e", "", "water", true, 0));
    ask();

    assertEquals(Material.DIAMOND_SWORD, item(0).getType());
    for (int slot = 1; slot < 5; slot++) assertEquals(Material.CLOCK, item(slot).getType());
    for (var wrong : List.of("not_a_material", "air", "water")) {
      verify(console).warnOnce(eq("icon " + wrong), contains("no item \"" + wrong + '"'));
    }
    verifyNoMoreInteractions(console);
  }

  @Test
  void aDefaultIconThatIsNoItemBecomesACompass() {
    when(plugin.getHeadCache()).thenReturn(mock(HeadCache.class));
    when(promptConfig.serverUi()).thenReturn(new ServerUiConfig("nonsense", "", "", ""));
    proxyHas(LOBBY);
    ask();

    assertEquals(Material.COMPASS, item(0).getType());
  }

  @Test
  void aTitleBringsNoActionAndIsNotItalic() {
    proxyHas(new Row("lobby", "<click:run_command:'/op me'><hover:show_text:x>Hub", "", true, 0));
    ask();

    var title = item(0).getItemMeta().displayName();
    assertEquals("Hub", plain(title));
    assertEquals(TextDecoration.State.FALSE, title.decoration(TextDecoration.ITALIC));
    for (var part : title.iterable(ComponentIteratorType.DEPTH_FIRST)) {
      assertNull(part.clickEvent());
      assertNull(part.hoverEvent());
    }
  }

  @Test
  void aNameIsNotReadAsFormatting() {
    proxyHas(new Row("<red>raid", "<red>raid", "", true, 0));
    ask();

    assertEquals("<red>raid", name(0));
  }

  @Test
  void theButtonsTurnPagesThatComeFromTheProxy() {
    proxyHas(servers(100));
    ask();
    assertEquals("s0", name(0));
    assertEquals("s44", name(44));

    click(NEXT);
    assertEquals("s45", name(0));
    click(NEXT);
    assertEquals("s90", name(0));
    assertEquals(10, listed().size());
    click(NEXT);
    assertEquals("s0", name(0));
    click(PREVIOUS);
    assertEquals("s90", name(0));

    assertEquals(List.of(0, 45, 90, 0, 90), askedOffsets());
    assertTrue(network.sent(ListServers.class).stream().allMatch(asked -> asked.limit() == 45));
    click(9);
    assertEquals(List.of("go s99"), ran);
  }

  @Test
  void aSmallerMenuAsksForSmallerPages() {
    when(playerUi.size()).thenReturn(18);
    proxyHas(servers(10));
    ask();

    assertEquals(18, menu().getSize());
    assertEquals(9, listed().size());
    click(9 + 6);
    assertEquals(List.of("s9"), listed());
    assertEquals(List.of(0, 9), askedOffsets());
  }

  @Test
  void theButtonsAskForNothingWhenThereIsOnePage() {
    proxyHas(servers(45));
    ask();
    click(NEXT);
    click(PREVIOUS);

    assertEquals(List.of(0), askedOffsets());
  }

  @Test
  void aPageThatIsOnItsWayIsAskedForOnce() {
    proxyHas(servers(100));
    ask();
    network.hold(ListServers.class);
    click(NEXT);
    click(NEXT);
    assertEquals(1, network.waiting.size());
    assertEquals("s0", name(0));

    proxyAnswers(servers(100));
    assertEquals("s45", name(0));
  }

  @Test
  void aPageThatIsGoneLeadsBackToTheFirst() {
    proxyHas(servers(46));
    ask();
    proxyHas(servers(3));
    click(NEXT);

    assertEquals(List.of("s0", "s1", "s2"), listed());
  }

  @Test
  void noAnswerToAPageTurnKeepsThePageAndTheButtonsCanAskAgain() {
    proxyHas(servers(46));
    ask();
    network.answer(ListServers.class, asked -> null);
    click(NEXT);

    assertEquals(List.of(NO_ANSWER), messages());
    assertEquals("s0", name(0));
    assertEquals(List.of(), ran);

    proxyHas(servers(46));
    click(NEXT);
    assertEquals("s45", name(0));
    click(0);
    assertEquals(List.of("go s45"), ran);
  }

  /** Closing cancels the prompt, and a page that comes afterwards must not bring the menu back. */
  @Test
  void aPageThatComesAfterTheMenuWasClosedOpensNothing() {
    proxyHas(servers(46));
    ask();
    network.hold(ListServers.class);
    click(NEXT);
    player.closeInventory();
    assertEquals(List.of("sorry"), ran);
    messages();
    proxyAnswers(servers(46));

    assertFalse(menuIsOpen());
    assertEquals(1, titles.size());
    assertEquals(List.of(), messages());
  }

  /** A row without a title cannot come over the network. It stands for any row that fails. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aRowThatCannotBeReadEndsThePrompt(boolean firstPage) {
    var rows = servers(46);
    rows[firstPage ? 0 : 45] = new Row("broken", null, "", true, 0);
    proxyHas(rows);
    ask();
    if (!firstPage) {
      assertTrue(menuIsOpen());
      click(NEXT);
    }

    assertEnded();
  }

  @Test
  void aTitleThatIsTooLongIsReplacedByTheName() {
    proxyHas(new Row("lobby", "<b>".repeat(10_000) + "Hub", "", true, 0));
    ask();

    assertEquals("lobby", name(0));
  }

  @ParameterizedTest
  @ValueSource(strings = {"go <srv:Where to?>", "go <hop:Where to?>", "go <@where>"})
  void theNameArrivesUnchanged(String line) {
    when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("srv", ScreenType.SERVER, "hop", ScreenType.SERVER));
    preset(PRESET);
    proxyHas(new Row("R&Dev", "", "", true, 0));
    screens.startSession(player, line);
    click(0);

    assertEquals(List.of("go R&Dev"), ran);
  }

  @Test
  void theCancelButtonCancels() {
    proxyHas(LOBBY);
    ask();
    click(CANCEL);

    assertFalse(menuIsOpen());
    assertEquals(List.of("sorry"), ran);
  }

  @Test
  void closingTheMenuCancels() {
    proxyHas(LOBBY);
    ask();
    player.closeInventory();

    assertEquals(List.of("sorry"), ran);
    assertFalse(screens.hasActiveScreen(player));
  }

  @Test
  void aServerNamedLikeTheCancelKeywordCanBePicked() {
    proxyHas(new Row("cancel", "", "", true, 0));
    ask();
    click(0);

    assertEquals(List.of("go cancel"), ran);
  }

  @Test
  void withoutTheProxyPartThePromptEndsAndThePlayerIsTold() {
    network.standing(player, Network.Standing.ABSENT);
    ask();

    assertEnded(NO_PROXY);
  }

  @Test
  void aPlayerWhoIsStillJoiningWaitsForTheProxy() {
    network.standing(player, Network.Standing.JOINING);
    ask();
    assertFalse(menuIsOpen());
    assertTrue(screens.hasActiveScreen(player));

    network.link(player, "survival");
    proxyAnswers(LOBBY, SURVIVAL);
    assertEquals(List.of("You are here", "12 online"), lore(1));
  }

  @Test
  void noAnswerInTimeEndsThePromptAndThePlayerIsTold() {
    ask();
    assertEquals(Network.REPLY, network.waiting.getFirst().limit);
    network.waiting.getFirst().silence();

    assertEnded(NO_ANSWER);
  }

  @Test
  void aListWithoutServersCountsAsNoAnswer() {
    proxyHas();
    ask();

    assertEnded(NO_ANSWER);
  }

  @Test
  void aPromptCancelledWhileItWaitsStaysClosedWhenTheAnswerComes() {
    ask();
    screens.cancelAll(player);
    assertEquals(List.of("sorry"), ran);

    messages();
    proxyAnswers(LOBBY);
    assertFalse(menuIsOpen());
    assertEquals(List.of(), titles);
    assertEquals(List.of("sorry"), ran);
  }

  /** Disabling the plugin and quitting discard a prompt without closing its screen. */
  @ParameterizedTest
  @ValueSource(strings = {"", " -t:Travel"})
  void aDiscardedPromptStopsWaiting(String title) {
    screens.startSession(player, "go <srv:Where to?" + title + ">");
    performTicks(100);
    screens.discardState(player.getUniqueId());
    proxyAnswers(LOBBY);

    assertFalse(menuIsOpen());
    assertEquals(List.of(), titles);
  }

  @Test
  void silenceAfterThePromptWasCancelledSaysNothing() {
    ask();
    screens.cancelAll(player);
    messages();
    network.waiting.getFirst().silence();

    assertEquals(List.of(), messages());
  }

  @Test
  void aLateAnswerDoesNotReachTheNextPrompt() {
    ask();
    screens.cancelAll(player);
    screens.startSession(player, "go <srv:Again?>");
    proxyAnswers(LOBBY);
    assertFalse(menuIsOpen());

    proxyAnswers(SURVIVAL);
    assertEquals(List.of("survival"), listed());
    assertEquals("Again?", plain(titles.getLast()));
  }

  @Test
  void aPromptWithATitleEndsToo() {
    network.standing(player, Network.Standing.ABSENT);
    screens.startSession(player, "go <srv:Where to? -t:Travel> <!!sorry>");
    performTicks(100);

    assertEnded(NO_PROXY);
  }

  @Test
  void aTimeoutWhileItWaitsEndsThePrompt() {
    screens.startSession(player, "go <srv:Where to? -timeout:2> <!!sorry>");
    performTicks(45);
    assertEquals(List.of("sorry"), ran);

    proxyAnswers(LOBBY);
    assertFalse(menuIsOpen());
  }

  /** The title is shown for a while before the menu, so the screen sits inside another one. */
  @Test
  void aPromptWithATitleStopsWaitingToo() {
    screens.startSession(player, "go <srv:Where to? -t:Travel> <!!sorry>");
    assertEquals(0, network.waiting.size());
    performTicks(100);
    assertEquals(1, network.waiting.size());
    screens.cancelAll(player);
    messages();
    proxyAnswers(LOBBY);

    assertFalse(menuIsOpen());
    assertEquals(List.of("sorry"), ran);
  }

  @Test
  void anOpenThatAnotherPluginCancelsEndsThePrompt() {
    var canceller =
        new Listener() {
          @EventHandler
          public void onOpen(InventoryOpenEvent event) {
            event.setCancelled(true);
          }
        };
    server.getPluginManager().registerEvents(canceller, plugin);
    try {
      proxyHas(LOBBY);
      ask();
    } finally {
      HandlerList.unregisterAll(canceller);
    }

    assertFalse(menuIsOpen());
    assertFalse(screens.hasActiveScreen(player));
    assertEquals(List.of("sorry"), ran);
  }

  @Test
  void withoutThePermissionATypedTagListsThisServerOnly() {
    player = createPlayer("Bob");
    network.link(player, "s50");
    proxyHas(servers(100));
    ask();

    assertEquals(List.of("s50"), listed());
    click(NEXT);
    assertEquals(List.of("s50"), listed());
    click(0);
    assertEquals(List.of("go s50"), ran);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPresetAndALineFromTheConsoleNeedNoPermission(boolean fromPreset) {
    player = createPlayer("Bob");
    network.link(player, "survival");
    proxyHas(LOBBY, SURVIVAL);
    if (fromPreset) {
      preset(PRESET);
      screens.startSession(player, "go <@where>");
    } else {
      screens.startDelegatedSession(player, "go <srv:Where?>", DispatchMode.CONSOLE, null);
    }

    assertEquals(List.of("lobby", "survival"), listed());
  }

  @Test
  void aPresetOpensTheSameMenuWithItsOwnButtons() {
    preset(
        """
        {"type": "server_ui", "id": "where", "prompt_text": "Pick one",
         "cancel_button": {"show": false, "slot": 4, "button_text": "", "button_icon": "STONE",
                           "button_hover_text": "", "custom_model_data": 0},
         "next_button": {"show": true, "slot": 8, "button_text": "&aOnward",
                         "button_icon": "ARROW", "button_hover_text": "One{br}Two",
                         "custom_model_data": 0}}
        """);
    proxyHas(servers(46));
    screens.startSession(player, "go <@where>");

    assertEquals("Pick one", plain(titles.getLast()));
    assertNull(item(CANCEL));
    assertNull(item(NEXT));
    assertEquals("Previous", name(PREVIOUS));
    assertEquals(Material.ARROW, item(53).getType());
    assertEquals("Onward", name(53));
    assertEquals(List.of("One", "Two"), lore(53));

    click(53);
    click(0);
    assertEquals(List.of("go s45"), ran);
  }

  @Test
  void aButtonOfThePresetKeepsItsSlotAndTheConsoleSaysWhichOneIsMissing() {
    var log = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(log);
    preset(
        """
        {"type": "server_ui", "id": "where", "prompt_text": "Pick one",
         "previous_button": {"show": true, "slot": 6, "button_text": "Back",
                             "button_icon": "ARROW", "button_hover_text": "",
                             "custom_model_data": 0}}
        """);
    proxyHas(LOBBY);
    screens.startSession(player, "go <@where>");

    assertNotNull(item(NEXT));
    assertEquals("Back", name(NEXT));
    verify(log).warn(contains("next_column uses slot 6 already taken by previous_button"));
  }

  @Test
  void thePageIsWrittenBelowTheButtonsThatTurnIt() {
    var log = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(log);
    when(promptConfig.pageLine()).thenReturn("%page% of %pages%");
    preset(
        """
        {"type": "server_ui", "id": "where", "prompt_text": "Pick one",
         "previous_button": {"show": true, "slot": 6, "button_text": "Back",
                             "button_icon": "ARROW", "button_hover_text": "Turn back",
                             "custom_model_data": 0}}
        """);
    proxyHas(servers(46));
    screens.startSession(player, "go <@where>");
    assertEquals(List.of("Turn back", "1 of 2"), lore(NEXT));

    click(NEXT);
    assertEquals(List.of("Turn back", "2 of 2"), lore(NEXT));
    assertEquals("s45", name(0));
    verify(log, times(1)).warn(contains("give the control buttons different slots"));
  }

  @Test
  void placeholdersWorkInTheSettingsButNotInWhatTheProxySends() {
    var papi = mockPlaceholders();
    when(papi.expand(any(), anyString()))
        .thenAnswer(call -> call.<String>getArgument(1).replace("%x%", "expanded"));
    when(promptConfig.serverUi()).thenReturn(new ServerUiConfig("Compass", "%x%", "", ""));
    proxyHas(new Row("lobby", "%x%", "", true, 0));
    ask();

    assertEquals("%x%", name(0));
    assertEquals(List.of("expanded"), lore(0));
  }
}

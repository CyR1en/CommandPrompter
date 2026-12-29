package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.dispatch.PaperImmediateActionDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PaperPrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.listener.PlayerCommandListener;
import dev.cyr1en.promptpaper.network.TestProxy;
import dev.cyr1en.promptpaper.network.TestProxy.Person;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter.PermissionFilter;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptpaper.screen.playerui.PlayerAnswers;
import dev.cyr1en.promptui.gui.Gui;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.MockedStatic;

/** A pick of a player on another server, from the typed line to the command that runs with it. */
class PlayerPickerInCommandsTest extends MockBukkitTest {
  @TempDir Path folder;
  private final List<String> ranHere = new ArrayList<>();
  private MockedStatic<Bukkit> bukkit;
  private PromptEngine engine;
  private ScreenManager screens;
  private TestProxy proxy;
  private PlayerMock ann;
  private Person bob;

  @BeforeEach
  void setUpPlugin() throws Exception {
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
    // The first menu registers the listener that all menus share, maybe on a server that is gone.
    HandlerList.unregisterAll();
    Gui.closeAllGuis();

    when(i18n.get(anyString(), any(Player.class), any(Placeholder[].class)))
        .thenAnswer(call -> Component.text(call.<String>getArgument(0)));
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("p", ScreenType.PLAYER));
    when(promptConfig.playerUISize()).thenReturn(54);
    when(promptConfig.skullNameFormat()).thenReturn("%s");
    when(promptConfig.emptyMessage()).thenReturn("Nobody");
    when(promptConfig.previousItem()).thenReturn("FEATHER");
    when(promptConfig.previousColumn()).thenReturn(3);
    when(promptConfig.previousText()).thenReturn("Previous");
    when(promptConfig.nextItem()).thenReturn("FEATHER");
    when(promptConfig.nextColumn()).thenReturn(7);
    when(promptConfig.nextText()).thenReturn("Next");
    when(promptConfig.cancelItem()).thenReturn("BARRIER");
    when(promptConfig.cancelColumn()).thenReturn(5);
    when(promptConfig.cancelText()).thenReturn("Cancel");
    when(promptConfig.searchItem()).thenReturn("NAME_TAG");
    when(promptConfig.searchColumn()).thenReturn(9);
    when(promptConfig.searchText()).thenReturn("Search");
    when(config.ignoreMiniMessage()).thenReturn(true);
    when(config.allowedWhileInPrompt()).thenReturn(List.of());
    var heads = new HeadCache(plugin, scheduler);
    heads.registerBuiltInFilters();
    when(plugin.getHeadCache()).thenReturn(heads);

    var registry = new ExecutionRegistry();
    when(plugin.getExecutionRegistry()).thenReturn(registry);
    engine = new PromptEngine(plugin, scheduler, null, registry);
    when(plugin.getEngine()).thenReturn(engine);
    var dispatcher = new PaperPrimaryCommandDispatcher(plugin, scheduler);
    when(plugin.getPrimaryCommandDispatcher()).thenReturn(dispatcher);
    PlayerExecutor executor = (task, onRetired) -> task.run();
    var coordinator =
        new ExecutionCoordinator(
            plugin,
            engine,
            registry,
            dispatcher,
            new PaperImmediateActionDispatcher(plugin, scheduler),
            p -> executor);
    screens =
        new ScreenManager(
            plugin,
            engine,
            new PromptFactory(plugin),
            scheduler,
            null,
            p -> executor,
            null,
            coordinator);
    proxy = new TestProxy(plugin, folder);
    plugin
        .network()
        .on(
            Message.Prompt.class,
            new PlayerCommandListener(plugin, screens, engine)::onProxyPrompt);
    new PlayerAnswers(plugin).listen(plugin.network());
    registerPromptHandlers(screens);
    for (var name : List.of("tell", "note"))
      registerCommand(name, (sender, line) -> ranHere.add(line));

    ann = createPlayer("Ann");
    // Everyone has it by default, but this plugin has no descriptor that says so.
    ann.addAttachment(plugin, "promptpaper.inline.network", true);
    proxy.join(ann);
    bob = proxy.join("Bob", "survival");
    proxy.command("msg");
  }

  @AfterEach
  void closeMenus() {
    Gui.clearRegistry();
    bukkit.close();
  }

  /** The names on the heads of the open menu, in order. */
  private List<String> heads() {
    var menu = ann.getOpenInventory().getTopInventory();
    var names = new ArrayList<String>();
    for (int slot = 0; menu != null && slot < menu.getSize() - 9; slot++) {
      var item = menu.getItem(slot);
      if (item != null && !item.isEmpty()) {
        names.add(
            PlainTextComponentSerializer.plainText().serialize(item.getItemMeta().displayName()));
      }
    }
    return names;
  }

  private void click(String name) {
    server
        .getPluginManager()
        .callEvent(
            new InventoryClickEvent(
                ann.getOpenInventory(),
                InventoryType.SlotType.CONTAINER,
                heads().indexOf(name),
                ClickType.LEFT,
                InventoryAction.PICKUP_ALL));
    performTicks(2);
  }

  @Test
  void aProxyCommandListsTheNetworkAndRunsThereWithThePick() {
    assertTrue(proxy.type(ann, "msg <p:Who?> hi"));
    performOneTick();
    assertEquals(List.of("Ann", "Bob"), heads());

    click("Bob");

    assertEquals(List.of("Ann: msg Bob hi"), proxy.ran);
    assertFalse(engine.hasActiveSession(ann));
  }

  @Test
  void aServerCommandListsThisServerUnlessItsFilterSaysMore() {
    screens.startSession(ann, "tell <p:Who?>", CommandOrigin.SERVER);
    performOneTick();
    assertEquals(List.of("Ann"), heads());
    click("Ann");

    screens.startSession(ann, "tell <p:ns:Who?>", CommandOrigin.SERVER);
    performOneTick();
    assertEquals(List.of("Bob"), heads());
    click("Bob");

    assertEquals(List.of("tell Ann", "tell Bob"), ranHere);
  }

  @Test
  void aClickOnSomeoneWhoIsGoneRunsNothingAndRefreshesTheList() {
    proxy.join("Cy", "survival");
    screens.startSession(ann, "tell <p:ns:Who?>", CommandOrigin.SERVER);
    performOneTick();
    proxy.quit(bob);

    click("Bob");

    assertEquals(List.of(), ranHere);
    assertEquals(List.of("Cy"), heads());
    assertTrue(engine.hasActiveSession(ann));
  }

  /** Al is here, Bob elsewhere, and both hold the permission. */
  @ParameterizedTest
  @CsvSource({
    "SERVER, permgroup.vip;",
    "SERVER, npermgroup.vip;",
    "SERVER, penrmgroup.vip;",
    "SERVER, pnenrnmngroup.vip;",
    "SERVER, npesrmgroup.vip;",
    "SERVER, pesrvsurvival;rmgroup.vip;",
    "SERVER, pesrvhere;rmgroup.vip;",
    "SERVER, permgroup.vinp;",
    "PROXY, permgroup.vip;",
    "PROXY, penrmgroup.vip;",
    "PROXY, pesrmgroup.vip;",
    "PROXY, pesrvsurvival;rmgroup.vip;",
    "PROXY, pesrvhere;rmgroup.vip;",
  })
  void aTypedTagNeverListsWhoHoldsAPermission(CommandOrigin origin, String filter) {
    var al = createPlayer("Al");
    al.addAttachment(plugin, "group.vip", true);
    proxy.join(al);
    proxy
        .server("survival")
        .answer(
            Message.Query.class,
            asked ->
                new Message.QueryResult(
                    asked.question(),
                    true,
                    plugin.getHeadCache().extractFilters(asked.who()).stream()
                            .anyMatch(PermissionFilter.class::isInstance)
                        ? List.of(bob.id)
                        : List.of()));

    if (origin == CommandOrigin.PROXY) {
      assertTrue(proxy.type(ann, "msg <p:" + filter + ":Who?>"));
    } else {
      screens.startSession(ann, "tell <p:" + filter + ":Who?>", origin);
    }
    performTicks(3);

    assertFalse(heads().contains("Al"), () -> heads().toString());
    assertFalse(heads().contains("Bob"), () -> heads().toString());
  }

  @Test
  void aTypedTagListsOtherServersOnlyWithThePermission() {
    ann.addAttachment(plugin, "promptpaper.inline.network", false);

    assertTrue(proxy.type(ann, "msg <p:Who?> hi"));
    performOneTick();
    assertEquals(List.of("Ann"), heads());
    click("Ann");

    screens.startSession(ann, "tell <p:srvsurvival;:Who?>", CommandOrigin.SERVER);
    performTicks(3);
    assertEquals("player_ui.no_permission", ann.nextMessage());
  }

  @Test
  void aRefusedFilterEndsThePromptAndRunsItsCancelCommands() {
    screens.startSession(ann, "tell <p:nw:Who?> <!!note stopped>", CommandOrigin.SERVER);
    performTicks(3);

    assertEquals("player_ui.only_here", ann.nextMessage());
    assertEquals(List.of("note stopped"), ranHere);
    assertFalse(engine.hasActiveSession(ann));
  }

  @Test
  void nothingOpensWhenThePromptEndedBeforeTheServersAnswered() {
    screens.startSession(ann, "tell <p:nlpgvip;:Who?>", CommandOrigin.SERVER);
    performOneTick();
    assertTrue(engine.hasActiveSession(ann));

    screens.cancelAll(ann);
    performTicks(30);

    assertFalse(engine.hasActiveSession(ann));
    assertEquals(List.of(), heads());
  }
}

package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.TitleConfig;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.listener.PlayerCommandListener;
import dev.cyr1en.promptpaper.preset.ActionButtonConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class DialogPromptScreenTest extends MockBukkitTest {

  @Test
  void configFallbacksExpandWithoutReexpandingPresetPresentation() {
    var player = createPlayer();
    var papi = mockPlaceholders();
    when(papi.expand(any(), anyString())).thenAnswer(call -> "expanded " + call.getArgument(1));
    var config =
        DialogConfig.legacy(
            "%cfg_title%", "%cfg_ok%", "%cfg_ok_tip%", "%cfg_cancel%", "%cfg_cancel_tip%");
    // MockBukkit's Paper API lacks native dialog builders. Exercise the text the screen gives them.
    var presentation = new DialogPromptScreen.Presentation(plugin, player, config);

    assertEquals("expanded %cfg_title%", presentation.title(null));
    assertEquals("%preset_title%", presentation.title("%preset_title%"));
    assertEquals(
        new DialogPromptScreen.ButtonText("expanded %cfg_ok%", "expanded %cfg_ok_tip%"),
        presentation.confirm(null));
    assertEquals(
        new DialogPromptScreen.ButtonText("expanded %cfg_ok%", "expanded %cfg_ok_tip%"),
        presentation.confirm(mock(ActionButtonConfig.class)));
    assertEquals(
        new DialogPromptScreen.ButtonText("expanded %cfg_cancel%", "expanded %cfg_cancel_tip%"),
        presentation.cancel(null));
    assertEquals(
        new DialogPromptScreen.ButtonText("%preset_ok%", "expanded %cfg_ok_tip%"),
        presentation.confirm(new ActionButtonConfig("%preset_ok%", "", "%raw_return%")));
    assertEquals(
        new DialogPromptScreen.ButtonText("%preset_cancel%", "%preset_cancel_tip%"),
        presentation.cancel(
            new ActionButtonConfig("%preset_cancel%", "%preset_cancel_tip%", null)));
    assertEquals(
        new DialogPromptScreen.ButtonText("expanded %cfg_cancel%", "expanded %cfg_cancel_tip%"),
        presentation.exit(null));
    assertEquals(
        new DialogPromptScreen.ButtonText("%preset_exit%", null),
        presentation.exit(new ActionButtonConfig("%preset_exit%", null, null)));
    verify(papi, never()).expand(player, "%preset_title%");
    verify(papi, never()).expand(player, "%preset_ok%");
    verify(papi, never()).expand(player, "%preset_cancel%");
    verify(papi, never()).expand(player, "%preset_cancel_tip%");
    verify(papi, never()).expand(player, "%preset_exit%");
    verify(papi, never()).expand(player, "%raw_return%");
  }

  private static DialogConfig dialogConfig(boolean closeInventoryOnOpen) {
    return new DialogConfig(
        "Prompt",
        new DialogConfig.ConfirmButton("<green>Confirm</green>", "Confirm this action"),
        new DialogConfig.CancelButton("<red>Cancel</red>", "Cancel this action"),
        DialogConfig.TextDefaults.DEFAULTS,
        DialogConfig.ChoiceDefaults.DEFAULTS,
        DialogConfig.NumberDefaults.DEFAULTS,
        DialogConfig.TabDefaults.DEFAULTS,
        closeInventoryOnOpen);
  }

  private record DialogHarness(
      PromptEngine engine,
      ScreenManager screenManager,
      AtomicInteger shows,
      AtomicInteger closes) {}

  private DialogHarness dialogHarness(
      boolean closeInventoryOnOpen, DialogPromptScreen.DialogDisplay display) {
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("d", ScreenType.DIALOG));
    when(promptConfig.dialogConfig()).thenReturn(dialogConfig(closeInventoryOnOpen));
    var engine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    var shows = new AtomicInteger();
    var closes = new AtomicInteger();
    DialogPromptScreen.DialogDisplay effectiveDisplay =
        display != null
            ? display
            : new DialogPromptScreen.DialogDisplay() {
              @Override
              public void show(Player p, Runnable showNative) {
                shows.incrementAndGet();
              }

              @Override
              public void close(Player p) {
                closes.incrementAndGet();
              }
            };
    var screenManager =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            (p, tag, ctx) ->
                new DialogPromptScreen(plugin, p, tag, promptConfig, ctx, effectiveDisplay));
    registerPromptHandlers(screenManager);
    return new DialogHarness(engine, screenManager, shows, closes);
  }

  @Test
  void dialogWithoutOpenContainerShowsSynchronously() {
    var player = createPlayer();
    var harness = dialogHarness(true, null);

    harness.screenManager().startSession(player, "say <d:Enter text>");

    assertEquals(1, harness.shows().get(), "shows immediately when no menu is open");
    assertTrue(harness.engine().hasActiveSession(player));
    assertTrue(harness.screenManager().hasActiveScreen(player));
  }

  @Test
  void dialogClosesOpenContainerBeforeShowingOnNextTick() {
    var player = createPlayer();
    var events = new ArrayList<String>();
    var other = MockBukkit.createMockPlugin();
    server
        .getPluginManager()
        .registerEvent(
            InventoryCloseEvent.class,
            new Listener() {},
            EventPriority.MONITOR,
            (l, e) -> events.add("inv-close"),
            other);
    var harness =
        dialogHarness(
            true,
            new DialogPromptScreen.DialogDisplay() {
              @Override
              public void show(Player p, Runnable showNative) {
                events.add("dialog-show");
              }

              @Override
              public void close(Player p) {
                events.add("dialog-close");
              }
            });

    var menu = server.createInventory(null, 27);
    player.openInventory(menu);
    assertEquals(InventoryType.CHEST, player.getOpenInventory().getTopInventory().getType());

    harness.screenManager().startSession(player, "say <d:Enter text>");

    assertTrue(events.isEmpty(), "must defer closing menu and showing dialog off click tick");
    assertTrue(harness.engine().hasActiveSession(player));

    performOneTick();

    assertEquals(List.of("inv-close", "dialog-show"), events);
    assertNotEquals(menu, player.getOpenInventory().getTopInventory());
    assertTrue(
        harness.engine().hasActiveSession(player),
        "closing the previous menu before showing must not cancel the dialog");
  }

  @Test
  void externalCloseQueuedBeforeDialogOpenStillLeavesDialogActive() {
    var player = createPlayer();
    var events = new ArrayList<String>();
    var harness =
        dialogHarness(
            true,
            new DialogPromptScreen.DialogDisplay() {
              @Override
              public void show(Player p, Runnable showNative) {
                events.add("dialog-show");
              }

              @Override
              public void close(Player p) {
                events.add("dialog-close");
              }
            });

    var menu = server.createInventory(null, 27);
    player.openInventory(menu);

    // Mirrors DeluxeMenus [close] queued on the next tick right before [player] runs the command.
    player
        .getScheduler()
        .runDelayed(
            plugin,
            task -> {
              events.add("menu-close");
              player.closeInventory();
            },
            null,
            1L);
    harness.screenManager().startSession(player, "say <d:Enter text>");

    assertTrue(events.isEmpty(), "both close and dialog open run on the next tick");
    performTicks(2);

    assertEquals(List.of("menu-close", "dialog-show"), events);
    assertTrue(harness.engine().hasActiveSession(player));
    assertTrue(harness.screenManager().hasActiveScreen(player));
  }

  @Test
  void closeInventoryOnOpenFalseKeepsPreviousMenuOpenBehindDialog() {
    var player = createPlayer();
    var harness = dialogHarness(false, null);
    var menu = server.createInventory(null, 27);
    player.openInventory(menu);

    harness.screenManager().startSession(player, "say <d:Enter text>");

    assertEquals(1, harness.shows().get());
    assertEquals(menu, player.getOpenInventory().getTopInventory());
    assertTrue(harness.engine().hasActiveSession(player));
  }

  @Test
  void cancellingDuringPendingOpenDoesNotCloseMenuOrShowDialog() {
    var player = createPlayer();
    var harness = dialogHarness(true, null);
    var menu = server.createInventory(null, 27);
    player.openInventory(menu);

    harness.screenManager().startSession(player, "say <d:Enter text>");
    harness.screenManager().cancelAll(player);
    performTicks(2);

    assertEquals(0, harness.shows().get());
    assertEquals(0, harness.closes().get(), "client dialog was never shown");
    assertEquals(menu, player.getOpenInventory().getTopInventory());
    assertFalse(harness.engine().hasActiveSession(player));
  }

  @Test
  void deferredOpenFailureTearsDownSessionCleanly() {
    var player = createPlayer();
    var harness =
        dialogHarness(
            true,
            (p, showNative) -> {
              throw new RuntimeException("boom");
            });
    player.openInventory(server.createInventory(null, 27));

    harness.screenManager().startSession(player, "say <d:Enter text>");
    performTicks(3);

    assertFalse(harness.engine().hasActiveSession(player));
    assertFalse(harness.screenManager().hasActiveScreen(player));
  }

  @Test
  void externalListenerCancellingDuringPreOpenInventoryClosePreventsShowingDialog() {
    var player = createPlayer();
    var harness = dialogHarness(true, null);
    var other = MockBukkit.createMockPlugin();
    server
        .getPluginManager()
        .registerEvent(
            InventoryCloseEvent.class,
            new Listener() {},
            EventPriority.NORMAL,
            (l, e) -> harness.screenManager().cancelAll(player),
            other);
    player.openInventory(server.createInventory(null, 27));

    harness.screenManager().startSession(player, "say <d:Enter text>");
    performTicks(2);

    assertEquals(0, harness.shows().get());
    assertFalse(harness.engine().hasActiveSession(player));
  }

  @Test
  void inventoryCloseWhileDialogIsShownCancelsSessionAndUnlocksCommands() {
    var player = createPlayer();
    var harness = dialogHarness(true, null);
    var cmdListener = new PlayerCommandListener(plugin, harness.screenManager(), harness.engine());
    when(config.allowedWhileInPrompt()).thenReturn(List.of());

    harness.screenManager().startSession(player, "say <d:Enter text>");
    assertEquals(1, harness.shows().get());

    // While the dialog is open, unrelated commands are blocked.
    var blocked = new PlayerCommandPreprocessEvent(player, "/spawn");
    cmdListener.onPlayerCommand(blocked);
    assertTrue(blocked.isCancelled());

    // Another plugin calls closeInventory() while the dialog is open. Paper always fires
    // InventoryCloseEvent (even for CRAFTING) before sending ClientboundContainerClosePacket.
    server
        .getPluginManager()
        .callEvent(
            new InventoryCloseEvent(player.getOpenInventory(), InventoryCloseEvent.Reason.PLUGIN));
    performTicks(2);

    assertFalse(harness.engine().hasActiveSession(player));
    assertFalse(harness.screenManager().hasActiveScreen(player));
    assertEquals(1, harness.closes().get());

    // Commands work again immediately without relogging.
    var allowed = new PlayerCommandPreprocessEvent(player, "/spawn");
    cmdListener.onPlayerCommand(allowed);
    assertFalse(allowed.isCancelled());
  }

  @Test
  void closingUnderlyingChestWhileDialogIsShownWithCloseOnOpenFalseCancelsSession() {
    var player = createPlayer();
    var harness = dialogHarness(false, null);
    player.openInventory(server.createInventory(null, 27));

    harness.screenManager().startSession(player, "say <d:Enter text>");
    assertEquals(1, harness.shows().get());
    assertTrue(harness.engine().hasActiveSession(player));

    player.closeInventory();
    performTicks(2);

    assertFalse(harness.engine().hasActiveSession(player));
    assertFalse(harness.screenManager().hasActiveScreen(player));
    assertEquals(1, harness.closes().get());
  }

  @Test
  void uncancelledInventoryOpenDismissesShownDialogButCancelledOpenDoesNot() {
    var player = createPlayer();
    var harness = dialogHarness(true, null);
    harness.screenManager().startSession(player, "say <d:Enter text>");
    assertTrue(harness.engine().hasActiveSession(player));

    var cancelledOpen = new InventoryOpenEvent(player.getOpenInventory());
    cancelledOpen.setCancelled(true);
    server.getPluginManager().callEvent(cancelledOpen);
    performTicks(2);
    assertTrue(harness.engine().hasActiveSession(player), "cancelled open must keep dialog open");

    player.openInventory(server.createInventory(null, 27));
    performTicks(2);
    assertFalse(harness.engine().hasActiveSession(player));
    assertFalse(harness.screenManager().hasActiveScreen(player));
  }

  @Test
  void deathAndWorldChangeDismissShownDialog() {
    var first = createPlayer("First");
    var second = createPlayer("Second");
    var harness = dialogHarness(true, null);

    harness.screenManager().startSession(first, "say <d:One>");
    harness.screenManager().startSession(second, "say <d:Two>");

    var death = mock(PlayerDeathEvent.class);
    when(death.getPlayer()).thenReturn(first);
    when(death.getHandlers()).thenReturn(PlayerDeathEvent.getHandlerList());
    server.getPluginManager().callEvent(death);
    performTicks(2);

    assertFalse(harness.engine().hasActiveSession(first));
    assertTrue(harness.engine().hasActiveSession(second));

    server
        .getPluginManager()
        .callEvent(new PlayerChangedWorldEvent(second, server.addSimpleWorld("other")));
    performTicks(2);

    assertFalse(harness.engine().hasActiveSession(second));
  }

  @Test
  void deathDuringPendingDialogOpenCancelsSessionAndNeverShowsDialog() {
    var player = createPlayer();
    var harness = dialogHarness(true, null);
    var menu = server.createInventory(null, 27);
    player.openInventory(menu);

    harness.screenManager().startSession(player, "say <d:Enter text>");
    assertEquals(0, harness.shows().get());
    assertTrue(harness.engine().hasActiveSession(player));

    var death = mock(PlayerDeathEvent.class);
    when(death.getPlayer()).thenReturn(player);
    when(death.getHandlers()).thenReturn(PlayerDeathEvent.getHandlerList());
    server.getPluginManager().callEvent(death);
    performTicks(3);

    assertFalse(harness.engine().hasActiveSession(player));
    assertFalse(harness.screenManager().hasActiveScreen(player));
    assertEquals(0, harness.shows().get(), "dialog must not open after the player died");
    assertEquals(0, harness.closes().get(), "client dialog was never shown");
    assertEquals(menu, player.getOpenInventory().getTopInventory());
  }

  @Test
  void titleWrappedDialogIgnoresInventoryCloseDuringTitleAndDismissesOnceShown() {
    var player = createPlayer();
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("d", ScreenType.DIALOG));
    when(promptConfig.dialogConfig()).thenReturn(dialogConfig(true));
    var engine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    var shows = new AtomicInteger();
    var screenManager =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            (p, tag, ctx) -> {
              var dialog =
                  new DialogPromptScreen(
                      plugin,
                      p,
                      tag,
                      promptConfig,
                      ctx,
                      new DialogPromptScreen.DialogDisplay() {
                        @Override
                        public void show(Player target, Runnable showNative) {
                          shows.incrementAndGet();
                        }

                        @Override
                        public void close(Player target) {}
                      });
              return new TitleWrapperScreen(
                  dialog, new TitleConfig("Welcome", "", 5), p, scheduler, plugin);
            });
    registerPromptHandlers(screenManager);

    screenManager.startSession(player, "say <d:Enter text>");
    assertEquals(0, shows.get());

    // Closing an inventory while the title is still showing must not dismiss the not-yet-shown
    // dialog.
    server
        .getPluginManager()
        .callEvent(
            new InventoryCloseEvent(player.getOpenInventory(), InventoryCloseEvent.Reason.PLUGIN));
    performTicks(2);
    assertTrue(engine.hasActiveSession(player));
    assertEquals(0, shows.get());

    // Once the title finishes and the dialog is shown, closing an inventory dismisses it.
    performTicks(5);
    assertEquals(1, shows.get());
    server
        .getPluginManager()
        .callEvent(
            new InventoryCloseEvent(player.getOpenInventory(), InventoryCloseEvent.Reason.PLUGIN));
    performTicks(2);
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void openingAndClosingDialogRegistersNoListener() {
    var player = createPlayer();
    var harness = dialogHarness(true, null);
    int before = registeredHandlers();

    player.openInventory(server.createInventory(null, 27));
    harness.screenManager().startSession(player, "say <d:Enter text>");
    performTicks(2);
    assertEquals(before, registeredHandlers(), "while open");

    harness.screenManager().cancelAll(player);
    performTicks(2);
    assertEquals(before, registeredHandlers(), "after close");
  }
}

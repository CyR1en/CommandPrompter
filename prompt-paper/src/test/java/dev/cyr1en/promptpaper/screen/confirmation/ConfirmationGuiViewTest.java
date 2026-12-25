package dev.cyr1en.promptpaper.screen.confirmation;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptui.ScreenResult;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ConfirmationGuiViewTest extends MockBukkitTest {

  private Player player;
  private ConfirmationGuiView view;
  private AtomicReference<ConfirmationOutcome> outcomeRef;
  private AtomicInteger outcomeCount;
  private PromptEngine engine;
  private ScreenManager screenManager;
  private ConfirmationPromptScreen managedScreen;
  private int handlers;

  @BeforeEach
  void setUpConfirmationGui() {
    player = createPlayer("ConfirmUser");
    outcomeRef = new AtomicReference<>();
    outcomeCount = new AtomicInteger();

    var config =
        ConfirmationGuiConfig.createDefault(
            Component.text("Confirm Action"), Component.text("Are you sure?"));
    view = new ConfirmationGuiView(plugin, player, config);
    org.mockito.Mockito.when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("", ScreenType.CHAT, "c", ScreenType.CONFIRMATION));
    engine = new PromptEngine(plugin, scheduler);
    screenManager =
        new ScreenManager(plugin, engine, null, scheduler, (p, tag, context) -> managedScreen);
    registerPromptHandlers(screenManager);
    handlers = registeredHandlers();
  }

  /** Opens the view as the player's active prompt, as a command with a confirmation tag does. */
  private ConfirmationPromptScreen openAsPrompt() {
    managedScreen = new ConfirmationPromptScreen(view);
    screenManager.startSession(player, "say <c:Proceed?>");
    server.getScheduler().performOneTick();
    assertTrue(view.isOpen());
    return managedScreen;
  }

  @Test
  void layoutSlotsAndMaterials() {
    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    var inventory = view.getInventory();
    assertNotNull(inventory);
    assertEquals(27, inventory.getSize());

    // Slot 11: Confirm
    var confirmItem = inventory.getItem(11);
    assertNotNull(confirmItem);
    assertEquals(Material.LIME_STAINED_GLASS_PANE, confirmItem.getType());

    // Slot 13: Info
    var infoItem = inventory.getItem(13);
    assertNotNull(infoItem);
    assertEquals(Material.PAPER, infoItem.getType());

    // Slot 15: Decline
    var declineItem = inventory.getItem(15);
    assertNotNull(declineItem);
    assertEquals(Material.RED_STAINED_GLASS_PANE, declineItem.getType());

    // Filler slots
    for (int i = 0; i < 27; i++) {
      if (i == 11 || i == 13 || i == 15) continue;
      var filler = inventory.getItem(i);
      assertNotNull(filler, "Slot " + i + " should have a filler item");
      assertEquals(Material.GRAY_STAINED_GLASS_PANE, filler.getType());
    }

    assertTrue(view.isOpen());
    assertEquals(handlers, registeredHandlers());
  }

  @Test
  void confirmClickEmitsConfirmedAndCleansUp() {
    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    var invView = player.getOpenInventory();
    var clickEvent =
        new InventoryClickEvent(
            invView, InventoryType.SlotType.CONTAINER, 11, ClickType.LEFT, InventoryAction.NOTHING);

    server.getPluginManager().callEvent(clickEvent);

    assertTrue(clickEvent.isCancelled());
    assertEquals(Event.Result.DENY, clickEvent.getResult());
    server.getScheduler().performOneTick();
    assertEquals(1, outcomeCount.get());
    assertInstanceOf(ConfirmationOutcome.Confirmed.class, outcomeRef.get());
    assertFalse(view.isOpen());
    assertEquals(handlers, registeredHandlers());
  }

  @Test
  void declineClickEmitsDeclinedAndCleansUp() {
    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    var invView = player.getOpenInventory();
    var clickEvent =
        new InventoryClickEvent(
            invView, InventoryType.SlotType.CONTAINER, 15, ClickType.LEFT, InventoryAction.NOTHING);

    server.getPluginManager().callEvent(clickEvent);

    assertTrue(clickEvent.isCancelled());
    assertEquals(Event.Result.DENY, clickEvent.getResult());
    server.getScheduler().performOneTick();
    assertEquals(1, outcomeCount.get());
    assertInstanceOf(ConfirmationOutcome.Declined.class, outcomeRef.get());
    assertFalse(view.isOpen());
    assertEquals(handlers, registeredHandlers());
  }

  @Test
  void infoSlotClickIsCancelledWithoutEmittingOutcome() {
    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    var invView = player.getOpenInventory();
    var clickEvent =
        new InventoryClickEvent(
            invView, InventoryType.SlotType.CONTAINER, 13, ClickType.LEFT, InventoryAction.NOTHING);

    server.getPluginManager().callEvent(clickEvent);

    assertTrue(clickEvent.isCancelled());
    assertEquals(0, outcomeCount.get());
    assertTrue(view.isOpen());
    assertEquals(handlers, registeredHandlers());
  }

  @Test
  void playerEscCloseEmitsDeclinedExactlyOnce() {
    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    var invView = player.getOpenInventory();
    var closeEvent = new InventoryCloseEvent(invView, InventoryCloseEvent.Reason.PLAYER);

    server.getPluginManager().callEvent(closeEvent);

    assertEquals(1, outcomeCount.get());
    assertInstanceOf(ConfirmationOutcome.Declined.class, outcomeRef.get());
    assertFalse(view.isOpen());
    assertEquals(handlers, registeredHandlers());

    // Repeated close event should be ignored
    server.getPluginManager().callEvent(closeEvent);
    assertEquals(1, outcomeCount.get());
  }

  @Test
  void programmaticCloseEmitsNothing() {
    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    view.close();

    assertFalse(view.isOpen());
    assertEquals(0, outcomeCount.get());

    // The inventory stays guarded until the close on the next tick
    var invView = player.getOpenInventory();
    var clickEvent =
        new InventoryClickEvent(
            invView, InventoryType.SlotType.CONTAINER, 11, ClickType.LEFT, InventoryAction.NOTHING);
    server.getPluginManager().callEvent(clickEvent);
    assertTrue(clickEvent.isCancelled());

    // Closing the inventory on Bukkit side emits nothing
    var closeEvent = new InventoryCloseEvent(invView);
    server.getPluginManager().callEvent(closeEvent);
    server.getScheduler().performOneTick();
    assertEquals(0, outcomeCount.get());
    assertEquals(handlers, registeredHandlers());
  }

  @Test
  void deferredCloseLeavesAnInventoryOpenedAfterCloseWasRequested() {
    view.open(outcome -> fail("Programmatic close must not emit an outcome"));
    view.close();
    var replacement = Bukkit.createInventory(null, 9);
    player.openInventory(replacement);

    server.getScheduler().performOneTick();

    assertSame(replacement, player.getOpenInventory().getTopInventory());
    assertEquals(handlers, registeredHandlers());
  }

  @Test
  void terminalClickKeepsProtectionUntilCloseAndThenOpensNextInventory() {
    var replacement = Bukkit.createInventory(null, 9);
    view.open(
        outcome -> {
          assertNotEquals(view.getInventory(), player.getOpenInventory().getTopInventory());
          assertEquals(handlers, registeredHandlers());
          outcomeCount.incrementAndGet();
          player.openInventory(replacement);
        });
    server.getScheduler().performOneTick();

    var invView = player.getOpenInventory();
    var click1 =
        new InventoryClickEvent(
            invView, InventoryType.SlotType.CONTAINER, 11, ClickType.LEFT, InventoryAction.NOTHING);
    var click2 =
        new InventoryClickEvent(
            invView, InventoryType.SlotType.CONTAINER, 11, ClickType.LEFT, InventoryAction.NOTHING);

    server.getPluginManager().callEvent(click1);
    server.getPluginManager().callEvent(click2);

    assertTrue(click2.isCancelled());
    assertEquals(0, outcomeCount.get());
    server.getScheduler().performOneTick();
    assertEquals(1, outcomeCount.get());
    assertSame(replacement, player.getOpenInventory().getTopInventory());
  }

  @Test
  void allInventoryInteractionsCancelled() {
    view.open(outcome -> {});
    server.getScheduler().performOneTick();

    var invView = player.getOpenInventory();

    // 1. Shift click in top inventory
    var shiftClickTop =
        new InventoryClickEvent(
            invView,
            InventoryType.SlotType.CONTAINER,
            0,
            ClickType.SHIFT_LEFT,
            InventoryAction.MOVE_TO_OTHER_INVENTORY);
    server.getPluginManager().callEvent(shiftClickTop);
    assertTrue(shiftClickTop.isCancelled());
    assertEquals(Event.Result.DENY, shiftClickTop.getResult());

    // 2. Click in bottom inventory (player inventory slot index 27+)
    var clickBottom =
        new InventoryClickEvent(
            invView,
            InventoryType.SlotType.QUICKBAR,
            27,
            ClickType.LEFT,
            InventoryAction.PICKUP_ALL);
    server.getPluginManager().callEvent(clickBottom);
    assertTrue(clickBottom.isCancelled());
    assertEquals(Event.Result.DENY, clickBottom.getResult());

    // 3. Number key swap
    var numberKey =
        new InventoryClickEvent(
            invView,
            InventoryType.SlotType.CONTAINER,
            11,
            ClickType.NUMBER_KEY,
            InventoryAction.HOTBAR_SWAP);
    server.getPluginManager().callEvent(numberKey);
    assertTrue(numberKey.isCancelled());
    assertEquals(Event.Result.DENY, numberKey.getResult());

    // 4. Offhand swap (F key)
    var offhandSwap =
        new InventoryClickEvent(
            invView,
            InventoryType.SlotType.CONTAINER,
            11,
            ClickType.SWAP_OFFHAND,
            InventoryAction.HOTBAR_SWAP);
    server.getPluginManager().callEvent(offhandSwap);
    assertTrue(offhandSwap.isCancelled());
    assertEquals(Event.Result.DENY, offhandSwap.getResult());

    // 5. Drag event
    var dragEvent =
        new InventoryDragEvent(
            invView,
            new ItemStack(Material.DIRT),
            new ItemStack(Material.DIRT),
            false,
            Map.of(0, new ItemStack(Material.DIRT)));
    server.getPluginManager().callEvent(dragEvent);
    assertTrue(dragEvent.isCancelled());
    assertEquals(Event.Result.DENY, dragEvent.getResult());
  }

  @Test
  void playerQuitClosesTheViewAndEndsTheSessionWithoutAnOutcome() {
    var screen = openAsPrompt();

    var quitEvent = new PlayerQuitEvent(player, (Component) null);
    server.getPluginManager().callEvent(quitEvent);

    assertFalse(view.isOpen());
    assertFalse(engine.hasActiveSession(player));
    server.getScheduler().performOneTick();
    assertNotEquals(view.getInventory(), player.getOpenInventory().getTopInventory());
    assertTrue(screen.lastOutcome().isEmpty(), "a quit is no answer");
    assertEquals(handlers, registeredHandlers());
  }

  @Test
  void quitBeforeTheDeferredCloseDropsTheClickedAnswer() {
    var screen = openAsPrompt();
    server
        .getPluginManager()
        .callEvent(
            new InventoryClickEvent(
                player.getOpenInventory(),
                InventoryType.SlotType.CONTAINER,
                11,
                ClickType.LEFT,
                InventoryAction.NOTHING));

    server.getPluginManager().callEvent(new PlayerQuitEvent(player, (Component) null));
    server.getScheduler().performOneTick();

    assertFalse(engine.hasActiveSession(player));
    assertTrue(screen.lastOutcome().isEmpty(), "the session ended before the answer arrived");
  }

  @Test
  void disconnectCloseBeforeQuitCancelsInsteadOfDeclining() {
    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    // Paper closes the container with DISCONNECT before it fires PlayerQuitEvent.
    server
        .getPluginManager()
        .callEvent(
            new InventoryCloseEvent(
                player.getOpenInventory(), InventoryCloseEvent.Reason.DISCONNECT));
    server.getPluginManager().callEvent(new PlayerQuitEvent(player, (Component) null));

    assertEquals(1, outcomeCount.get());
    var cancelled = assertInstanceOf(ConfirmationOutcome.Cancelled.class, outcomeRef.get());
    assertEquals(CancelReason.MANUAL, cancelled.reason());
    assertFalse(view.isOpen());
    assertEquals(handlers, registeredHandlers());
  }

  @Test
  void serverInitiatedCloseIsNeverAnAnswer() {
    for (var reason : InventoryCloseEvent.Reason.values()) {
      var outcome = ConfirmationGuiView.closeOutcome(reason);
      if (reason == InventoryCloseEvent.Reason.PLAYER) {
        assertInstanceOf(ConfirmationOutcome.Declined.class, outcome);
      } else {
        assertInstanceOf(ConfirmationOutcome.Cancelled.class, outcome, reason.name());
      }
    }
  }

  @Test
  void valueModeDoesNotSubmitDeclineValueWhenTheServerClosesTheGui() {
    var screen = new ConfirmationPromptScreen(List.of(view), "true", "false", false, null, true);
    var result = new AtomicReference<ScreenResult>();
    screen.onResult(result::set);
    screen.open();
    server.getScheduler().performOneTick();

    server
        .getPluginManager()
        .callEvent(
            new InventoryCloseEvent(player.getOpenInventory(), InventoryCloseEvent.Reason.DEATH));

    assertTrue(result.get().cancelled(), "a forced close must not answer \"false\"");
  }

  @Test
  void cancelledInventoryOpenFallsBackToTheNextView() {
    var blocker =
        new org.bukkit.event.Listener() {
          @org.bukkit.event.EventHandler
          public void onOpen(org.bukkit.event.inventory.InventoryOpenEvent event) {
            event.setCancelled(true);
          }
        };
    server.getPluginManager().registerEvents(blocker, plugin);
    var fallbackOpened = new AtomicInteger();
    var fallback =
        new ConfirmationView() {
          private boolean open;

          @Override
          public void open(java.util.function.Consumer<ConfirmationOutcome> callback) {
            open = true;
            fallbackOpened.incrementAndGet();
          }

          @Override
          public void close() {
            open = false;
          }

          @Override
          public boolean isOpen() {
            return open;
          }

          @Override
          public void onOpenFailure(java.util.function.Consumer<Throwable> failureCallback) {}
        };
    var screen = new ConfirmationPromptScreen(List.of(view, fallback));
    var openFailure = new AtomicReference<Throwable>();
    screen.onOpenFailure(openFailure::set);
    try {
      screen.open();
      server.getScheduler().performOneTick();
    } finally {
      org.bukkit.event.HandlerList.unregisterAll(blocker);
    }

    assertFalse(view.isOpen());
    assertEquals(handlers, registeredHandlers());
    assertEquals(1, fallbackOpened.get(), "the next view in the chain must open");
    assertSame(fallback, screen.activeView().orElseThrow());
    assertNull(openFailure.get());
  }

  @Test
  void repeatedCloseIsIdempotent() {
    assertFalse(view.isOpen());
    view.close();
    assertFalse(view.isOpen());

    view.open(outcome -> {});
    server.getScheduler().performOneTick();
    assertTrue(view.isOpen());

    view.close();
    assertFalse(view.isOpen());
    view.close();
    assertFalse(view.isOpen());
  }
}

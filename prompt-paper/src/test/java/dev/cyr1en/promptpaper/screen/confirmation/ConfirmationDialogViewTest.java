package dev.cyr1en.promptpaper.screen.confirmation;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptui.ComponentUtil;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class ConfirmationDialogViewTest extends MockBukkitTest {

  private Player player;
  private AtomicReference<ConfirmationOutcome> outcomeRef;
  private AtomicInteger outcomeCount;
  private AtomicReference<Runnable> confirmCallbackRef;
  private AtomicReference<Runnable> declineCallbackRef;
  private AtomicBoolean launcherClosed;
  private ConfirmationDialogView.DialogLauncher testLauncher;

  @BeforeEach
  void setUpConfirmationDialog() {
    player = createPlayer("DialogUser");
    outcomeRef = new AtomicReference<>();
    outcomeCount = new AtomicInteger();
    confirmCallbackRef = new AtomicReference<>();
    declineCallbackRef = new AtomicReference<>();
    launcherClosed = new AtomicBoolean(false);

    testLauncher =
        new ConfirmationDialogView.DialogLauncher() {
          @Override
          public void show(Player p, Runnable onConfirm, Runnable onDecline) {
            confirmCallbackRef.set(onConfirm);
            declineCallbackRef.set(onDecline);
          }

          @Override
          public void close(Player p) {
            launcherClosed.set(true);
          }
        };
  }

  private ConfirmationDialogView createView() {
    return new ConfirmationDialogView(
        plugin,
        player,
        Component.text("Confirm Action"),
        Component.text("Are you sure?"),
        Component.text("Yes"),
        Component.text("Confirm tooltip"),
        Component.text("No"),
        Component.text("Decline tooltip"),
        testLauncher);
  }

  @Test
  void initialConfigurationAndAccessors() {
    var view = createView();

    assertEquals(Component.text("Confirm Action"), view.getTitle());
    assertEquals(Component.text("Are you sure?"), view.getBody());
    assertEquals(Component.text("Yes"), view.getConfirmLabel());
    assertEquals(Component.text("Confirm tooltip"), view.getConfirmTooltip());
    assertEquals(Component.text("No"), view.getDeclineLabel());
    assertEquals(Component.text("Decline tooltip"), view.getDeclineTooltip());
    assertSame(plugin, view.getPlugin());
    assertSame(player, view.getPlayer());
    assertSame(testLauncher, view.getLauncher());
    assertFalse(view.isOpen());
  }

  @Test
  void stringAndMiniMessageConstructors() {
    var view =
        new ConfirmationDialogView(
            plugin,
            player,
            "<gold>Title</gold>",
            "<gray>Body text</gray>",
            "<green>Confirm</green>",
            "Tooltip 1",
            "<red>Cancel</red>",
            "Tooltip 2");

    assertEquals(ComponentUtil.mini("<gold>Title</gold>"), view.getTitle());
    assertEquals(ComponentUtil.mini("<gray>Body text</gray>"), view.getBody());
    assertEquals(ComponentUtil.mini("<green>Confirm</green>"), view.getConfirmLabel());
    assertEquals(ComponentUtil.mini("Tooltip 1"), view.getConfirmTooltip());
    assertEquals(ComponentUtil.mini("<red>Cancel</red>"), view.getDeclineLabel());
    assertEquals(ComponentUtil.mini("Tooltip 2"), view.getDeclineTooltip());
  }

  @Test
  void dialogConfigConstructor() {
    var dialogConfig =
        DialogConfig.legacy(
            "<gold>Config Title</gold>",
            "<green>Yes</green>",
            "Confirm action",
            "<red>No</red>",
            "Decline action");

    var view =
        new ConfirmationDialogView(plugin, player, dialogConfig, Component.text("Config Body"));

    assertEquals(ComponentUtil.mini("<gold>Config Title</gold>"), view.getTitle());
    assertEquals(Component.text("Config Body"), view.getBody());
    assertEquals(ComponentUtil.mini("<green>Yes</green>"), view.getConfirmLabel());
    assertEquals(ComponentUtil.mini("Confirm action"), view.getConfirmTooltip());
    assertEquals(ComponentUtil.mini("<red>No</red>"), view.getDeclineLabel());
    assertEquals(ComponentUtil.mini("Decline action"), view.getDeclineTooltip());
  }

  @Test
  void openShowsDialogAndMarksOpen() {
    var view = createView();

    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    assertTrue(view.isOpen());
    assertNotNull(confirmCallbackRef.get());
    assertNotNull(declineCallbackRef.get());
    assertEquals(0, outcomeCount.get());
  }

  @Test
  void confirmCallbackEmitsConfirmedAndCloses() {
    var view = createView();

    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    assertTrue(view.isOpen());
    assertNotNull(confirmCallbackRef.get());

    // Simulate confirm button click
    confirmCallbackRef.get().run();
    server.getScheduler().performOneTick();

    assertEquals(1, outcomeCount.get());
    assertInstanceOf(ConfirmationOutcome.Confirmed.class, outcomeRef.get());
    assertFalse(view.isOpen());
    assertTrue(launcherClosed.get());
  }

  @Test
  void declineCallbackEmitsDeclinedAndCloses() {
    var view = createView();

    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    assertTrue(view.isOpen());
    assertNotNull(declineCallbackRef.get());

    // Simulate decline button click
    declineCallbackRef.get().run();
    server.getScheduler().performOneTick();

    assertEquals(1, outcomeCount.get());
    assertInstanceOf(ConfirmationOutcome.Declined.class, outcomeRef.get());
    assertFalse(view.isOpen());
    assertTrue(launcherClosed.get());
  }

  @Test
  void programmaticCloseEmitsNoOutcome() {
    var view = createView();

    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    assertTrue(view.isOpen());

    view.close();
    server.getScheduler().performOneTick();

    assertFalse(view.isOpen());
    assertEquals(0, outcomeCount.get());
    assertTrue(launcherClosed.get());

    // Any subsequent callback from client must be ignored
    if (confirmCallbackRef.get() != null) {
      confirmCallbackRef.get().run();
      server.getScheduler().performOneTick();
    }
    if (declineCallbackRef.get() != null) {
      declineCallbackRef.get().run();
      server.getScheduler().performOneTick();
    }
    assertEquals(0, outcomeCount.get());
  }

  @Test
  void duplicateConfirmCallbacksEmitOnlyOnce() {
    var view = createView();

    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    var confirmCb = confirmCallbackRef.get();
    assertNotNull(confirmCb);

    confirmCb.run();
    confirmCb.run();
    server.getScheduler().performOneTick();

    assertEquals(1, outcomeCount.get());
    assertInstanceOf(ConfirmationOutcome.Confirmed.class, outcomeRef.get());
    assertFalse(view.isOpen());
  }

  @Test
  void confirmThenDeclineEmitsOnlyFirstOutcome() {
    var view = createView();

    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    var confirmCb = confirmCallbackRef.get();
    var declineCb = declineCallbackRef.get();

    confirmCb.run();
    declineCb.run();
    server.getScheduler().performOneTick();

    assertEquals(1, outcomeCount.get());
    assertInstanceOf(ConfirmationOutcome.Confirmed.class, outcomeRef.get());
  }

  @Test
  void repeatedOpenCallsAreIgnored() {
    var view = createView();

    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    assertTrue(view.isOpen());

    // Second open call with a different callback
    AtomicBoolean secondCallbackFired = new AtomicBoolean(false);
    view.open(outcome -> secondCallbackFired.set(true));
    server.getScheduler().performOneTick();

    assertTrue(view.isOpen());

    confirmCallbackRef.get().run();
    server.getScheduler().performOneTick();

    assertEquals(1, outcomeCount.get());
    assertFalse(secondCallbackFired.get());
  }

  @Test
  void repeatedCloseCallsAreIdempotent() {
    var view = createView();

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

  @Test
  void synchronousLauncherFailureInvokesOnOpenFailure() {
    var failureRef = new AtomicReference<Throwable>();
    var expectedError = new RuntimeException("Dialog show failed");

    ConfirmationDialogView.DialogLauncher failingLauncher =
        (p, onConfirm, onDecline) -> {
          throw expectedError;
        };

    var view =
        new ConfirmationDialogView(
            plugin,
            player,
            Component.text("Title"),
            (Component) null,
            Component.text("Confirm"),
            null,
            Component.text("Cancel"),
            null,
            failingLauncher);

    view.onOpenFailure(failureRef::set);

    view.open(outcome -> outcomeCount.incrementAndGet());
    server.getScheduler().performOneTick();

    assertFalse(view.isOpen());
    assertEquals(expectedError, failureRef.get());
    assertEquals(0, outcomeCount.get());
  }

  @Test
  void asyncCallbackHopsToPlayerScheduler() throws Exception {
    var view = createView();

    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    assertTrue(view.isOpen());
    var confirmCb = confirmCallbackRef.get();
    assertNotNull(confirmCb);

    // Fire confirm callback from a background thread
    var latch = new CountDownLatch(1);
    Thread.ofVirtual()
        .start(
            () -> {
              confirmCb.run();
              latch.countDown();
            });
    assertTrue(latch.await(2, TimeUnit.SECONDS));

    // Outcome should not be delivered until player scheduler runs
    server.getScheduler().performOneTick();

    assertEquals(1, outcomeCount.get());
    assertInstanceOf(ConfirmationOutcome.Confirmed.class, outcomeRef.get());
    assertFalse(view.isOpen());
  }

  @Test
  void coordinatorIntegrationWithFallbackChain() {
    var failureRef = new AtomicReference<Throwable>();
    var failingLauncher =
        new ConfirmationDialogView.DialogLauncher() {
          @Override
          public void show(Player p, Runnable onConfirm, Runnable onDecline) {
            throw new RuntimeException("Primary dialog failed to show");
          }
        };

    var failingDialogView =
        new ConfirmationDialogView(
            plugin,
            player,
            Component.text("Primary Dialog"),
            null,
            Component.text("Confirm"),
            null,
            Component.text("Cancel"),
            null,
            failingLauncher);

    var fallbackView = createView();

    // Chain failing dialog view -> fallback dialog view
    var screen = new ConfirmationPromptScreen(failingDialogView, fallbackView);
    var screenResultRef = new AtomicReference<dev.cyr1en.promptui.ScreenResult>();

    screen.onResult(screenResultRef::set);
    screen.open();

    server.getScheduler().performOneTick();

    // Coordinator should have advanced to fallbackView
    assertTrue(screen.isOpen());
    assertTrue(fallbackView.isOpen());
    assertNotNull(confirmCallbackRef.get());

    confirmCallbackRef.get().run();
    server.getScheduler().performOneTick();

    assertNotNull(screenResultRef.get());
    assertFalse(screenResultRef.get().cancelled());
    assertEquals("confirm", screenResultRef.get().answer());
    assertFalse(screen.isOpen());
  }

  @Test
  void nullCallbackThrowsNullPointerException() {
    var view = createView();
    assertThrows(NullPointerException.class, () -> view.open(null));
  }

  @Test
  void closesOpenContainerInventoryBeforeShowingWhenEnabled() {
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
    var view =
        new ConfirmationDialogView(
            plugin,
            player,
            Component.text("Confirm"),
            Component.text("Body"),
            Component.text("Yes"),
            null,
            Component.text("No"),
            null,
            (p, onConfirm, onDecline) -> {
              events.add("dialog-show");
              confirmCallbackRef.set(onConfirm);
              declineCallbackRef.set(onDecline);
            },
            Duration.ofMinutes(1),
            true);

    var menu = server.createInventory(null, 27);
    player.openInventory(menu);
    assertEquals(InventoryType.CHEST, player.getOpenInventory().getTopInventory().getType());

    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });
    server.getScheduler().performOneTick();

    assertEquals(List.of("inv-close", "dialog-show"), events);
    assertNotEquals(menu, player.getOpenInventory().getTopInventory());
    assertTrue(view.isOpen());
    assertEquals(0, outcomeCount.get());
  }

  @Test
  void keepsOpenContainerInventoryWhenCloseInventoryOnOpenIsFalse() {
    var view =
        new ConfirmationDialogView(
            plugin,
            player,
            Component.text("Confirm"),
            Component.text("Body"),
            Component.text("Yes"),
            null,
            Component.text("No"),
            null,
            testLauncher,
            Duration.ofMinutes(1),
            false);

    var menu = server.createInventory(null, 27);
    player.openInventory(menu);

    view.open(outcome -> outcomeCount.incrementAndGet());
    server.getScheduler().performOneTick();

    assertEquals(menu, player.getOpenInventory().getTopInventory());
    assertTrue(view.isOpen());
    assertNotNull(confirmCallbackRef.get());
  }

  @Test
  void closeBeforeScheduledTickCancelsPendingOpenWithoutClosingClientDialog() {
    var menu = server.createInventory(null, 27);
    player.openInventory(menu);
    var view = createView();

    view.open(outcome -> outcomeCount.incrementAndGet());
    view.close();
    server.getScheduler().performTicks(2);

    assertNull(confirmCallbackRef.get());
    assertFalse(launcherClosed.get());
    assertEquals(menu, player.getOpenInventory().getTopInventory());
    assertEquals(0, outcomeCount.get());
  }

  @Test
  void externalDismissIgnoredWhilePendingAndCancelsWithoutDeclineOnceShown() {
    player.openInventory(server.createInventory(null, 27));
    var view = createView();

    view.open(
        outcome -> {
          outcomeRef.set(outcome);
          outcomeCount.incrementAndGet();
        });

    // Dismissal before the scheduled open runs is ignored when cancelPending is false.
    view.onDialogDismissed(CancelReason.GUI_EXIT, false);
    assertEquals(0, outcomeCount.get());
    assertTrue(view.isOpen());

    server.getScheduler().performOneTick();
    assertNotNull(confirmCallbackRef.get());

    // Once shown, external dismissal emits Cancelled (not Declined) and closes the client dialog.
    view.onDialogDismissed(CancelReason.GUI_EXIT, false);
    assertEquals(1, outcomeCount.get());
    var cancelled = assertInstanceOf(ConfirmationOutcome.Cancelled.class, outcomeRef.get());
    assertEquals(CancelReason.GUI_EXIT, cancelled.reason());
    assertFalse(view.isOpen());
    assertTrue(launcherClosed.get());

    // Duplicate dismissal is ignored.
    view.onDialogDismissed(CancelReason.MANUAL, true);
    assertEquals(1, outcomeCount.get());
  }

  @Test
  void deathDuringPendingConfirmationDialogCancelsSessionAndNeverShowsDialog() {
    org.mockito.Mockito.when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("c", ScreenType.CONFIRMATION));
    var engine = new PromptEngine(plugin, scheduler);
    org.mockito.Mockito.when(plugin.getEngine()).thenReturn(engine);
    var showCount = new AtomicInteger();
    var view =
        new ConfirmationDialogView(
            plugin,
            player,
            Component.text("Confirm"),
            Component.text("Body"),
            Component.text("Yes"),
            null,
            Component.text("No"),
            null,
            new ConfirmationDialogView.DialogLauncher() {
              @Override
              public void show(Player p, Runnable onConfirm, Runnable onDecline) {
                showCount.incrementAndGet();
              }

              @Override
              public void close(Player p) {
                launcherClosed.set(true);
              }
            },
            Duration.ofMinutes(1),
            true);
    var screenManager =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            (p, tag, ctx) -> new ConfirmationPromptScreen(List.of(view)));
    registerPromptHandlers(screenManager);

    player.openInventory(server.createInventory(null, 27));
    screenManager.startSession(player, "say <c:Proceed? -mode:dialog>");
    assertEquals(0, showCount.get());
    assertTrue(engine.hasActiveSession(player));

    var death = org.mockito.Mockito.mock(PlayerDeathEvent.class);
    org.mockito.Mockito.when(death.getPlayer()).thenReturn(player);
    org.mockito.Mockito.when(death.getHandlers()).thenReturn(PlayerDeathEvent.getHandlerList());
    server.getPluginManager().callEvent(death);
    server.getScheduler().performTicks(3);

    assertFalse(engine.hasActiveSession(player));
    assertFalse(screenManager.hasActiveScreen(player));
    assertEquals(0, showCount.get(), "dialog must not open after death");
    assertFalse(launcherClosed.get(), "client dialog was never shown");
  }

  @Test
  void reopeningViewDuringPreOpenInventoryCloseShowsOnlyOneDialog() {
    var showCount = new AtomicInteger();
    var firstOutcome = new AtomicReference<ConfirmationOutcome>();
    var secondOutcome = new AtomicReference<ConfirmationOutcome>();
    var viewRef = new AtomicReference<ConfirmationDialogView>();
    var reopened = new AtomicBoolean(false);
    var other = MockBukkit.createMockPlugin();
    server
        .getPluginManager()
        .registerEvent(
            InventoryCloseEvent.class,
            new Listener() {},
            EventPriority.NORMAL,
            (l, e) -> {
              if (reopened.compareAndSet(false, true)) {
                var v = viewRef.get();
                v.close();
                v.open(secondOutcome::set);
              }
            },
            other);

    var view =
        new ConfirmationDialogView(
            plugin,
            player,
            Component.text("Confirm"),
            Component.text("Body"),
            Component.text("Yes"),
            null,
            Component.text("No"),
            null,
            (p, onConfirm, onDecline) -> {
              showCount.incrementAndGet();
              confirmCallbackRef.set(onConfirm);
              declineCallbackRef.set(onDecline);
            },
            Duration.ofMinutes(1),
            true);
    viewRef.set(view);

    player.openInventory(server.createInventory(null, 27));
    view.open(firstOutcome::set);
    server.getScheduler().performTicks(3);

    assertTrue(reopened.get());
    assertEquals(1, showCount.get(), "old task must not show a second dialog after reopen");
    assertNotNull(confirmCallbackRef.get());

    confirmCallbackRef.get().run();
    server.getScheduler().performOneTick();

    assertNull(firstOutcome.get());
    assertInstanceOf(ConfirmationOutcome.Confirmed.class, secondOutcome.get());
  }

  @Test
  void valueModeConfirmationDialogCancelledOnExternalInventoryCloseDoesNotSubmitFalse() {
    org.mockito.Mockito.when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("c", ScreenType.CONFIRMATION));
    var engine = new PromptEngine(plugin, scheduler);
    org.mockito.Mockito.when(plugin.getEngine()).thenReturn(engine);
    var dispatched = new ArrayList<String>();
    server
        .getCommandMap()
        .register(
            "test",
            new Command("decide") {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                dispatched.add(label + " " + String.join(" ", args));
                return true;
              }
            });
    var screenManager =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            (p, tag, ctx) ->
                new ConfirmationPromptScreen(
                    List.of(createView()), "true", "false", false, null, true));
    registerPromptHandlers(screenManager);

    screenManager.startSession(player, "decide <c:Proceed? -mode:dialog -value>");
    server.getScheduler().performOneTick();
    assertTrue(engine.hasActiveSession(player));

    server
        .getPluginManager()
        .callEvent(
            new InventoryCloseEvent(player.getOpenInventory(), InventoryCloseEvent.Reason.PLUGIN));
    server.getScheduler().performTicks(2);

    assertFalse(engine.hasActiveSession(player));
    assertTrue(dispatched.isEmpty(), () -> "value mode must not submit false: " + dispatched);
  }

  @Test
  void nullScheduledTaskWithoutFailureCallbackThrowsIllegalStateException() {
    var mockPlayer = org.mockito.Mockito.mock(Player.class);
    var mockScheduler =
        org.mockito.Mockito.mock(io.papermc.paper.threadedregions.scheduler.EntityScheduler.class);
    org.mockito.Mockito.when(mockPlayer.getScheduler()).thenReturn(mockScheduler);
    org.mockito.Mockito.when(
            mockScheduler.run(
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
        .thenReturn(null);

    var view =
        new ConfirmationDialogView(
            plugin,
            mockPlayer,
            Component.text("Confirm"),
            Component.text("Body"),
            Component.text("Yes"),
            null,
            Component.text("No"),
            null,
            testLauncher);

    assertThrows(IllegalStateException.class, () -> view.open(outcome -> {}));
    assertFalse(view.isOpen());
  }

  @Test
  void synchronousLauncherFailureWithoutFailureCallbackPropagatesException() {
    var expected = new RuntimeException("boom");
    var view =
        new ConfirmationDialogView(
            plugin,
            player,
            Component.text("Confirm"),
            Component.text("Body"),
            Component.text("Yes"),
            null,
            Component.text("No"),
            null,
            (p, onConfirm, onDecline) -> {
              throw expected;
            });

    var thrown = assertThrows(RuntimeException.class, () -> view.open(outcome -> {}));
    assertSame(expected, thrown);
    assertFalse(view.isOpen());
  }
}

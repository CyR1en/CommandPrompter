package dev.cyr1en.promptpaper.screen.dialog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptui.ScreenResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.junit.jupiter.api.Test;

class DialogLifecycleTest {

  @Test
  void dialogActionsAreBoundToThePlayersUuidAndAnUnexpectedAudienceCannotExhaustUses() {
    var owner = mock(Player.class);
    var samePlayer = mock(Player.class);
    var otherPlayer = mock(Player.class);
    var playerId = UUID.randomUUID();
    when(owner.getUniqueId()).thenReturn(playerId);
    when(samePlayer.getUniqueId()).thenReturn(playerId);
    when(otherPlayer.getUniqueId()).thenReturn(UUID.randomUUID());

    assertFalse(DialogLifecycle.isOwner(owner, Audience.empty()));
    assertFalse(DialogLifecycle.isOwner(owner, otherPlayer));
    assertTrue(DialogLifecycle.isOwner(owner, samePlayer));
    assertEquals(
        ClickCallback.UNLIMITED_USES, DialogLifecycle.clickOptions(Duration.ofMinutes(5)).uses());
  }

  @Test
  void callbackLifetimeOutlastsPromptTimeoutAtTenTicksPerSecond() {
    var tickTimeout = 30 * 20;
    var elapsedAtTenTps = Duration.ofSeconds(tickTimeout / 10);

    assertTrue(DialogLifecycle.responseLifetime(30).compareTo(elapsedAtTenTps) > 0);
  }

  @Test
  void callbackLifetimeSupportsTheMaxPromptTimeoutAndDisabledTimeout() {
    assertEquals(
        Duration.ofHours(4),
        DialogLifecycle.clickOptions(DialogLifecycle.responseLifetime(3600)).lifetime());
    assertTrue(DialogLifecycle.responseLifetime(0).compareTo(Duration.ofHours(1)) > 0);
  }

  @Test
  void terminalResultClosesDialogBeforeNotifyingSessionManager() {
    var lifecycle = new DialogLifecycle();
    var events = new ArrayList<String>();
    var result = ScreenResult.answer("answer");
    lifecycle.onResult(received -> events.add("result:" + received.answer()));
    lifecycle.opened();

    assertTrue(lifecycle.finish(result, () -> events.add("close")));

    assertEquals(List.of("close", "result:answer"), events);
    assertFalse(lifecycle.isOpen());

    assertFalse(lifecycle.finish(result, () -> events.add("duplicate-close")));
    assertEquals(List.of("close", "result:answer"), events);
  }

  @Test
  void queuedClicksFromReplacedPagesCannotAnswerOrCancelTheActivePage() {
    var lifecycle = new DialogLifecycle();
    lifecycle.beginRender();
    long original = lifecycle.render();
    lifecycle.opened();
    assertTrue(lifecycle.isCurrent(original));
    lifecycle.beginRender();
    long filtered = lifecycle.render();
    assertFalse(lifecycle.isCurrent(original));
    assertTrue(lifecycle.isCurrent(filtered));
    lifecycle.finish(ScreenResult.answer("stone"), () -> {});
    assertFalse(lifecycle.isCurrent(filtered));
    lifecycle.beginRender();
    lifecycle.opened();
    assertFalse(lifecycle.isCurrent(original));
    assertFalse(lifecycle.isCurrent(filtered));
    long reopened = lifecycle.render();
    lifecycle.close(() -> {});
    assertFalse(lifecycle.isCurrent(reopened));
  }

  @Test
  void externalCloseDoesNotDeliverAResult() {
    var lifecycle = new DialogLifecycle();
    var events = new ArrayList<String>();
    lifecycle.onResult(result -> events.add("result"));
    lifecycle.opened();

    assertTrue(lifecycle.close(() -> events.add("close")));

    assertEquals(List.of("close"), events);
    assertFalse(lifecycle.isOpen());
  }

  @Test
  void hasOpenContainerInventoryOnlyMatchesNonPlayerContainers() {
    assertFalse(DialogLifecycle.hasOpenContainerInventory(null));

    var player = mock(Player.class);
    assertFalse(DialogLifecycle.hasOpenContainerInventory(player));

    var view = mock(InventoryView.class);
    when(player.getOpenInventory()).thenReturn(view);
    assertFalse(DialogLifecycle.hasOpenContainerInventory(player));

    var top = mock(Inventory.class);
    when(view.getTopInventory()).thenReturn(top);

    for (var ownType :
        List.of(InventoryType.CRAFTING, InventoryType.CREATIVE, InventoryType.PLAYER)) {
      when(top.getType()).thenReturn(ownType);
      assertFalse(DialogLifecycle.hasOpenContainerInventory(player), "own type: " + ownType);
    }
    for (var containerType :
        List.of(InventoryType.CHEST, InventoryType.HOPPER, InventoryType.ANVIL)) {
      when(top.getType()).thenReturn(containerType);
      assertTrue(
          DialogLifecycle.hasOpenContainerInventory(player), "container type: " + containerType);
    }
  }

  @Test
  void pendingOpenIgnoresDismissalsAndDoesNotCloseClientDialogWhenCancelled() {
    var lifecycle = new DialogLifecycle();
    var events = new ArrayList<String>();
    lifecycle.onResult(result -> events.add("result:" + result.cancelReason()));
    lifecycle.beginRender();
    lifecycle.beginPendingOpen();

    assertTrue(lifecycle.isOpen());
    assertFalse(lifecycle.isShown());
    assertFalse(
        lifecycle.dismiss(
            ScreenResult.cancel(CancelReason.GUI_EXIT), () -> events.add("dismiss-close")));
    assertTrue(events.isEmpty());
    assertTrue(lifecycle.isOpen());

    assertTrue(lifecycle.close(() -> events.add("client-close")));
    assertTrue(events.isEmpty(), "never shown, so client closeDialog must not run");
    assertFalse(lifecycle.isOpen());

    // cancelPending = true completes a pending open without calling client closeDialog.
    var dying = new DialogLifecycle();
    var deathEvents = new ArrayList<String>();
    dying.onResult(result -> deathEvents.add("result:" + result.cancelReason()));
    dying.beginRender();
    dying.beginPendingOpen();

    assertTrue(
        dying.dismiss(
            ScreenResult.cancel(CancelReason.GUI_EXIT),
            () -> deathEvents.add("client-close"),
            true));
    assertEquals(List.of("result:GUI_EXIT"), deathEvents);
    assertFalse(dying.isOpen());
  }

  @Test
  void shownDialogDismissesOnceAndInvalidatePreservesTeardownClientClose() {
    var lifecycle = new DialogLifecycle();
    var events = new ArrayList<String>();
    lifecycle.onResult(result -> events.add("result:" + result.cancelReason()));
    lifecycle.beginRender();
    lifecycle.beginPendingOpen();
    lifecycle.markShown();

    assertTrue(lifecycle.isShown());
    assertTrue(
        lifecycle.dismiss(
            ScreenResult.cancel(CancelReason.GUI_EXIT), () -> events.add("client-close")));
    assertEquals(List.of("client-close", "result:GUI_EXIT"), events);
    assertFalse(lifecycle.isOpen());
    assertFalse(lifecycle.isShown());

    assertFalse(
        lifecycle.dismiss(
            ScreenResult.cancel(CancelReason.GUI_EXIT), () -> events.add("duplicate")));
    assertEquals(List.of("client-close", "result:GUI_EXIT"), events);

    // invalidate() while pending drops open; invalidate() while shown keeps open for close().
    var pending = new DialogLifecycle();
    pending.beginRender();
    long pendingRender = pending.render();
    pending.beginPendingOpen();
    pending.invalidate();
    assertFalse(pending.isOpen());
    assertFalse(pending.isCurrent(pendingRender));
    assertFalse(pending.failPendingOpen(pendingRender));

    var shown = new DialogLifecycle();
    var shownEvents = new ArrayList<String>();
    shown.onResult(r -> shownEvents.add("result"));
    shown.beginRender();
    long shownRender = shown.render();
    shown.opened();
    shown.invalidate();
    assertFalse(shown.isCurrent(shownRender));
    assertTrue(shown.isOpen());
    assertTrue(shown.close(() -> shownEvents.add("close")));
    assertEquals(List.of("close"), shownEvents);
  }

  /** Shows text in {@code shown} and collects what went wrong in {@code failures}. */
  private static void show(
      DialogLifecycle lifecycle,
      CompletableFuture<String> content,
      List<String> shown,
      List<Throwable> failures) {
    lifecycle.beginRender();
    lifecycle.showWhenReady(
        content,
        Runnable::run,
        text -> {
          if (text.equals("broken")) throw new IllegalStateException(text);
          shown.add(text);
          lifecycle.opened();
        },
        failures::add);
  }

  @Test
  void contentThatIsReadyIsShownAtOnceAndAFailureIsThrown() {
    var shown = new ArrayList<String>();
    var failures = new ArrayList<Throwable>();
    show(new DialogLifecycle(), CompletableFuture.completedFuture("now"), shown, failures);
    assertEquals(List.of("now"), shown);

    var broken = CompletableFuture.completedFuture("broken");
    assertThrows(
        IllegalStateException.class, () -> show(new DialogLifecycle(), broken, shown, failures));
    assertEquals(List.of(), failures);
  }

  @Test
  void theDialogIsNotOpenUntilItsContentArrives() {
    var lifecycle = new DialogLifecycle();
    var shown = new ArrayList<String>();
    var content = new CompletableFuture<String>();
    show(lifecycle, content, shown, new ArrayList<>());
    assertFalse(lifecycle.isOpen());

    content.complete("later");
    assertTrue(lifecycle.isOpen());
    assertEquals(List.of("later"), shown);
  }

  @Test
  void contentForAClosedOrReplacedDialogIsDropped() {
    var lifecycle = new DialogLifecycle();
    var shown = new ArrayList<String>();
    var closed = new CompletableFuture<String>();
    show(lifecycle, closed, shown, new ArrayList<>());
    assertFalse(lifecycle.close(() -> shown.add("closed")));
    closed.complete("for the closed one");
    assertFalse(lifecycle.isOpen());

    var replaced = new CompletableFuture<String>();
    show(lifecycle, replaced, shown, new ArrayList<>());
    show(lifecycle, CompletableFuture.completedFuture("new"), shown, new ArrayList<>());
    replaced.complete("for the old one");
    assertEquals(List.of("new"), shown);
  }

  @Test
  void aDialogThatCannotBeShownLaterReportsIt() {
    var failures = new ArrayList<Throwable>();
    var content = new CompletableFuture<String>();
    show(new DialogLifecycle(), content, new ArrayList<>(), failures);
    content.complete("broken");

    assertEquals(1, failures.size());
  }

  @Test
  void contentThatCannotBeHadIsReportedUnlessNobodyWaitsForItAnyMore() {
    var lifecycle = new DialogLifecycle();
    var failures = new ArrayList<Throwable>();
    var content = new CompletableFuture<String>();
    show(lifecycle, content, new ArrayList<>(), failures);
    var failure = new IllegalStateException("no content");
    content.completeExceptionally(failure);
    assertEquals(List.of(failure), failures);

    var closed = new CompletableFuture<String>();
    show(lifecycle, closed, new ArrayList<>(), failures);
    lifecycle.close(() -> {});
    closed.completeExceptionally(failure);
    assertEquals(1, failures.size());
  }
}

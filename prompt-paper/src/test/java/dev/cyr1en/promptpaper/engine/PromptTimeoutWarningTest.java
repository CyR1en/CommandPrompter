package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.dialog.DialogLifecycle;
import dev.cyr1en.promptpaper.testutil.MockEntityScheduler;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptui.DialogScreen;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.ArgumentCaptor;

class PromptTimeoutWarningTest extends MockBukkitTest {
  private PromptEngine engine;
  private ScreenManager manager;
  private PlayerMock player;
  private EntityScheduler tasks;

  @BeforeEach
  void configureWarnings() {
    when(config.promptTimeout()).thenReturn(5);
    when(config.promptTimeoutWarnings()).thenReturn(List.of(6, 5, 3, 1));
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    engine = new PromptEngine(plugin, scheduler);
    manager = new ScreenManager(plugin, engine, new PromptFactory(plugin), scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    when(plugin.getScreenManager()).thenReturn(manager);
    tasks = spy(new MockEntityScheduler());
    player =
        new TestPlayerMock(server, "Player") {
          @Override
          public EntityScheduler getScheduler() {
            return tasks;
          }
        };
    server.addPlayer(player);
    when(i18n.get(eq("prompt.timeout_warning"), same(player), any(Placeholder.class)))
        .thenAnswer(call -> Component.text(call.getArgument(2, Placeholder.class).value() + "s"));
  }

  private void noWarnings() {
    verify(i18n, never()).get(eq("prompt.timeout_warning"), same(player), any(Placeholder[].class));
  }

  @Test
  void warnsAtEachRemainingThresholdOnceWithoutChangingTheDeadline() {
    manager.startSession(player, "cmd <Enter>");
    player.nextMessage();
    performTicks(39);
    assertNull(player.nextMessage());
    performOneTick();
    assertEquals("3s", player.nextMessage());
    verify(i18n).get("prompt.timeout_warning", player, Placeholder.of("seconds", "3"));
    performTicks(40);
    assertEquals("1s", player.nextMessage());
    assertNull(player.nextMessage());
    performTicks(19);
    assertTrue(engine.hasActiveSession(player));
    performOneTick();
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void titleDelayPrecedesThePerPromptCountdownEvenWithGlobalTimeoutDisabled() {
    when(config.promptTimeout()).thenReturn(0);
    manager.startSession(player, "cmd <Enter -timeout:2 -t:Welcome|Ready|30>");
    performTicks(49);
    noWarnings();
    performOneTick();
    verify(i18n).get("prompt.timeout_warning", player, Placeholder.of("seconds", "1"));
    performTicks(20);
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void disabledTimeoutNeverWarnsEvenWhenDialogCallbacksHaveAnExpiry() {
    when(config.promptTimeout()).thenReturn(0);
    var dialog = mock(DialogScreen.class);
    when(dialog.isOpen()).thenReturn(true);
    var screens =
        new ScreenManager(
            plugin, engine, new PromptFactory(plugin), scheduler, (p, tag, context) -> dialog);
    screens.startSession(player, "cmd <Enter>");
    assertTrue(engine.hasActiveSession(player));
    performTicks(DialogLifecycle.callbackLifetimeSeconds() * 20L);
    noWarnings();
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void advancingRetryingAndCompletingCancelThePreviousAttempt() {
    manager.startSession(player, "cmd <First> <Count -int>");
    performTicks(25);
    manager.handleChatInput(player, "Alex");
    performTicks(25);
    manager.handleChatInput(player, "not-an-integer");
    performTicks(39);
    noWarnings();
    performOneTick();
    verify(i18n).get("prompt.timeout_warning", player, Placeholder.of("seconds", "3"));
    manager.handleChatInput(player, "2");
    performTicks(100);
    assertFalse(engine.hasActiveSession(player));
    verify(i18n, times(1))
        .get(eq("prompt.timeout_warning"), same(player), any(Placeholder[].class));
  }

  private ScheduledTask captureFirstWarning() {
    var warning = mock(ScheduledTask.class);
    doReturn(warning).when(tasks).runDelayed(same(plugin), any(), any(), eq(40L));
    return warning;
  }

  @Test
  void failedOpenReleasesTheScheduledReminder() {
    var warning = captureFirstWarning();
    var dialog = mock(DialogScreen.class);
    doThrow(new IllegalStateException("could not open")).when(dialog).open();
    var screens =
        new ScreenManager(
            plugin, engine, new PromptFactory(plugin), scheduler, (p, tag, context) -> dialog);
    screens.startSession(player, "cmd <Enter>");
    verify(warning).cancel();
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void discardReleasesTheReminderEvenAfterThePlayerSchedulerRetires() {
    var warning = captureFirstWarning();
    manager.startSession(player, "cmd <Enter>");
    manager.discardState(player.getUniqueId());
    verify(warning).cancel();
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void quitCancelsThePendingReminder() {
    var warning = captureFirstWarning();
    manager.startSession(player, "cmd <Enter>");
    assertTrue(manager.hasActiveScreen(player));
    var quit = mock(PlayerQuitEvent.class);
    when(quit.getPlayer()).thenReturn(player);
    doCallRealMethod().when(plugin).onPlayerQuit(quit);
    plugin.onPlayerQuit(quit);
    verify(warning).cancel();
    noWarnings();
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void aQueuedCallbackCannotWarnOrCancelTheNextAttemptAfterReload() {
    var first = captureFirstWarning();
    manager.startSession(player, "cmd <Old>");
    ArgumentCaptor<Consumer<ScheduledTask>> callback = ArgumentCaptor.captor();
    var retired = ArgumentCaptor.forClass(Runnable.class);
    verify(tasks).runDelayed(same(plugin), callback.capture(), retired.capture(), eq(40L));
    assertTrue(engine.beginReload());
    manager.cancelAll(player, CancellationMode.DISCARD_ONLY, true);
    engine.endReload();
    verify(first).cancel();

    var next = captureFirstWarning();
    manager.startSession(player, "cmd <New>");
    callback.getValue().accept(first);
    retired.getValue().run();
    noWarnings();
    verifyNoInteractions(next);
    manager.cancelAll(player);
    verify(next).cancel();
  }

  @Test
  void rejectedReloadLeavesLaterRemindersAndTheOriginalDeadlineIntact() {
    manager.startSession(player, "cmd <Enter>");
    assertTrue(engine.beginReload());
    performTicks(40);
    noWarnings();
    // Invalid configuration releases the barrier before any sessions are torn down.
    engine.endReload();
    performTicks(40);
    verify(i18n).get("prompt.timeout_warning", player, Placeholder.of("seconds", "1"));
    performTicks(20);
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void reloadSuppressesDueWarningsAndDiscardsPendingOnesBeforeNewSessions() {
    manager.startSession(player, "cmd <Old>");
    assertTrue(engine.beginReload());
    performTicks(40);
    noWarnings();
    manager.cancelAll(player, CancellationMode.DISCARD_ONLY, true);
    engine.endReload();
    manager.startSession(player, "cmd <New>");
    performTicks(40);
    verify(i18n).get("prompt.timeout_warning", player, Placeholder.of("seconds", "3"));
    verify(i18n, never()).get("prompt.timeout_warning", player, Placeholder.of("seconds", "1"));
    assertTrue(manager.hasActiveScreen(player));
  }
}

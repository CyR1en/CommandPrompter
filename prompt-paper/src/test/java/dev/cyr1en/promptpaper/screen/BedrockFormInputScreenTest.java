package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormService;
import dev.cyr1en.promptui.ScreenResult;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class BedrockFormInputScreenTest extends MockBukkitTest {

  private static final BedrockFormProvider.TextInputForm FORM =
      new BedrockFormProvider.TextInputForm("Title", "Label", "Hint", "");

  private FakeProvider provider;
  private BedrockFormService service;

  @org.junit.jupiter.api.BeforeEach
  void setUpForms() {
    provider = new FakeProvider();
    service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);
  }

  private BedrockFormInputScreen screen(Player player, long delayTicks) {
    return new BedrockFormInputScreen(plugin, player, service, FORM, delayTicks);
  }

  @Test
  void immediateOpenDeliversAnswerDismissAndIgnoresDuplicates() {
    var player = createPlayer();
    var screen = screen(player, 0L);
    var results = new java.util.ArrayList<ScreenResult>();
    screen.onResult(results::add);

    screen.open();
    assertTrue(screen.isOpen());
    assertEquals(1, provider.sendCount);
    assertEquals(FORM, provider.lastForm);

    provider.submit("answer");
    assertEquals(1, results.size());
    assertEquals("answer", results.get(0).answer());
    assertFalse(results.get(0).cancelled());
    assertFalse(screen.isOpen());

    // Late/duplicate callbacks after completion are ignored.
    provider.submit("late");
    provider.dismiss();
    assertEquals(1, results.size());
  }

  @Test
  void immediateOpenDeliversGuiExitOnDismiss() {
    var player = createPlayer();
    var screen = screen(player, 0L);
    var results = new java.util.ArrayList<ScreenResult>();
    screen.onResult(results::add);

    screen.open();
    provider.dismiss();

    assertEquals(1, results.size());
    assertTrue(results.get(0).cancelled());
    assertFalse(screen.isOpen());
  }

  @Test
  void delayedOpenSendsAfterDelayAndCloseBeforeDelayCancels() {
    var player = createPlayer();
    var delayed = screen(player, 2L);
    delayed.open();
    assertTrue(delayed.isOpen());
    assertEquals(0, provider.sendCount);

    performTicks(1);
    assertEquals(0, provider.sendCount);
    performTicks(1);
    assertEquals(1, provider.sendCount);
    assertTrue(delayed.isOpen());

    // A second screen closed during the delay never sends.
    var cancelled = screen(player, 2L);
    cancelled.open();
    cancelled.close();
    performTicks(5);
    assertEquals(1, provider.sendCount);
    assertFalse(cancelled.isOpen());
  }

  @Test
  void closeWhileOpenInvokesCloseHandleAndSuppressesLateCallbacks() {
    var player = createPlayer();
    var screen = screen(player, 0L);
    var results = new java.util.ArrayList<ScreenResult>();
    screen.onResult(results::add);
    screen.open();
    assertEquals(1, provider.sendCount);

    screen.close();
    assertEquals(1, provider.closeCount);
    assertFalse(screen.isOpen());

    provider.submit("late");
    provider.dismiss();
    assertTrue(results.isEmpty());
  }

  @Test
  void closeRacingDuringSendClosesFormOnce() {
    var player = createPlayer();
    var screen = screen(player, 0L);
    var results = new java.util.ArrayList<ScreenResult>();
    screen.onResult(results::add);
    provider.onSend = p -> screen.close();

    screen.open();

    // close() ran while sendTextInputForm was in flight; once the send returned the
    // close handle must still run exactly once.
    assertEquals(1, provider.closeCount);
    assertTrue(results.isEmpty());
  }

  @Test
  void synchronousCompletionDuringSendDoesNotInvokeCloseHandle() {
    var player = createPlayer();
    var screen = screen(player, 0L);
    var results = new java.util.ArrayList<ScreenResult>();
    screen.onResult(results::add);
    provider.onSend = p -> provider.submit("sync answer");

    screen.open();

    assertEquals(1, results.size());
    assertEquals("sync answer", results.get(0).answer());
    assertEquals(0, provider.closeCount, "completed form must not be closed again");
  }

  @Test
  void failedSendTriggersOpenFailureAndMarksClosed() {
    var player = createPlayer();
    var screen = screen(player, 0L);
    var failure = new AtomicReference<Throwable>();
    screen.onOpenFailure(failure::set);
    provider.sendResult = false;

    screen.open();

    assertNotNull(failure.get());
    assertFalse(screen.isOpen());
    assertEquals(0, provider.closeCount);
  }

  @Test
  void emptyProviderListTriggersOpenFailure() {
    var player = createPlayer();
    var emptyService = new BedrockFormService(() -> List.of(), () -> pluginLogger);
    var screen = new BedrockFormInputScreen(plugin, player, emptyService, FORM);
    var failure = new AtomicReference<Throwable>();
    screen.onOpenFailure(failure::set);

    screen.open();

    assertNotNull(failure.get());
    assertFalse(screen.isOpen());
  }

  @Test
  void openIsIdempotentAndCloseIsSafeWhenNeverOpened() {
    var player = createPlayer();
    var screen = screen(player, 0L);
    screen.open();
    screen.open();
    assertEquals(1, provider.sendCount);
    screen.close();
    screen.close();
    assertEquals(1, provider.closeCount);
  }

  @Test
  void fatalErrorDuringSendClosesScreenWithoutOpenFailure() {
    var player = createPlayer();
    var screen = screen(player, 0L);
    var failure = new AtomicReference<Throwable>();
    screen.onOpenFailure(failure::set);
    provider.sendError = new AssertionError("boom");

    var thrown = assertThrows(AssertionError.class, screen::open);
    assertEquals("boom", thrown.getMessage());
    assertNull(failure.get(), "fatal errors must not trigger the open-failure fallback");
    assertFalse(screen.isOpen());
  }

  @Test
  void linkageErrorDuringSendFailsOpenWithoutThrowing() {
    var player = createPlayer();
    var screen = screen(player, 0L);
    var failure = new AtomicReference<Throwable>();
    screen.onOpenFailure(failure::set);
    provider.sendError = new LinkageError("no cumulus");

    screen.open();
    assertNotNull(failure.get(), "isolated linkage errors still reach the open-failure fallback");
    assertFalse(screen.isOpen());
  }

  @Test
  void fatalErrorFromSchedulerPropagates() {
    var scheduler = mock(EntityScheduler.class);
    when(scheduler.runDelayed(any(), any(), any(), anyLong()))
        .thenThrow(new AssertionError("scheduler retired"));
    var player = mock(Player.class);
    when(player.getScheduler()).thenReturn(scheduler);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    when(player.getName()).thenReturn("P");
    var screen = screen(player, 2L);
    var failure = new AtomicReference<Throwable>();
    screen.onOpenFailure(failure::set);

    var thrown = assertThrows(AssertionError.class, screen::open);
    assertEquals("scheduler retired", thrown.getMessage());
    assertNull(failure.get());
    assertFalse(screen.isOpen());
  }

  @Test
  void delayedFatalErrorDuringSendNotifiesOpenFailureAndPropagates() {
    var scheduler = mock(EntityScheduler.class);
    var delayedTask = new AtomicReference<Consumer<ScheduledTask>>();
    when(scheduler.runDelayed(any(), any(), any(), anyLong()))
        .thenAnswer(
            inv -> {
              delayedTask.set(inv.getArgument(1));
              return mock(ScheduledTask.class);
            });
    var player = mock(Player.class);
    when(player.getScheduler()).thenReturn(scheduler);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    when(player.getName()).thenReturn("P");
    provider.sendError = new AssertionError("delayed boom");
    var screen = screen(player, 2L);
    var failure = new AtomicReference<Throwable>();
    screen.onOpenFailure(failure::set);

    screen.open();
    assertEquals(0, provider.sendCount, "delayed send must not fire during open()");
    assertNotNull(delayedTask.get());

    // The scheduled task runs outside open()'s stack frame: the Error must still reach
    // onOpenFailure so the owner can tear down, then propagate out of the task.
    var thrown =
        assertThrows(
            AssertionError.class, () -> delayedTask.get().accept(mock(ScheduledTask.class)));
    assertEquals("delayed boom", thrown.getMessage());
    assertSame(thrown, failure.get(), "onOpenFailure must receive the exact fatal Error");
    assertFalse(screen.isOpen());
  }

  private static final class FakeProvider implements BedrockFormProvider {
    boolean supportsResult = true;
    boolean sendResult = true;
    Error sendError;
    int sendCount;
    int closeCount;
    TextInputForm lastForm;
    Consumer<String> onSubmit;
    Runnable onClose;
    Consumer<Player> onSend;

    @Override
    public boolean supports(Player player) {
      return supportsResult;
    }

    @Override
    public boolean sendTextInputForm(
        Player player, TextInputForm form, Consumer<String> onSubmit, Runnable onClose) {
      sendCount++;
      lastForm = form;
      this.onSubmit = onSubmit;
      this.onClose = onClose;
      if (sendError != null) throw sendError;
      if (onSend != null) onSend.accept(player);
      return sendResult;
    }

    @Override
    public void closeForm(Player player) {
      closeCount++;
    }

    void submit(String value) {
      onSubmit.accept(value);
    }

    void dismiss() {
      onClose.run();
    }
  }
}

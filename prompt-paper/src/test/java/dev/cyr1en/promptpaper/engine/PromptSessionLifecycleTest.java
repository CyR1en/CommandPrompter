package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptcore.TitleConfig;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.command.ReloadCommand;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.TitleWrapperScreen;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenResult;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PromptSessionLifecycleTest extends MockBukkitTest {

  private PromptEngine engine;
  private PromptFactory factory;
  private ScreenManager screenManager;

  @BeforeEach
  void setUp() {
    promptConfig = org.mockito.Mockito.mock(dev.cyr1en.promptpaper.config.PromptConfig.class);
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    lenient().when(promptConfig.textCancelMessage()).thenReturn("");
    lenient().when(promptConfig.textCancelHoverMessage()).thenReturn("");
    when(configLoader.getPromptConfig()).thenReturn(promptConfig);

    engine = new PromptEngine(plugin, scheduler);
    factory = new PromptFactory(plugin);
    screenManager = new ScreenManager(plugin, engine, factory, scheduler);
  }

  @Test
  void doubleCallbackExecutionDispatchesCommandExactlyOnce() {
    var player = createPlayer("AtomicUser");
    var primaryDispatches = new AtomicInteger(0);
    var pcmDispatches = new AtomicInteger(0);

    server
        .getCommandMap()
        .register(
            "give",
            "minecraft",
            new Command("give") {
              @Override
              public boolean execute(CommandSender sender, String commandLabel, String[] args) {
                primaryDispatches.incrementAndGet();
                return true;
              }
            });
    server
        .getCommandMap()
        .register(
            "log",
            "minecraft",
            new Command("log") {
              @Override
              public boolean execute(CommandSender sender, String commandLabel, String[] args) {
                pcmDispatches.incrementAndGet();
                return true;
              }
            });

    screenManager.startSession(player, "give AtomicUser <item> <!log {0}>");
    assertTrue(engine.hasActiveSession(player));

    // Invoke chat input twice simulating duplicate racing callbacks
    screenManager.handleChatInput(player, "diamond");
    screenManager.handleChatInput(player, "gold");

    assertFalse(engine.hasActiveSession(player));
    assertEquals(1, primaryDispatches.get(), "Primary command must be dispatched exactly once");
    assertEquals(1, pcmDispatches.get(), "PCM must be dispatched exactly once");
  }

  @Test
  void timeoutAndCallbackRaceYieldsExactlyOneCancellationAndPcm() throws Exception {
    var player = createPlayer("RaceUser");
    var cancelPcmDispatches = new AtomicInteger(0);

    server
        .getCommandMap()
        .register(
            "audit",
            "minecraft",
            new Command("audit") {
              @Override
              public boolean execute(CommandSender sender, String commandLabel, String[] args) {
                cancelPcmDispatches.incrementAndGet();
                return true;
              }
            });

    when(config.promptTimeout()).thenReturn(1);
    screenManager.startSession(player, "cmd <test> <!!audit cancelled>");
    assertTrue(engine.hasActiveSession(player));

    // Let the timeout fire, then race a manual cancel and a late answer against it.
    performTicks(25);
    assertFalse(engine.hasActiveSession(player), "the timeout must have torn the session down");
    screenManager.cancelAll(player, false);
    screenManager.handleChatInput(player, "late answer");
    performTicks(5);

    assertFalse(engine.hasActiveSession(player));
    assertEquals(1, cancelPcmDispatches.get(), "Cancel PCM must be dispatched exactly once");
  }

  /**
   * Teardown closes the screen before it runs the on-cancel actions (so an action may open a new
   * menu), but it unlinks the screen first: a cancel result that close() fires synchronously, as an
   * inventory close event would, is discarded as stale instead of cancelling the session twice.
   */
  @Test
  void resultFiredByTeardownCloseIsDiscardedAndCancelRunsOnce() {
    var player = createPlayer("CloseGuardUser");
    var programmaticCloseInvoked = new AtomicBoolean(false);
    var hasActiveScreenDuringClose = new AtomicBoolean(true);
    var cancelPcmCount = new AtomicInteger(0);

    server
        .getCommandMap()
        .register(
            "oncancel",
            "minecraft",
            new Command("oncancel") {
              @Override
              public boolean execute(CommandSender sender, String commandLabel, String[] args) {
                cancelPcmCount.incrementAndGet();
                return true;
              }
            });

    var customScreen =
        new InputScreen() {
          private Consumer<ScreenResult> callback;
          private boolean open;

          @Override
          public void open() {
            open = true;
          }

          @Override
          public void close() {
            programmaticCloseInvoked.set(true);
            open = false;
            hasActiveScreenDuringClose.set(screenManager.hasActiveScreen(player));

            // Simulates an inventory close event firing synchronously during programmatic close
            if (callback != null) {
              callback.accept(ScreenResult.cancel(CancelReason.GUI_EXIT));
            }
          }

          @Override
          public boolean isOpen() {
            return open;
          }

          @Override
          public void onResult(Consumer<ScreenResult> callback) {
            this.callback = callback;
          }
        };
    screenManager =
        new ScreenManager(plugin, engine, factory, scheduler, (p, t, c) -> customScreen);

    screenManager.startSession(player, "cmd <test> <!!oncancel cancelled>");
    assertTrue(engine.hasActiveSession(player));

    // Teardown
    screenManager.cancelAll(player, false);

    assertTrue(programmaticCloseInvoked.get(), "screen.close() must be invoked");
    assertFalse(
        hasActiveScreenDuringClose.get(),
        "The attempt must already be unlinked during screen.close()");
    assertFalse(engine.hasActiveSession(player));
    assertEquals(1, cancelPcmCount.get(), "Cancel PCM must execute exactly once");
  }

  @Test
  void oldSessionStaleCallbackNeverMatchesNewSessionAba() {
    var player = createPlayer("AbaSessionUser");
    screenManager =
        new ScreenManager(plugin, engine, factory, scheduler, (p, t, c) -> new CallbackScreen());
    screenManager.startSession(player, "cmd <first>");
    var session1 = engine.getSession(player).orElseThrow();
    long inc1 = session1.incarnation();
    long gen1 = session1.generation();

    // Complete session 1
    var first = CallbackScreen.current(screenManager, player);
    first.deliver(ScreenResult.answer("ans1"));
    assertFalse(engine.hasActiveSession(player));

    // Start session 2 for the same player
    screenManager.startSession(player, "cmd <second>");
    var session2 = engine.getSession(player).orElseThrow();
    long inc2 = session2.incarnation();
    long gen2 = session2.generation();

    assertNotEquals(inc1, inc2, "New session must receive a distinct monotonic incarnation");
    assertEquals(0L, gen1, "Both sessions start at generation 0");
    assertEquals(0L, gen2, "Both sessions start at generation 0");

    // Stale callback from session 1 arrives
    first.deliver(ScreenResult.answer("stale_ans"));

    // Assert session 2 was NOT modified or completed by stale callback from session 1
    var currentSession = engine.getSession(player).orElseThrow();
    assertEquals(inc2, currentSession.incarnation());
    assertEquals(0L, currentSession.generation());
    assertTrue(currentSession.isActive());
    assertEquals(List.of(), currentSession.answers());
  }

  @Test
  void validationRetryScreenAttemptTokenDiscardsOldScreenCallbackAba() {
    var player = createPlayer("AbaScreenUser");
    screenManager =
        new ScreenManager(plugin, engine, factory, scheduler, (p, t, c) -> new CallbackScreen());
    // Tag with INTEGER validation: only valid integers will be accepted
    screenManager.startSession(player, "cmd <amount -int>");
    var session = engine.getSession(player).orElseThrow();
    assertEquals(0L, session.generation());

    // Attempt 1: submit non-integer string -> validation fails, showPrompt re-shows prompt (creates
    // attempt 2)
    var first = CallbackScreen.current(screenManager, player);
    first.deliver(ScreenResult.answer("invalid_number"));

    // Session generation is still 0 (not advanced because validation failed)
    var sessionAfterFailedValidation = engine.getSession(player).orElseThrow();
    assertEquals(0L, sessionAfterFailedValidation.generation());
    assertTrue(sessionAfterFailedValidation.isActive());

    var second = CallbackScreen.current(screenManager, player);
    assertNotSame(first, second);
    first.deliver(ScreenResult.answer("123"));
    first.fail(new IllegalStateException("late failure"));

    var sessionStillAwaiting = engine.getSession(player).orElseThrow();
    assertEquals(0L, sessionStillAwaiting.generation());
    assertTrue(sessionStillAwaiting.isActive());

    second.deliver(ScreenResult.answer("456"));

    // Session is completed with attempt 2 answer
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void anOpenExceptionAfterAnInlineAnswerCannotCancelTheNextPrompt() {
    var first =
        new CallbackScreen() {
          @Override
          public void open() {
            deliver(ScreenResult.answer("ok"));
            throw new IllegalStateException("old screen threw after answering");
          }
        };
    var second = new CallbackScreen();
    var player = createPlayer();
    var manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, tag, context) -> tag.displayText().equals("first") ? first : second);

    manager.startSession(player, "cmd <first> <second -timeout:1>");
    assertSame(second, manager.getActiveScreen(player));
    assertEquals(List.of("ok"), engine.getSession(player).orElseThrow().answers());
    performTicks(20);
    assertFalse(second.isOpen());
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void aRefusedTimeoutDiscardsTheSessionWithoutOpeningOrClosingTheScreen() {
    var player = spy(createPlayer());
    doReturn(mock(EntityScheduler.class)).when(player).getScheduler();
    var screen = mock(InputScreen.class);
    var manager = new ScreenManager(plugin, engine, factory, scheduler, (p, t, c) -> screen);

    manager.startSession(player, "cmd <first -timeout:1>");

    verify(screen, never()).open();
    verify(screen, never()).close();
    assertFalse(manager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  private record Pending(Runnable task, Runnable retired) {}

  @Test
  void cancelledTitleCannotOpenItsDelegateOrRetireANewerScreen() {
    var queue = new ArrayList<Pending>();
    var player = spy(createPlayer());
    var entity = mock(EntityScheduler.class);
    doReturn(entity).when(player).getScheduler();
    when(entity.runDelayed(eq(plugin), any(), any(), anyLong()))
        .thenAnswer(
            call -> {
              Consumer<ScheduledTask> callback = call.getArgument(1);
              var task = mock(ScheduledTask.class);
              queue.add(new Pending(() -> callback.accept(task), call.getArgument(2)));
              return task;
            });
    var delegate = mock(InputScreen.class);
    var title =
        new TitleWrapperScreen(
            delegate, new TitleConfig("Title", null, 10), player, scheduler, plugin);
    var next = new CallbackScreen();
    var manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, tag, context) -> tag.displayText().equals("old") ? title : next);
    when(plugin.getScreenManager()).thenReturn(manager);
    manager.startSession(player, "cmd <old>");
    assertEquals(1, queue.size(), "the title opens before the answer timer starts");
    manager.cancelAll(player, false);
    manager.startSession(player, "cmd <new -timeout:5>");
    assertSame(next, manager.getActiveScreen(player));

    queue.getFirst().task().run();
    queue.getFirst().retired().run();

    verify(delegate, never()).open();
    assertSame(next, manager.getActiveScreen(player));
    assertTrue(engine.hasActiveSession(player));
    assertEquals(2, queue.size());
    queue.getLast().task().run();
    assertFalse(next.isOpen());
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void queuedResultsAndRetirementsCannotAffectASessionStartedAfterReload() {
    var queue = new ArrayList<Pending>();
    var player = createPlayer();
    var manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, t, c) -> new CallbackScreen(),
            p -> (task, retired) -> queue.add(new Pending(task, retired)));
    when(plugin.getEngine()).thenReturn(engine);
    when(plugin.getScreenManager()).thenReturn(manager);
    when(configLoader.prepareReload())
        .thenReturn(new PaperConfigLoader.PreparedReload(config, promptConfig, i18n, validators));

    manager.startSession(player, "cmd <old>");
    var old = CallbackScreen.current(manager, player);
    old.deliver(ScreenResult.answer("late"));
    old.fail(new IllegalStateException("late open failure"));
    assertEquals(2, queue.size());
    assertTrue(engine.hasActiveSession(player));

    new ReloadCommand(plugin).executeReload(server.getConsoleSender());
    assertFalse(engine.hasActiveSession(player));
    assertFalse(manager.hasActiveScreen(player));
    manager.startSession(player, "cmd <new -timeout:1>");
    var current = CallbackScreen.current(manager, player);

    queue.getFirst().task().run();
    queue.getLast().retired().run();
    assertSame(current, manager.getActiveScreen(player));
    assertEquals(List.of(), engine.getSession(player).orElseThrow().answers());
    performTicks(20);
    assertFalse(current.isOpen());
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void queuedDuplicateAndOpenFailureAfterAcceptedAnswerCannotConsumeAnotherRow() {
    var queue = new ArrayList<Pending>();
    var player = createPlayer();
    var manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, t, c) -> new CallbackScreen(),
            p -> (task, retired) -> queue.add(new Pending(task, retired)));
    manager.startSession(player, "cmd <first> <second>");
    var first = CallbackScreen.current(manager, player);
    first.deliver(ScreenResult.answer("one"));
    first.deliver(ScreenResult.answer("duplicate"));
    first.fail(new IllegalStateException("late open failure"));

    assertEquals(List.of(), engine.getSession(player).orElseThrow().answers());
    assertEquals(3, queue.size());
    queue.forEach(work -> work.task().run());

    assertEquals(List.of("one"), engine.getSession(player).orElseThrow().answers());
    assertNotSame(first, manager.getActiveScreen(player));
    assertTrue(manager.hasActiveScreen(player));
  }

  @Test
  void disableOnAnotherRegionRetiresWithoutCallingScreenClose() {
    var player = createPlayer();
    var screen = mock(InputScreen.class);
    var manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, t, c) -> screen,
            p ->
                dev.cyr1en.promptpaper.custom.PlayerExecutor.forPlayer(
                    plugin, p, ignored -> false));
    manager.startSession(player, "cmd <first>");
    assertTrue(manager.hasActiveScreen(player));
    when(plugin.isEnabled()).thenReturn(false);

    manager.teardownBuiltInScreens();

    verify(screen, never()).close();
    assertFalse(manager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }
}

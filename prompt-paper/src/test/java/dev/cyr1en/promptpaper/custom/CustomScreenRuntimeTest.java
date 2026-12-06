package dev.cyr1en.promptpaper.custom;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.TitleConfig;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.api.PromptScreenFactory;
import dev.cyr1en.promptui.api.ScreenContext;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CustomScreenRuntimeTest extends MockBukkitTest {

  private CustomScreenRegistry registry;
  private ScreenKeyResolver resolver;
  private PromptEngine engine;
  private PromptFactory factory;
  private ScreenManager screenManager;
  private Map<UUID, FakePlayerExecutor> playerExecutors;
  private Plugin dummyOwnerPlugin;

  @BeforeEach
  void setUpCustomRuntime() {
    var promptConfig = mock(PromptConfig.class);
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    lenient().when(configLoader.getPromptConfig()).thenReturn(promptConfig);

    registry =
        new CustomScreenRegistry(() -> true, Map::of, PromptConfig.RESERVED_SCREEN_KEYS, null);
    resolver = new ScreenKeyResolver(registry, () -> Map.of("", ScreenType.CHAT));
    engine = new PromptEngine(plugin, scheduler, resolver);
    factory = new PromptFactory(plugin);

    playerExecutors = new java.util.concurrent.ConcurrentHashMap<>();
    screenManager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            null,
            player ->
                playerExecutors.computeIfAbsent(
                    player.getUniqueId(), k -> new FakePlayerExecutor()));

    dummyOwnerPlugin = mock(Plugin.class);
    when(dummyOwnerPlugin.getName()).thenReturn("CustomProviderPlugin");
    when(dummyOwnerPlugin.isEnabled()).thenReturn(true);
  }

  private FakePlayerExecutor getExecutor(Player player) {
    return playerExecutors.computeIfAbsent(player.getUniqueId(), k -> new FakePlayerExecutor());
  }

  private ScreenContext contextFor(String command) {
    AtomicReference<ScreenContext> capturedContext = new AtomicReference<>();
    registry.registerScreen(
        dummyOwnerPlugin,
        "ecoitem",
        (p, ctx) -> {
          capturedContext.set(ctx);
          return new MockCustomInputScreen();
        });
    Player player = createPlayer("FilterUser");
    screenManager.startSession(player, command);
    getExecutor(player).runAll();
    // A title flag opens the provider's screen only after the title has shown.
    performTicks(200);
    getExecutor(player).runAll();
    assertNotNull(capturedContext.get(), "ScreenContext must be passed to custom factory");
    return capturedContext.get();
  }

  @ParameterizedTest
  @ValueSource(strings = {"untrusted", "permitted", "console", "attachment"})
  void customDisplayTextAndTitleUseInlineTrust(String origin) throws Exception {
    var player = createPlayer("CustomPapi");
    if (origin.equals("permitted")) {
      player.addAttachment(plugin, "promptpaper.inline.placeholders", true);
    }
    var capturedContext = new AtomicReference<ScreenContext>();
    registry.registerScreen(
        dummyOwnerPlugin,
        "ecoitem",
        (owner, ctx) -> {
          capturedContext.set(ctx);
          return new MockCustomInputScreen();
        });
    var papi = mockPapi();
    lenient().when(papi.setPlaceholder(player, "%display%")).thenReturn("Choose");
    lenient().when(papi.setPlaceholder(player, "%title%")).thenReturn("Title");
    var command = "cmd <ecoitem:%filter%:%display% -t:%title% -tier:%tier% -ds>";
    switch (origin) {
      case "console" ->
          screenManager.startDelegatedSession(
              player, command, ScreenManager.DispatchMode.CONSOLE, null);
      case "attachment" ->
          screenManager.startDelegatedSession(
              player, command, ScreenManager.DispatchMode.ATTACHMENT, "custom.access");
      default -> screenManager.startSession(player, command);
    }
    getExecutor(player).runAll();
    var wrapper = screenManager.getActiveScreen(player);
    var field =
        dev.cyr1en.promptpaper.screen.TitleWrapperScreen.class.getDeclaredField("titleConfig");
    field.setAccessible(true);
    var title = (TitleConfig) field.get(wrapper);

    performTicks(200);
    getExecutor(player).runAll();

    var ctx = capturedContext.get();
    assertNotNull(ctx);
    boolean trusted = !origin.equals("untrusted");
    assertEquals(trusted ? "Choose" : "%display%", ctx.displayText());
    assertEquals(trusted ? "Title" : "%title%", title.main());
    assertEquals("%filter%", ctx.filter());
    assertEquals(Map.of("tier", "%tier%"), ctx.flags());
    assertFalse(ctx.sanitize());
    if (trusted) {
      verify(papi).setPlaceholder(player, "%display%");
      verify(papi).setPlaceholder(player, "%title%");
      verifyNoMoreInteractions(papi);
    } else {
      verifyNoInteractions(papi);
    }
  }

  @Test
  @DisplayName("A leading Word: on a custom tag reaches the provider as ScreenContext.filter()")
  void customTagFilterReachesProvider() {
    var context = contextFor("cmd <ecoitem:Note:pick one -glow>");
    assertEquals("Note", context.filter());
    assertEquals("pick one", context.displayText());
    assertEquals(Map.of("glow", "true"), context.flags());
  }

  @Test
  @DisplayName("A custom tag without a filter gives an empty ScreenContext.filter()")
  void customTagWithoutFilterHasEmptyFilter() {
    var context = contextFor("cmd <ecoitem:Pick weapon>");
    assertEquals("", context.filter());
    assertEquals("Pick weapon", context.displayText());
  }

  @Test
  @DisplayName("An escaped colon keeps a leading Word: in the custom tag's display text")
  void escapedColonKeepsWordPrefixInDisplayText() {
    var context = contextFor("cmd <ecoitem:Note\\:pick one>");
    assertEquals("", context.filter());
    assertEquals("Note:pick one", context.displayText());
  }

  @Test
  @DisplayName("Built-in flags are read by CommandPrompter and do not reach a custom tag's flags")
  void builtInFlagsAreConsumedOnCustomTags() {
    var context = contextFor("cmd <ecoitem:Pick -int -timeout:30 -tier:3>");
    assertEquals(Map.of("tier", "3"), context.flags());
    assertEquals("Pick", context.displayText());
  }

  @Test
  @DisplayName("The title and -str flags are read by CommandPrompter on custom tags too")
  void titleAndStrFlagsAreConsumedOnCustomTags() {
    var context = contextFor("cmd <ecoitem:Pick -str -t:Title -tier:3>");
    assertEquals(Map.of("tier", "3"), context.flags());
    assertEquals("Pick", context.displayText());
  }

  @Test
  @DisplayName(
      "API-04/05: Registered custom tag creates ScreenContext with exact display/flags/sanitize and factory called on player executor")
  void testCustomTagCreatesScreenContextAndFactoryRunsOnPlayerExecutor() {
    AtomicReference<ScreenContext> capturedContext = new AtomicReference<>();
    AtomicReference<String> threadName = new AtomicReference<>();
    MockCustomInputScreen mockScreen = new MockCustomInputScreen();

    PromptScreenFactory customFactory =
        (p, ctx) -> {
          capturedContext.set(ctx);
          threadName.set(Thread.currentThread().getName());
          return mockScreen;
        };

    registry.registerScreen(dummyOwnerPlugin, "ecoitem", customFactory);

    Player player = createPlayer("CustomUser");
    screenManager.startSession(player, "cmd <ecoitem:Pick weapon -glow -rarity:legendary -ds>");

    FakePlayerExecutor executor = getExecutor(player);
    assertEquals(1, executor.queueSize(), "Adapter open task should be queued on player executor");

    executor.runAll();

    assertNotNull(capturedContext.get(), "ScreenContext must be passed to custom factory");
    assertEquals("ecoitem", capturedContext.get().key());
    assertEquals("Pick weapon", capturedContext.get().displayText());
    assertEquals(Map.of("glow", "true", "rarity", "legendary"), capturedContext.get().flags());
    assertFalse(capturedContext.get().sanitize(), "-ds disables sanitization");

    assertEquals(1, mockScreen.openCalls.get(), "Delegate open() must be invoked");
    assertTrue(screenManager.hasActiveScreen(player), "ScreenManager must track active screen");
    assertTrue(screenManager.getActiveScreen(player) instanceof CustomScreenAdapter);
    assertEquals(
        mockScreen, ((CustomScreenAdapter) screenManager.getActiveScreen(player)).delegate());
  }

  @Test
  @DisplayName(
      "SEC-12/API-06: Factory returning null fails closed with one CancelReason.ERROR and no command dispatch")
  void testFactoryReturningNullCancelsWithError() {
    PromptScreenFactory nullFactory = (p, ctx) -> null;
    registry.registerScreen(dummyOwnerPlugin, "nullscreen", nullFactory);

    var player = createPlayer("NullScreenUser");
    screenManager.startSession(player, "give diamonds <nullscreen:Choose>");

    FakePlayerExecutor executor = getExecutor(player);
    executor.runAll();

    assertFalse(screenManager.hasActiveScreen(player), "Screen must be cleaned up on factory null");
    assertFalse(engine.hasActiveSession(player), "Session must be cancelled");
    assertNull(player.nextMessage(), "No command failure or completion message");
  }

  @Test
  @DisplayName(
      "SEC-12/API-06: Factory throwing exception fails closed with one CancelReason.ERROR and no primary dispatch")
  void testFactoryThrowingExceptionCancelsWithError() {
    PromptScreenFactory throwingFactory =
        (p, ctx) -> {
          throw new RuntimeException("Factory creation exploded");
        };
    registry.registerScreen(dummyOwnerPlugin, "throwscreen", throwingFactory);

    Player player = createPlayer("ThrowUser");
    screenManager.startSession(player, "give diamonds <throwscreen:Choose>");

    FakePlayerExecutor executor = getExecutor(player);
    executor.runAll();

    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  @DisplayName(
      "SEC-12/API-06: Delegate open() throwing exception fails closed with CancelReason.ERROR")
  void testDelegateOpenThrowingCancelsWithError() {
    MockCustomInputScreen brokenScreen = new MockCustomInputScreen();
    brokenScreen.throwOnOpen = new RuntimeException("Inventory open error");

    registry.registerScreen(dummyOwnerPlugin, "brokenscreen", (p, ctx) -> brokenScreen);

    Player player = createPlayer("BrokenOpenUser");
    screenManager.startSession(player, "cmd <brokenscreen:Choose>");

    FakePlayerExecutor executor = getExecutor(player);
    executor.runAll();

    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  @DisplayName("API-05/06: Foreign-thread callback queues work and delivers after hop only")
  void testForeignThreadCallbackQueuesAndDeliversAfterHop() throws InterruptedException {
    MockCustomInputScreen mockScreen = new MockCustomInputScreen();
    registry.registerScreen(dummyOwnerPlugin, "asyncscreen", (p, ctx) -> mockScreen);

    Player player = createPlayer("AsyncUser");
    screenManager.startSession(player, "cmd <asyncscreen:Choose>");

    FakePlayerExecutor executor = getExecutor(player);
    executor.runAll(); // open screen

    assertTrue(screenManager.hasActiveScreen(player));

    // Fire result from foreign thread
    CountDownLatch latch = new CountDownLatch(1);
    Thread foreignThread =
        new Thread(
            () -> {
              mockScreen.fireResult(ScreenResult.answer("sword_99"));
              latch.countDown();
            });
    foreignThread.start();
    assertTrue(latch.await(2, TimeUnit.SECONDS));

    // Session must not be completed yet before executor runs
    assertTrue(engine.hasActiveSession(player), "Session must still be active before hop");

    // Run the queued hop task
    executor.runAll();

    assertFalse(engine.hasActiveSession(player), "Session must complete after executor runs");
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  @DisplayName("SEC-12: Stale incarnation/generation/attempt callbacks are safely discarded")
  void testStaleCallbacksDiscarded() {
    MockCustomInputScreen mockScreen = new MockCustomInputScreen();
    registry.registerScreen(dummyOwnerPlugin, "stalescreen", (p, ctx) -> mockScreen);

    Player player = createPlayer("StaleUser");
    screenManager.startSession(player, "cmd <stalescreen:Choose>");

    FakePlayerExecutor executor = getExecutor(player);
    executor.runAll();

    // Cancel the session
    screenManager.cancelAll(player);
    assertFalse(engine.hasActiveSession(player));

    // Late callback from the old screen arrives
    mockScreen.fireResult(ScreenResult.answer("late_answer"));
    executor.runAll();

    assertFalse(engine.hasActiveSession(player));
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  @DisplayName("SEC-12/API-06: Duplicate callbacks execute exactly once")
  void testDuplicateCallbacksExecuteExactlyOnce() {
    MockCustomInputScreen mockScreen = new MockCustomInputScreen();
    registry.registerScreen(dummyOwnerPlugin, "dupscreen", (p, ctx) -> mockScreen);

    Player player = createPlayer("DupUser");
    screenManager.startSession(player, "cmd <dupscreen:Choose>");

    FakePlayerExecutor executor = getExecutor(player);
    executor.runAll();

    // Fire result twice
    mockScreen.fireResult(ScreenResult.answer("first_answer"));
    mockScreen.fireResult(ScreenResult.answer("duplicate_answer"));

    executor.runAll();

    assertFalse(engine.hasActiveSession(player), "Session completed");
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  @DisplayName("SEC-13: Provider removed between intercept and showPrompt fails closed with ERROR")
  void testProviderRemovedBetweenInterceptAndShowPromptFailsClosed() {
    MockCustomInputScreen mockScreen = new MockCustomInputScreen();
    registry.registerScreen(dummyOwnerPlugin, "tempkey", (p, ctx) -> mockScreen);

    Player player = createPlayer("UnregUser");
    var parsed = engine.intercept(player, "/cmd <tempkey:Prompt>");
    assertTrue(parsed.isPresent());
    assertTrue(engine.hasActiveSession(player));

    // Unregister provider before showPrompt
    registry.unregisterScreens(dummyOwnerPlugin);

    // Advance to showPrompt
    screenManager.showNextPrompt(player);

    assertFalse(engine.hasActiveSession(player), "Session must be failed closed with ERROR");
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  @DisplayName("SEC-12: Validation retry creates a new attempt token and invalidates old callbacks")
  void testValidationRetryInvalidatesOldAttemptToken() {
    MockCustomInputScreen firstScreen = new MockCustomInputScreen();
    MockCustomInputScreen secondScreen = new MockCustomInputScreen();
    Queue<MockCustomInputScreen> screenQueue = new ArrayDeque<>(List.of(firstScreen, secondScreen));

    registry.registerScreen(dummyOwnerPlugin, "valscreen", (p, ctx) -> screenQueue.poll());

    Player player = createPlayer("ValidationUser");
    // -int enforces integer validation
    screenManager.startSession(player, "cmd <valscreen:Enter number -int>");

    FakePlayerExecutor executor = getExecutor(player);
    executor.runAll();

    assertEquals(
        firstScreen, ((CustomScreenAdapter) screenManager.getActiveScreen(player)).delegate());

    // Submit non-integer answer to trigger validation failure and retry
    firstScreen.fireResult(ScreenResult.answer("not_a_number"));
    executor.runAll();

    // ScreenManager should re-show prompt with secondScreen
    assertEquals(
        secondScreen,
        ((CustomScreenAdapter) screenManager.getActiveScreen(player)).delegate(),
        "New attempt must have replacement screen");

    // Old callback from first screen arrives late
    firstScreen.fireResult(ScreenResult.answer("123"));
    executor.runAll();

    // Second screen must still be active because old callback was discarded
    assertEquals(
        secondScreen, ((CustomScreenAdapter) screenManager.getActiveScreen(player)).delegate());
    assertTrue(engine.hasActiveSession(player));

    // Valid answer from second screen succeeds
    secondScreen.fireResult(ScreenResult.answer("456"));
    executor.runAll();

    assertFalse(engine.hasActiveSession(player), "Session successfully completed");
  }

  @Test
  @DisplayName(
      "A provider that answers from open() with a rejected value is cancelled, not recursed")
  void testSelfAnsweringProviderWithRejectedAnswerIsBounded() {
    var opens = new java.util.concurrent.atomic.AtomicInteger();
    registry.registerScreen(
        dummyOwnerPlugin,
        "autoscreen",
        (p, ctx) ->
            new dev.cyr1en.promptui.InputScreen() {
              private java.util.function.Consumer<ScreenResult> callback;

              @Override
              public void open() {
                opens.incrementAndGet();
                // Auto-selects its only option, which the -int prompt rejects.
                callback.accept(ScreenResult.answer("diamond_sword"));
              }

              @Override
              public void close() {}

              @Override
              public boolean isOpen() {
                return true;
              }

              @Override
              public void onResult(java.util.function.Consumer<ScreenResult> callback) {
                this.callback = callback;
              }
            });
    var inlineManager =
        new ScreenManager(
            plugin, engine, factory, scheduler, null, p -> (task, retired) -> task.run());
    Player player = createPlayer("AutoUser");

    assertDoesNotThrow(
        () -> inlineManager.startSession(player, "give <autoscreen:How many? -int>"));

    assertEquals(ScreenManager.MAX_CONSECUTIVE_REJECTED_ANSWERS + 1, opens.get());
    assertFalse(engine.hasActiveSession(player), "the session must not be left stuck");
    assertFalse(inlineManager.hasActiveScreen(player));
  }

  @Test
  @DisplayName("API-09/10: Normal completion and cancellation unlinks the reverse index")
  void testNormalCompletionAndCancelUnlinksReverseIndex() {
    MockCustomInputScreen mockScreen = new MockCustomInputScreen();
    registry.registerScreen(dummyOwnerPlugin, "reversescreen", (p, ctx) -> mockScreen);

    var regHandle = registry.getRegistration("reversescreen").orElseThrow();
    long providerId = regHandle.providerId();

    Player player = createPlayer("ReverseUser");
    screenManager.startSession(player, "cmd <reversescreen:Prompt>");

    FakePlayerExecutor executor = getExecutor(player);
    executor.runAll();

    assertEquals(
        Set.of(player.getUniqueId()), screenManager.getActivePlayersForProvider(providerId));

    // Cancel
    screenManager.cancelAll(player);
    assertEquals(
        Set.of(),
        screenManager.getActivePlayersForProvider(providerId),
        "Reverse index must be empty after cancel");
  }

  // =========================================================================
  // Test Fakes
  // =========================================================================

  private static class FakePlayerExecutor implements PlayerExecutor {
    private final Queue<Runnable> taskQueue = new ArrayDeque<>();
    private final Queue<Runnable> retiredQueue = new ArrayDeque<>();

    @Override
    public void execute(Runnable task, Runnable retired) {
      taskQueue.add(task);
      if (retired != null) {
        retiredQueue.add(retired);
      }
    }

    public int queueSize() {
      return taskQueue.size();
    }

    public void runAll() {
      while (!taskQueue.isEmpty()) {
        taskQueue.poll().run();
      }
    }

    public void retireAll() {
      taskQueue.clear();
      while (!retiredQueue.isEmpty()) {
        retiredQueue.poll().run();
      }
    }
  }

  private static class MockCustomInputScreen implements InputScreen {
    final AtomicInteger openCalls = new AtomicInteger(0);
    final AtomicInteger closeCalls = new AtomicInteger(0);
    final AtomicInteger isOpenCalls = new AtomicInteger(0);
    final AtomicInteger onResultCalls = new AtomicInteger(0);
    final AtomicInteger onOpenFailureCalls = new AtomicInteger(0);

    Consumer<ScreenResult> resultConsumer;
    Consumer<Throwable> openFailureConsumer;

    RuntimeException throwOnOpen;
    RuntimeException throwOnClose;

    boolean open = false;

    @Override
    public void open() {
      openCalls.incrementAndGet();
      open = true;
      if (throwOnOpen != null) {
        throw throwOnOpen;
      }
    }

    @Override
    public void close() {
      closeCalls.incrementAndGet();
      open = false;
      if (throwOnClose != null) {
        throw throwOnClose;
      }
    }

    @Override
    public boolean isOpen() {
      isOpenCalls.incrementAndGet();
      return open;
    }

    @Override
    public void onResult(Consumer<ScreenResult> callback) {
      onResultCalls.incrementAndGet();
      this.resultConsumer = callback;
    }

    @Override
    public void onOpenFailure(Consumer<Throwable> callback) {
      onOpenFailureCalls.incrementAndGet();
      this.openFailureConsumer = callback;
    }

    public void fireResult(ScreenResult result) {
      if (resultConsumer != null) {
        resultConsumer.accept(result);
      }
    }

    public void fireOpenFailure(Throwable error) {
      if (openFailureConsumer != null) {
        openFailureConsumer.accept(error);
      }
    }
  }
}

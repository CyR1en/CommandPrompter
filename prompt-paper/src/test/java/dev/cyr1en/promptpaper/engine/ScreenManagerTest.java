package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.dialog.AnswerEncoding;
import dev.cyr1en.promptpaper.screen.dialog.DialogCompletionContext;
import dev.cyr1en.promptpaper.validation.InputValidator;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenResult;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ScreenManagerTest extends MockBukkitTest {

  private PromptEngine engine;
  private PromptFactory factory;
  private ScreenManager screenManager;

  @BeforeEach
  void setUpScreenManager() {
    var promptConfig = org.mockito.Mockito.mock(dev.cyr1en.promptpaper.config.PromptConfig.class);
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    when(configLoader.getPromptConfig()).thenReturn(promptConfig);

    engine = new PromptEngine(plugin, scheduler);
    factory = new PromptFactory(plugin);
    screenManager = new ScreenManager(plugin, engine, factory, scheduler);
  }

  @Test
  void validatorErrorExpandsForThePlayerAndKeepsTheSessionOpen() {
    var player = createPlayer("ValidatorPapi");
    var validator = mock(InputValidator.class);
    var currentConfig = configLoader.getPromptConfig();
    when(currentConfig.hasValidator("deny")).thenReturn(true);
    when(currentConfig.getInputValidator("deny", player, plugin)).thenReturn(validator);
    when(validator.messageOnFail()).thenReturn("%validation_error%");
    var papi = mockPapi();
    when(papi.setPlaceholder(player, "%validation_error%")).thenReturn("Try again, ValidatorPapi");

    screenManager.startSession(player, "cmd <Enter -iv:deny>");
    player.nextMessage();
    screenManager.handleChatInput(player, "%untrusted_answer%");
    performOneTick();

    assertEquals("Try again, ValidatorPapi", player.nextMessage());
    assertTrue(engine.hasActiveSession(player));
    verify(validator).validate("%untrusted_answer%");
    verify(papi).setPlaceholder(player, "%validation_error%");
  }

  @Test
  void startSessionWithNoPromptsDoesNothing() {
    var player = createPlayer();
    screenManager.startSession(player, "cmd no prompts");
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  void startSessionWithPromptsCreatesScreen() {
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasActiveScreen(player));
  }

  @Test
  void reloadGateRejectsSessionBeforeScreenStateIsCreated() {
    var player = createPlayer();
    assertTrue(engine.beginReload());

    screenManager.startSession(player, "cmd <test>");
    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));

    engine.endReload();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasActiveScreen(player));
  }

  @Test
  void reloadGateRejectsDelegatedSessionBeforeScreenStateIsCreated() {
    var player = createPlayer();
    assertTrue(engine.beginReload());

    screenManager.startDelegatedSession(
        player, "cmd <test>", ScreenManager.DispatchMode.CONSOLE, null);

    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
    engine.endReload();
  }

  @Test
  void hasChatScreenReturnsTrueForChatPrompt() {
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasChatScreen(player));
  }

  @Test
  void cancelAllRemovesScreen() {
    when(config.showCancelled()).thenReturn(true);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasActiveScreen(player));
    while (player.nextMessage() != null) {
      // Discard the prompt text before checking that the default path stays silent.
    }
    screenManager.cancelAll(player);
    assertFalse(screenManager.hasActiveScreen(player));
    assertNull(player.nextMessage());
  }

  @Test
  void cancelAllWithNotificationNotifiesPlayerWithActiveSession() {
    when(config.showCancelled()).thenReturn(true);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    while (player.nextMessage() != null) {
      // Discard the prompt text so only cancellation feedback remains to assert.
    }

    screenManager.cancelAll(player, true);

    assertEquals("Prompt cancelled.", player.nextMessage());
    assertNull(player.nextMessage());
    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
    verify(i18n).get(eq("prompt.cancelled"), same(player));
  }

  @Test
  void cancelAllWithNotificationDoesNotNotifyPlayerWithoutActiveSession() {
    when(config.showCancelled()).thenReturn(true);
    var player = createPlayer();

    screenManager.cancelAll(player, true);

    assertNull(player.nextMessage());
  }

  @Test
  void startDelegatedSessionWithoutPromptsDoesNotCreateScreen() {
    var player = createPlayer();
    screenManager.startDelegatedSession(
        player, "cmd no prompts", ScreenManager.DispatchMode.CONSOLE, null);
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  void startDelegatedSessionWithPromptsCreatesScreen() {
    var player = createPlayer();
    screenManager.startDelegatedSession(
        player, "cmd <test>", ScreenManager.DispatchMode.CONSOLE, null);
    assertTrue(screenManager.hasActiveScreen(player));
  }

  @Test
  void onlyDelegatedInlineTagsAreCreatedWithTrustedOrigin() {
    var origins = new java.util.ArrayList<Boolean>();
    var recording =
        new ScreenManager.ScreenCreator() {
          @Override
          public dev.cyr1en.promptui.InputScreen create(
              Player p,
              dev.cyr1en.promptcore.PromptTag tag,
              dev.cyr1en.promptpaper.screen.dialog.DialogCompletionContext context) {
            return factory.createFromTag(p, tag, context);
          }

          @Override
          public dev.cyr1en.promptui.InputScreen create(
              Player p,
              dev.cyr1en.promptcore.PromptTag tag,
              dev.cyr1en.promptpaper.screen.dialog.DialogCompletionContext context,
              boolean trustedOrigin) {
            origins.add(trustedOrigin);
            return factory.createFromTag(p, tag, context, trustedOrigin);
          }
        };
    var manager = new ScreenManager(plugin, engine, factory, scheduler, recording, null);

    manager.startDelegatedSession(
        createPlayer(), "cmd <test>", ScreenManager.DispatchMode.CONSOLE, null);
    manager.startSession(createPlayer(), "cmd <test>");
    manager.startDelegatedSession(
        createPlayer(), "cmd <test>", ScreenManager.DispatchMode.ATTACHMENT, "some.key");

    assertEquals(java.util.List.of(true, false, true), origins);
  }

  @Test
  void delegatedPromptStartsForATargetWithoutPromptpaperUse() {
    when(config.enablePermission()).thenReturn(true);
    var player = createPlayer();
    assertFalse(player.hasPermission("promptpaper.use"));

    screenManager.startDelegatedSession(
        player, "givegems <Amount?>", ScreenManager.DispatchMode.CONSOLE, null);

    assertTrue(engine.hasActiveSession(player));
    assertTrue(screenManager.hasActiveScreen(player));
  }

  @Test
  void playerTypedPromptIsStillRejectedWithoutPromptpaperUse() {
    when(config.enablePermission()).thenReturn(true);
    var player = createPlayer();
    assertFalse(player.hasPermission("promptpaper.use"));

    var result = screenManager.startSession(player, "givegems <Amount?>");

    assertInstanceOf(InterceptResult.RejectedPermission.class, result);
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void delegatedPromptRejectedForAnActiveSessionIsReportedToTheConsole() {
    when(config.enablePermission()).thenReturn(true);
    var logger = org.mockito.Mockito.spy(pluginLogger);
    when(plugin.getPluginLogger()).thenReturn(logger);
    var player = createPlayer();
    screenManager.startDelegatedSession(
        player, "first <One>", ScreenManager.DispatchMode.CONSOLE, null);
    assertTrue(engine.hasActiveSession(player));

    screenManager.startDelegatedSession(
        player, "givegems <Amount?>", ScreenManager.DispatchMode.CONSOLE, null);

    var warnings =
        org.mockito.Mockito.mockingDetails(logger).getInvocations().stream()
            .filter(invocation -> invocation.getMethod().getName().equals("warn"))
            .map(
                invocation ->
                    dev.cyr1en.promptpaper.util.FormatUtil.safeFormat(
                        (String) invocation.getRawArguments()[0],
                        (Object[]) invocation.getRawArguments()[1]))
            .toList();
    assertEquals(1, warnings.size(), warnings.toString());
    assertTrue(warnings.get(0).contains(player.getName()), warnings.get(0));
    assertTrue(warnings.get(0).contains("already has an active prompt"), warnings.get(0));
  }

  @Test
  void handleChatInputProcessesAnswer() {
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasChatScreen(player));
    screenManager.handleChatInput(player, "myValue");
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void integerValidationUsesTheConfiguredSanitization(boolean sanitize) {
    var player = createPlayer();
    var flags = sanitize ? "-int" : "-int -ds";
    screenManager.startSession(player, "cmd <Number " + flags + "> <Next>");

    screenManager.handleChatInput(player, "&a42");

    var session = engine.getSession(player).orElseThrow();
    assertEquals(sanitize ? List.of("42") : List.of(), session.answers());
  }

  @ParameterizedTest
  @ValueSource(strings = {"\uFF16\uFF14", "\u0664\u0662", "+5", "1_000", "2147483648"})
  void integerValidationRejectsWhatCommandParsersCannotRead(String answer) {
    var player = createPlayer();
    screenManager.startSession(player, "give <Amount -int> <Next>");

    screenManager.handleChatInput(player, answer);

    assertEquals(List.of(), engine.getSession(player).orElseThrow().answers());
    verify(i18n).get(eq("validation.invalid_integer"), same(player));
  }

  @ParameterizedTest
  @ValueSource(strings = {"64", "-12", "0"})
  void integerValidationAcceptsAsciiIntegers(String answer) {
    var player = createPlayer();
    screenManager.startSession(player, "give <Amount -int> <Next>");

    screenManager.handleChatInput(player, answer);

    assertEquals(List.of(answer), engine.getSession(player).orElseThrow().answers());
  }

  @ParameterizedTest
  @ValueSource(strings = {"&a", "()", "\u00A7a", ""})
  void delegatedAnswerThatSanitizesToEmptyIsRejected(String answer) {
    var player = createPlayer();
    when(i18n.get(eq("validation.delegated_single_argument"), same(player)))
        .thenReturn(net.kyori.adventure.text.Component.text("Single argument only."));
    screenManager.startDelegatedSession(
        player, "lpx <Group?> 1d <Reason?>", ScreenManager.DispatchMode.CONSOLE, null);

    screenManager.handleChatInput(player, answer);

    assertEquals(List.of(), engine.getSession(player).orElseThrow().answers());
    verify(i18n).get(eq("validation.delegated_single_argument"), same(player));
  }

  @Test
  void delegatedSingleWordAnswerIsAccepted() {
    var player = createPlayer();
    screenManager.startDelegatedSession(
        player, "lpx <Group?> 1d <Reason?>", ScreenManager.DispatchMode.CONSOLE, null);

    screenManager.handleChatInput(player, "&aadmin");

    assertEquals(List.of("admin"), engine.getSession(player).orElseThrow().answers());
  }

  @Test
  void completionWithoutInceptionArtifactsFillsTheCommandFailedPlaceholder() {
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    var session = engine.getSession(player).orElseThrow();
    assertTrue(
        engine.takeInceptionArtifacts(player.getUniqueId(), session.incarnation()).isPresent());

    screenManager.handleChatInput(player, "value");

    verify(i18n)
        .get(
            eq("prompt.error.command_failed"),
            same(player),
            org.mockito.ArgumentMatchers.<dev.cyr1en.promptcore.i18n.Placeholder>argThat(
                placeholder -> placeholder != null && placeholder.key().equals("message")));
  }

  @Test
  void handleChatInputWithoutChatScreenIsNoop() {
    var player = createPlayer();
    screenManager.handleChatInput(player, "value");
    assertFalse(screenManager.hasActiveScreen(player));
  }

  // ========================= TITLE-filter guard =========================

  /**
   * A non-compound tag with filter=title (e.g. {@code <d:title:Prompt>}) is invalid: TITLE is a
   * block-level decoration for compound dialogs, not a standalone input type. The session must be
   * cancelled without opening any screen.
   */
  @Test
  void nonCompoundTitleFilterAbortsSessionAndCreatesNoScreen() {
    var player = createPlayer();
    // <d:title:Prompt> parses to key="d", filter="title", isCompound()=false
    screenManager.startSession(player, "cmd <d:title:Prompt>");
    assertFalse(
        screenManager.hasActiveScreen(player),
        "No screen should be opened for a non-compound TITLE tag");
    assertFalse(
        engine.hasActiveSession(player), "Session must be cancelled when TITLE guard fires");
    verify(i18n).get(eq("prompt.error.invalid_title_filter"), same(player));
  }

  /**
   * A compound tag that contains a title sub-row together with other input kinds is a legitimate
   * dialog configuration. The TITLE guard must not fire for compound tags, so the session proceeds
   * normally (the test maps the {@code d} key to CHAT, so a chat screen opens, which is enough to
   * prove the guard was not triggered).
   */
  @Test
  void compoundTagWithTitleFilterIsAllowedThrough() {
    // Register the "d" key so the factory doesn't drop the tag
    var promptConfig = org.mockito.Mockito.mock(dev.cyr1en.promptpaper.config.PromptConfig.class);
    when(promptConfig.getScreenMappings())
        .thenReturn(
            Map.of(
                "", dev.cyr1en.promptpaper.config.ScreenType.CHAT,
                "d", dev.cyr1en.promptpaper.config.ScreenType.CHAT));
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    when(configLoader.getPromptConfig()).thenReturn(promptConfig);

    engine = new PromptEngine(plugin, scheduler);
    factory = new PromptFactory(plugin);
    screenManager = new ScreenManager(plugin, engine, factory, scheduler);

    var player = createPlayer();
    // Compound: first sub-tag has filter=title, second has filter=text. The "d" key is mapped to
    // CHAT above, so no Paper dialog classes are needed.
    screenManager.startSession(player, "cmd <d:title:Header && d:text:Enter value>");
    // The guard must NOT have fired — session is still alive (screen is open)
    assertTrue(
        screenManager.hasActiveScreen(player),
        "Compound TITLE tag should not be blocked by the non-compound guard");
  }

  @Test
  void handleChatInputWithCancelKeywordCancelsSession() {
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasActiveScreen(player));
    screenManager.handleChatInput(player, "cancel");
    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void handleChatInputWithCancelKeywordCaseInsensitiveAndSpacedCancelsSession() {
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasActiveScreen(player));
    screenManager.handleChatInput(player, "  cAnCeL  ");
    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  // ========================= cancel keyword: typed answers only =========================

  @Test
  void pickedPlayerHeadNamedLikeTheCancelKeywordIsSubmitted() {
    var picker =
        org.mockito.Mockito.mock(dev.cyr1en.promptpaper.screen.playerui.PlayerUIScreen.class);
    var callback = captureResultCallback(picker);
    var manager = new ScreenManager(plugin, engine, factory, scheduler, (p, tag, ctx) -> picker);
    var player = createPlayer();

    manager.startSession(player, "msg <Who?> <Message>");
    callback.get().accept(ScreenResult.answer("Cancel"));

    assertEquals(List.of("Cancel"), engine.getSession(player).orElseThrow().answers());
  }

  @Test
  void clickedTabButtonNamedLikeTheCancelKeywordIsSubmitted() {
    useDialogKeyMapping();
    var dialog = singleAnswerDialog();
    var callback = captureResultCallback(dialog);
    var manager = new ScreenManager(plugin, engine, factory, scheduler, (p, tag, ctx) -> dialog);
    var player = createPlayer();

    manager.startSession(player, "trade <d:tab:Action> <Next>");
    callback.get().accept(ScreenResult.answer("cancel"));

    assertEquals(List.of("cancel"), engine.getSession(player).orElseThrow().answers());
  }

  @Test
  void cancelKeywordTypedIntoADialogTextRowStillCancels() {
    useDialogKeyMapping();
    var dialog = singleAnswerDialog();
    var callback = captureResultCallback(dialog);
    var manager = new ScreenManager(plugin, engine, factory, scheduler, (p, tag, ctx) -> dialog);
    var player = createPlayer();

    manager.startSession(player, "report <d:text:Reason> <Next>");
    callback.get().accept(ScreenResult.answer("cancel"));

    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void multilineDialogTextKeepsTheWordsOnEitherSideOfALineBreakApart() {
    useDialogKeyMapping();
    var dialog = singleAnswerDialog();
    var callback = captureResultCallback(dialog);
    var manager = new ScreenManager(plugin, engine, factory, scheduler, (p, tag, ctx) -> dialog);
    var player = createPlayer();

    manager.startSession(player, "report <d:text[256,4]:Reason> <Next>");
    callback.get().accept(ScreenResult.answer("Griefed my base\nat spawn\r\nyesterday"));

    assertEquals(
        List.of("Griefed my base at spawn yesterday"),
        engine.getSession(player).orElseThrow().answers());
  }

  private void useDialogKeyMapping() {
    var promptConfig = org.mockito.Mockito.mock(dev.cyr1en.promptpaper.config.PromptConfig.class);
    when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("", ScreenType.CHAT, "d", ScreenType.CHAT));
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    when(configLoader.getPromptConfig()).thenReturn(promptConfig);
  }

  private static dev.cyr1en.promptui.DialogScreen singleAnswerDialog() {
    var dialog = org.mockito.Mockito.mock(dev.cyr1en.promptui.DialogScreen.class);
    when(dialog.effectiveAnswerCount()).thenReturn(1);
    return dialog;
  }

  private static AtomicReference<Consumer<ScreenResult>> captureResultCallback(InputScreen screen) {
    var callback = new AtomicReference<Consumer<ScreenResult>>();
    org.mockito.Mockito.doAnswer(
            invocation -> {
              callback.set(invocation.getArgument(0));
              return null;
            })
        .when(screen)
        .onResult(any());
    return callback;
  }

  // ========================= Issue #99: player-context i18n =========================

  /**
   * A blank answer to a {@code -str} (STRING) prompt fails validation; the validation error is sent
   * directly to the player and must use the player as the i18n context.
   */
  @Test
  void blankStringValidationFailureUsesPlayerContext() {
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test -str> please");
    assertTrue(screenManager.hasChatScreen(player));
    while (player.nextMessage() != null) {
      // Discard the prompt text.
    }

    screenManager.handleChatInput(player, "   ");

    verify(i18n).get(eq("validation.invalid_string"), same(player));
    assertTrue(screenManager.hasActiveScreen(player), "failed validation must re-show the prompt");
  }

  /**
   * A non-integer answer to a {@code -int} (INTEGER) prompt fails validation; the validation error
   * must use the player as the i18n context.
   */
  @Test
  void integerValidationFailureUsesPlayerContext() {
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test -int> please");
    assertTrue(screenManager.hasChatScreen(player));
    while (player.nextMessage() != null) {
      // Discard the prompt text.
    }

    screenManager.handleChatInput(player, "not-a-number");

    verify(i18n).get(eq("validation.invalid_integer"), same(player));
    assertTrue(screenManager.hasActiveScreen(player), "failed validation must re-show the prompt");
  }

  @Test
  void answerLengthAtConfiguredMaxIsAccepted() {
    when(config.maxAnswerLength()).thenReturn(256);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasChatScreen(player));

    String answer256 = "a".repeat(256);
    screenManager.handleChatInput(player, answer256);

    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void answerLengthOverConfiguredMaxIsRejectedAndReprompted() {
    when(config.maxAnswerLength()).thenReturn(256);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasChatScreen(player));

    String answer257 = "a".repeat(257);
    screenManager.handleChatInput(player, answer257);

    verify(i18n)
        .get(
            eq("validation.answer_too_long"),
            same(player),
            any(dev.cyr1en.promptcore.i18n.Placeholder[].class));
    assertTrue(screenManager.hasActiveScreen(player), "Session must remain active and reprompt");
    assertTrue(engine.hasActiveSession(player));

    // Subsequent valid input finishes the session
    screenManager.handleChatInput(player, "validInput");
    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void c0CharactersStrippedBeforeAnswerLengthCheck() {
    when(config.maxAnswerLength()).thenReturn(256);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasChatScreen(player));

    // 256 'a's plus 5 C0 control chars = 261 raw chars, 256 clean chars -> accepted
    String rawWithC0 = "a".repeat(256) + "\u0000\u0001\u0002\u0003\u0004";
    screenManager.handleChatInput(player, rawWithC0);

    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void c0CharactersStrippedStillOverMaxIsRejected() {
    when(config.maxAnswerLength()).thenReturn(256);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasChatScreen(player));

    // 257 'a's plus 5 C0 control chars = 262 raw chars, 257 clean chars -> rejected
    String rawWithC0 = "a".repeat(257) + "\u0000\u0001\u0002\u0003\u0004";
    screenManager.handleChatInput(player, rawWithC0);

    verify(i18n)
        .get(
            eq("validation.answer_too_long"),
            same(player),
            any(dev.cyr1en.promptcore.i18n.Placeholder[].class));
    assertTrue(screenManager.hasActiveScreen(player));
    assertTrue(engine.hasActiveSession(player));
  }

  @Test
  void multiPromptAnswerOverLimitIsRejectedAndReprompted() {
    when(config.maxAnswerLength()).thenReturn(10);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <first> <second>");
    assertTrue(screenManager.hasChatScreen(player));

    // First prompt receives answer > 10 chars
    screenManager.handleChatInput(player, "this_is_too_long");
    verify(i18n)
        .get(
            eq("validation.answer_too_long"),
            same(player),
            any(dev.cyr1en.promptcore.i18n.Placeholder[].class));
    assertTrue(screenManager.hasActiveScreen(player));
    assertEquals(0, engine.getSession(player).orElseThrow().currentIndex());

    // First prompt receives valid answer
    screenManager.handleChatInput(player, "valid1");
    assertTrue(screenManager.hasActiveScreen(player));
    assertEquals(1, engine.getSession(player).orElseThrow().currentIndex());

    // Second prompt receives answer > 10 chars
    screenManager.handleChatInput(player, "this_is_also_too_long");
    assertTrue(screenManager.hasActiveScreen(player));
    assertEquals(1, engine.getSession(player).orElseThrow().currentIndex());

    // Second prompt receives valid answer
    screenManager.handleChatInput(player, "valid2");
    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void compoundTagAnswerOverLimitIsRejectedAndReprompted() throws Exception {
    when(config.maxAnswerLength()).thenReturn(10);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <first && second>");
    assertTrue(engine.getSession(player).isPresent());

    // Send compound payload where second answer exceeds maxAnswerLength (10)
    String payload = AnswerEncoding.encode(List.of("short", "this_is_longer_than_10"));
    var handleMethod =
        ScreenManager.class.getDeclaredMethod("handleResult", Player.class, ScreenResult.class);
    handleMethod.setAccessible(true);
    handleMethod.invoke(screenManager, player, ScreenResult.answer(payload));

    verify(i18n)
        .get(
            eq("validation.answer_too_long"),
            same(player),
            any(dev.cyr1en.promptcore.i18n.Placeholder[].class));
    assertTrue(screenManager.hasActiveScreen(player), "Compound over-limit must reprompt");
    assertTrue(engine.hasActiveSession(player));
  }

  /**
   * The timeout feedback is sent directly to the player and must use the player as the i18n
   * context.
   */
  @Test
  void timeoutFeedbackUsesPlayerContext() {
    when(config.promptTimeout()).thenReturn(1);
    when(config.showCancelled()).thenReturn(true);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasActiveScreen(player));
    while (player.nextMessage() != null) {
      // Discard the prompt text.
    }

    performTicks(20);

    verify(i18n).get(eq("prompt.timed_out"), same(player));
    String timedOut = player.nextMessage();
    assertNotNull(timedOut, "the timeout message must be sent");
    assertTrue(timedOut.contains("timed out"), "was: " + timedOut);
    assertNull(player.nextMessage());
    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  // ========================= Issue #90: false dispatch return =========================

  /**
   * Regression for Issue #90: when the ATTACHMENT-mode dispatch's {@code Bukkit.dispatchCommand}
   * returns false (command not found), the temporary permission attachment must be removed
   * immediately.
   */
  @Test
  void falseDispatchReturnRemovesAttachmentImmediately() {
    when(config.getPermissionAttachment("KEY")).thenReturn(new String[] {"perm.old"});
    var player = createPlayer();

    screenManager.startDelegatedSession(
        player, "cmd no prompts", ScreenManager.DispatchMode.ATTACHMENT, "KEY");

    assertFalse(
        player.hasPermission("perm.old"),
        "attachment must be removed immediately after a false dispatch return");
    performTicks(20);
    assertFalse(
        player.hasPermission("perm.old"), "attachment must not linger for the configured delay");
  }

  @Test
  void presetDialogWithTabCompletionBuildsCompletionContext() {
    var mockFactory = org.mockito.Mockito.mock(PromptFactory.class);
    var customScreenManager = new ScreenManager(plugin, engine, mockFactory, scheduler);

    var registry = org.mockito.Mockito.mock(dev.cyr1en.promptpaper.preset.PresetRegistry.class);
    when(plugin.getPresetRegistry()).thenReturn(registry);

    var dt =
        new dev.cyr1en.promptpaper.preset.DialogTypeConfig(
            dev.cyr1en.promptpaper.preset.DialogType.MULTI_ACTION,
            1,
            List.of(),
            dev.cyr1en.promptpaper.preset.ActionsSource.TAB_COMPLETION,
            null,
            null,
            null);
    var base = new dev.cyr1en.promptpaper.preset.DialogBaseConfig(List.of(), List.of());
    var dialog =
        new dev.cyr1en.promptpaper.preset.DialogPrompt(
            "dialog", "my_tab_preset", "Choose", base, dt, true);
    when(registry.getPrompt("my_tab_preset")).thenReturn(java.util.Optional.of(dialog));
    when(registry.getSnapshot())
        .thenReturn(
            new dev.cyr1en.promptpaper.preset.PresetSnapshot(
                java.util.Map.of("my_tab_preset", dialog),
                java.util.Map.of(),
                java.util.Map.of(),
                java.util.Map.of()));

    var dummyScreen = org.mockito.Mockito.mock(dev.cyr1en.promptui.InputScreen.class);
    when(mockFactory.createFromTag(any(Player.class), any(PromptTag.class), any(), eq(false)))
        .thenReturn(dummyScreen);

    var player = createPlayer();
    customScreenManager.startSession(player, "cmd <@my_tab_preset>");

    var captor =
        org.mockito.ArgumentCaptor.forClass(
            dev.cyr1en.promptpaper.screen.dialog.DialogCompletionContext.class);
    verify(mockFactory)
        .createFromTag(eq(player), any(PromptTag.class), captor.capture(), eq(false));

    assertNotNull(captor.getValue());
    assertEquals("cmd ", captor.getValue().partialCommand());
    assertEquals(player, captor.getValue().player());
  }

  @ParameterizedTest
  @ValueSource(strings = {"dialog", "pick"})
  void dialogAliasesBuildTabCompletionContext(String alias) {
    when(configLoader.getPromptConfig().getScreenMappings())
        .thenReturn(Map.of("pick", ScreenType.DIALOG));
    var context = new AtomicReference<DialogCompletionContext>();
    var manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, tag, ctx) -> {
              context.set(ctx);
              return org.mockito.Mockito.mock(InputScreen.class);
            });
    var player = createPlayer();

    manager.startSession(player, "cmd <" + alias + ":tab:Pick>");

    assertNotNull(context.get());
    assertEquals("cmd ", context.get().partialCommand());
  }

  @Test
  void presetDialogWithoutTabCompletionPassesNullContext() {
    var mockFactory = org.mockito.Mockito.mock(PromptFactory.class);
    var customScreenManager = new ScreenManager(plugin, engine, mockFactory, scheduler);

    var registry = org.mockito.Mockito.mock(dev.cyr1en.promptpaper.preset.PresetRegistry.class);
    when(plugin.getPresetRegistry()).thenReturn(registry);

    var dt =
        new dev.cyr1en.promptpaper.preset.DialogTypeConfig(
            dev.cyr1en.promptpaper.preset.DialogType.CONFIRMATION,
            null,
            List.of(),
            null,
            null,
            null,
            null);
    var base = new dev.cyr1en.promptpaper.preset.DialogBaseConfig(List.of(), List.of());
    var dialog =
        new dev.cyr1en.promptpaper.preset.DialogPrompt(
            "dialog", "my_conf_preset", "Choose", base, dt, true);
    when(registry.getPrompt("my_conf_preset")).thenReturn(java.util.Optional.of(dialog));

    var dummyScreen = org.mockito.Mockito.mock(dev.cyr1en.promptui.InputScreen.class);
    when(mockFactory.createFromTag(any(Player.class), any(PromptTag.class), any(), eq(false)))
        .thenReturn(dummyScreen);

    var player = createPlayer();
    customScreenManager.startSession(player, "cmd <@my_conf_preset>");

    var captor =
        org.mockito.ArgumentCaptor.forClass(
            dev.cyr1en.promptpaper.screen.dialog.DialogCompletionContext.class);
    verify(mockFactory)
        .createFromTag(eq(player), any(PromptTag.class), captor.capture(), eq(false));

    assertNull(captor.getValue());
  }

  // ========================= Generation & SEC-13 Tests =========================

  @Test
  void timeoutCancelsWithTimeoutReasonAndDispatchesCancelPCMs() {
    when(config.promptTimeout()).thenReturn(1);
    when(config.showCancelled()).thenReturn(true);
    var player = createPlayer("TimeoutUser");
    screenManager.startSession(player, "cmd <test> <!!cancel_pcm>");
    assertTrue(screenManager.hasActiveScreen(player));

    performTicks(20);

    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
    verify(i18n).get(eq("prompt.timed_out"), same(player));
  }

  private static final long CALLBACK_LIFETIME_TICKS =
      dev.cyr1en.promptpaper.screen.dialog.DialogLifecycle.callbackLifetimeSeconds() * 20L;

  private static InputScreen stubDialogScreen() {
    var dialog = org.mockito.Mockito.mock(dev.cyr1en.promptui.DialogScreen.class);
    when(dialog.isOpen()).thenReturn(true);
    return dialog;
  }

  @Test
  void dialogWithoutTimeoutEndsWhenItsCallbacksExpire() {
    when(config.promptTimeout()).thenReturn(0);
    when(config.showCancelled()).thenReturn(true);
    var dialog = stubDialogScreen();
    var manager = new ScreenManager(plugin, engine, factory, scheduler, (p, tag, ctx) -> dialog);
    var player = createPlayer();
    manager.startSession(player, "cmd <test> <!!cancel_pcm>");

    performTicks(CALLBACK_LIFETIME_TICKS - 1);
    assertTrue(engine.hasActiveSession(player));
    org.mockito.Mockito.verify(dialog, org.mockito.Mockito.never()).close();

    performTicks(1);
    assertFalse(engine.hasActiveSession(player));
    assertFalse(manager.hasActiveScreen(player));
    org.mockito.Mockito.verify(dialog).close();
    verify(i18n).get(eq("prompt.timed_out"), same(player));
  }

  @Test
  void dialogWithATimeoutKeepsIt() {
    when(config.promptTimeout()).thenReturn(0);
    var dialog = stubDialogScreen();
    var manager = new ScreenManager(plugin, engine, factory, scheduler, (p, tag, ctx) -> dialog);
    var player = createPlayer();
    manager.startSession(player, "cmd <test -timeout:1>");

    performTicks(20);
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void confirmationDialogWithoutTimeoutEndsWhenItsCallbacksExpire() {
    when(config.promptTimeout()).thenReturn(0);
    var launcherClosed = new java.util.concurrent.atomic.AtomicBoolean();
    var launcher =
        new dev.cyr1en.promptpaper.screen.confirmation.ConfirmationDialogView.DialogLauncher() {
          @Override
          public void show(Player p, Runnable onConfirm, Runnable onDecline) {}

          @Override
          public void close(Player p) {
            launcherClosed.set(true);
          }
        };
    var manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, tag, ctx) ->
                new dev.cyr1en.promptpaper.screen.confirmation.ConfirmationPromptScreen(
                    new dev.cyr1en.promptpaper.screen.confirmation.ConfirmationDialogView(
                        plugin,
                        p,
                        net.kyori.adventure.text.Component.text("Confirm"),
                        net.kyori.adventure.text.Component.text("Sure?"),
                        net.kyori.adventure.text.Component.text("Yes"),
                        null,
                        net.kyori.adventure.text.Component.text("No"),
                        null,
                        launcher)));
    var player = createPlayer();
    manager.startSession(player, "cmd <test>");

    performTicks(CALLBACK_LIFETIME_TICKS - 1);
    assertTrue(engine.hasActiveSession(player));
    assertFalse(launcherClosed.get());

    performTicks(1);
    assertFalse(engine.hasActiveSession(player));
    assertTrue(launcherClosed.get(), "the client dialog must be closed");
  }

  @Test
  void confirmationThatFellBackFromItsDialogKeepsNoTimeout() {
    when(config.promptTimeout()).thenReturn(0);
    var failingDialog =
        new dev.cyr1en.promptpaper.screen.confirmation.ConfirmationDialogView(
            plugin,
            createPlayer(),
            net.kyori.adventure.text.Component.text("Confirm"),
            net.kyori.adventure.text.Component.text("Sure?"),
            net.kyori.adventure.text.Component.text("Yes"),
            null,
            net.kyori.adventure.text.Component.text("No"),
            null,
            new dev.cyr1en.promptpaper.screen.confirmation.ConfirmationDialogView.DialogLauncher() {
              @Override
              public void show(Player p, Runnable onConfirm, Runnable onDecline) {
                throw new IllegalStateException("no dialogs here");
              }

              @Override
              public void close(Player p) {}
            });
    var fallback =
        org.mockito.Mockito.mock(dev.cyr1en.promptpaper.screen.confirmation.ConfirmationView.class);
    when(fallback.isOpen()).thenReturn(true);
    var manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, tag, ctx) ->
                new dev.cyr1en.promptpaper.screen.confirmation.ConfirmationPromptScreen(
                    failingDialog, fallback));
    var player = createPlayer();
    manager.startSession(player, "cmd <test>");
    performOneTick();
    org.mockito.Mockito.verify(fallback).open(any());

    performTicks(CALLBACK_LIFETIME_TICKS);
    assertTrue(engine.hasActiveSession(player));
  }

  @Test
  void chatPromptWithoutTimeoutStaysOpenPastTheCallbackLifetime() {
    when(config.promptTimeout()).thenReturn(0);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");

    performTicks(CALLBACK_LIFETIME_TICKS + 20);
    assertTrue(engine.hasActiveSession(player));
    assertTrue(screenManager.hasActiveScreen(player));
  }

  @Test
  void tagLevelTimeoutOverridesGlobalTimeout() {
    when(config.promptTimeout()).thenReturn(10);
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test -timeout:1>");
    assertTrue(screenManager.hasActiveScreen(player));

    performTicks(20);

    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void synchronousScreenCompletionPreservesTheNextPromptsTimeout() {
    var callback = new AtomicReference<Consumer<ScreenResult>>();
    var firstScreen = org.mockito.Mockito.mock(InputScreen.class);
    org.mockito.Mockito.doAnswer(
            invocation -> {
              callback.set(invocation.getArgument(0));
              return null;
            })
        .when(firstScreen)
        .onResult(any());
    org.mockito.Mockito.doAnswer(
            invocation -> {
              callback.get().accept(ScreenResult.answer("first"));
              return null;
            })
        .when(firstScreen)
        .open();
    var manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, tag, ctx) ->
                tag.displayText().equals("first")
                    ? firstScreen
                    : factory.createFromTag(p, tag, ctx));
    var player = createPlayer();

    manager.startSession(player, "cmd <first -timeout:1> <second -timeout:2>");
    assertEquals(1, engine.getSession(player).orElseThrow().currentIndex());

    performTicks(20);
    assertTrue(engine.hasActiveSession(player));
    performTicks(20);
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void staleCallbackWithOldGenerationTokenIsDiscarded() throws Exception {
    var player = createPlayer();
    screenManager.startSession(player, "cmd <first> <second>");
    assertTrue(screenManager.hasActiveScreen(player));

    var sessionBefore = engine.getSession(player).orElseThrow();
    assertEquals(0L, sessionBefore.generation());

    screenManager.handleChatInput(player, "first_ans");
    var sessionAfter = engine.getSession(player).orElseThrow();
    assertEquals(1L, sessionAfter.generation());
    assertEquals(1, sessionAfter.remainingCount());

    var handleMethod =
        ScreenManager.class.getDeclaredMethod(
            "handleResult", Player.class, ScreenResult.class, long.class);
    handleMethod.setAccessible(true);
    handleMethod.invoke(screenManager, player, ScreenResult.answer("stale_ans"), 0L);

    var sessionUnchanged = engine.getSession(player).orElseThrow();
    assertEquals(1L, sessionUnchanged.generation());
    assertEquals(1, sessionUnchanged.remainingCount());
    assertEquals(List.of("first_ans"), sessionUnchanged.answers());

    handleMethod.invoke(screenManager, player, ScreenResult.answer("second_ans"), 1L);
    assertFalse(engine.hasActiveSession(player));
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  void duplicateTerminalCallbacksRejectedSec13() throws Exception {
    var player = createPlayer();
    screenManager.startSession(player, "cmd <test>");
    assertTrue(screenManager.hasActiveScreen(player));

    var handleMethod =
        ScreenManager.class.getDeclaredMethod(
            "handleResult", Player.class, ScreenResult.class, long.class);
    handleMethod.setAccessible(true);

    handleMethod.invoke(screenManager, player, ScreenResult.answer("ans"), 0L);
    assertFalse(engine.hasActiveSession(player));

    handleMethod.invoke(screenManager, player, ScreenResult.answer("ans_duplicate"), 0L);
    handleMethod.invoke(screenManager, player, ScreenResult.cancel(), 0L);

    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void typedCancelReasonsPropagateProperly() throws Exception {
    var handleMethod =
        ScreenManager.class.getDeclaredMethod(
            "handleResult", Player.class, ScreenResult.class, long.class);
    handleMethod.setAccessible(true);

    var p1 = createPlayer();
    screenManager.startSession(p1, "cmd <test>");
    handleMethod.invoke(screenManager, p1, ScreenResult.blankInput(), 0L);
    assertFalse(engine.hasActiveSession(p1));

    var p2 = createPlayer();
    screenManager.startSession(p2, "cmd <test>");
    handleMethod.invoke(screenManager, p2, ScreenResult.manualCancel(), 0L);
    assertFalse(engine.hasActiveSession(p2));

    var p3 = createPlayer();
    screenManager.startSession(p3, "cmd <test>");
    handleMethod.invoke(screenManager, p3, ScreenResult.guiExit(), 0L);
    assertFalse(engine.hasActiveSession(p3));
  }

  // ========================= PlayerExecutor Inline / Scheduled Verification
  // =========================

  @Test
  void handleResultExecutesInlineWhenThreadOwnsPlayer() throws Exception {
    var inlineExecuted = new java.util.concurrent.atomic.AtomicBoolean(false);
    var customScreenManager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            factory::createFromTag,
            p ->
                (task, retired) -> {
                  inlineExecuted.set(true);
                  task.run();
                });

    var player = createPlayer();
    customScreenManager.startSession(player, "cmd <test>");
    assertTrue(customScreenManager.hasActiveScreen(player));

    var handleMethod =
        ScreenManager.class.getDeclaredMethod(
            "handleResult", Player.class, ScreenResult.class, long.class);
    handleMethod.setAccessible(true);
    handleMethod.invoke(customScreenManager, player, ScreenResult.answer("inline_ans"), 0L);

    assertTrue(
        inlineExecuted.get(), "PlayerExecutor should execute inline when thread owns player");
    assertFalse(
        engine.hasActiveSession(player),
        "Session should be completed immediately without scheduler delay");
    assertFalse(customScreenManager.hasActiveScreen(player));
  }

  @Test
  void handleResultExecutesScheduledWhenThreadDoesNotOwnPlayer() throws Exception {
    var scheduledTasks = new java.util.ArrayList<Runnable>();
    var customScreenManager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            factory::createFromTag,
            p -> (task, retired) -> scheduledTasks.add(task));

    var player = createPlayer();
    customScreenManager.startSession(player, "cmd <test>");
    assertTrue(customScreenManager.hasActiveScreen(player));

    var handleMethod =
        ScreenManager.class.getDeclaredMethod(
            "handleResult", Player.class, ScreenResult.class, long.class);
    handleMethod.setAccessible(true);
    handleMethod.invoke(customScreenManager, player, ScreenResult.answer("queued_ans"), 0L);

    assertEquals(
        1, scheduledTasks.size(), "Task must be scheduled when thread does not own player");
    assertTrue(
        engine.hasActiveSession(player),
        "Session must remain active until scheduled task executes");

    // Now run the scheduled task
    scheduledTasks.remove(0).run();
    assertFalse(engine.hasActiveSession(player), "Session must complete once scheduled task runs");
    assertFalse(customScreenManager.hasActiveScreen(player));
  }

  @Test
  void handleOpenFailureSanitizesC0ControlsInExceptionMessage() throws Exception {
    var loggerSpy = org.mockito.Mockito.spy(pluginLogger);
    org.mockito.Mockito.when(plugin.getPluginLogger()).thenReturn(loggerSpy);

    var customScreenManager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            factory::createFromTag,
            p -> (task, retired) -> task.run());

    var player = createPlayer("Forger");
    customScreenManager.startSession(player, "cmd <test>");
    assertTrue(customScreenManager.hasActiveScreen(player));

    var session = engine.getSession(player).orElseThrow();
    var handleFailureMethod =
        ScreenManager.class.getDeclaredMethod(
            "handleOpenFailure", Player.class, Throwable.class, long.class, long.class, long.class);
    handleFailureMethod.setAccessible(true);

    var dangerousError = new RuntimeException("bad\u0000error\r\nmessage\u001Fhere");
    handleFailureMethod.invoke(
        customScreenManager,
        player,
        dangerousError,
        session.incarnation(),
        session.generation(),
        0L);

    assertFalse(customScreenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
    org.mockito.Mockito.verify(loggerSpy)
        .debug(
            org.mockito.ArgumentMatchers.argThat(
                msg ->
                    msg.contains("Screen open failure for Forger")
                        && msg.contains("baderrormessagehere")
                        && !msg.contains("\u0000")
                        && !msg.contains("\r")
                        && !msg.contains("\n")
                        && !msg.contains("\u001F")));
  }

  @Test
  void multiPromptSessionCyclesThroughAllPromptsAndSupportsMidSessionCancel() {
    var player = createPlayer("MultiFlow");
    screenManager.startSession(player, "cmd <First> <Second> <Third>");
    assertTrue(screenManager.hasChatScreen(player));

    screenManager.handleChatInput(player, "one");
    assertTrue(screenManager.hasChatScreen(player));
    screenManager.handleChatInput(player, "two");
    assertTrue(screenManager.hasChatScreen(player));
    screenManager.handleChatInput(player, "three");
    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));

    screenManager.startSession(player, "cmd <First> <Second> <Third>");
    screenManager.handleChatInput(player, "first");
    assertTrue(screenManager.hasActiveScreen(player));
    screenManager.handleChatInput(player, "cancel");
    assertFalse(screenManager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }
}

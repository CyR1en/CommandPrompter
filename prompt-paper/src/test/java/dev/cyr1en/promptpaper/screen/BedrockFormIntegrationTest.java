package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import dev.cyr1en.promptpaper.preset.AnvilButton;
import dev.cyr1en.promptpaper.preset.AnvilPrompt;
import dev.cyr1en.promptpaper.screen.playerui.LocalPlayerSource;
import dev.cyr1en.promptpaper.screen.playerui.PlayerUIScreen;
import dev.cyr1en.promptui.AnvilInputScreen;
import dev.cyr1en.promptui.ScreenProvider;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.util.BedrockUtil;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Integration coverage for {@code Geyser-Anvil-Forms}: AnvilPromptScreen form substitution and
 * mapping, result handling, fallback chains, and ScreenManager session interplay.
 */
class BedrockFormIntegrationTest extends MockBukkitTest {

  private RecordingProvider provider;

  @BeforeEach
  void setUpForms() {
    provider = new RecordingProvider();
  }

  @AfterEach
  void resetBedrock() {
    BedrockUtil.reset();
  }

  private void enableFormsFor(Player player) {
    when(config.geyserAnvilForms()).thenReturn(true);
    hooks.with(BedrockFormProvider.class, provider);
    BedrockUtil.setBedrockChecker(uuid -> uuid.equals(player.getUniqueId()));
  }

  private static AnvilButton button(String hover) {
    return new AnvilButton(true, "", "PAPER", hover, 0);
  }

  private static AnvilPrompt preset(
      String title, String promptText, String hover, boolean sanitize) {
    return new AnvilPrompt(
        "anvil", "preset-1", title, promptText, button(hover), button(""), sanitize);
  }

  private static AnvilPrompt inline(String displayText, boolean inline) {
    return new AnvilPrompt(
        "anvil",
        "inline-1",
        "Anvil",
        displayText,
        button(""),
        button(""),
        true,
        null,
        null,
        inline);
  }

  private AnvilPromptScreen screenFor(
      Player player, AnvilPrompt prompt, List<ScreenProvider> providers) {
    return new AnvilPromptScreen(plugin, player, prompt, providers);
  }

  // region AnvilPromptScreen form substitution

  @Test
  void bedrockPlayerWithFormsEnabledGetsFormInsteadOfAnvil() {
    var player = createPlayer();
    enableFormsFor(player);
    var anvil = mock(AnvilInputScreen.class);
    var screenProvider = mock(ScreenProvider.class);
    when(screenProvider.createAnvil(any(), any(), anyString())).thenReturn(anvil);

    var screen =
        screenFor(
            player, preset("&6Preset", "Enter name", "Hover hint", true), List.of(screenProvider));
    screen.open();

    assertEquals(1, provider.sendCount);
    assertNotNull(provider.lastForm);
    verify(anvil, never()).open();
    assertTrue(screen.isOpen());
  }

  @Test
  void javaPlayerStillGetsAnvilWhenFormsEnabled() {
    var player = createPlayer();
    // Forms enabled globally but no provider session for this player.
    when(config.geyserAnvilForms()).thenReturn(true);
    var noSession = new RecordingProvider();
    noSession.supportsResult = false;
    hooks.with(BedrockFormProvider.class, noSession);
    var anvil = mock(AnvilInputScreen.class);
    var screenProvider = mock(ScreenProvider.class);
    when(screenProvider.createAnvil(any(), any(), anyString())).thenReturn(anvil);

    screenFor(player, preset("T", "Enter", "", true), List.of(screenProvider)).open();

    assertEquals(0, noSession.sendCount);
    verify(anvil).open();
  }

  @Test
  void disabledConfigKeepsNativeBedrockAnvil() {
    var player = createPlayer();
    // geyserAnvilForms defaults to false in MockBukkitTest.
    hooks.with(BedrockFormProvider.class, provider);
    BedrockUtil.setBedrockChecker(uuid -> uuid.equals(player.getUniqueId()));
    var anvil = mock(AnvilInputScreen.class);
    var screenProvider = mock(ScreenProvider.class);
    when(screenProvider.createAnvil(any(), any(), anyString())).thenReturn(anvil);

    screenFor(player, preset("T", "Enter", "", true), List.of(screenProvider)).open();

    assertEquals(0, provider.sendCount);
    verify(anvil).open();
  }

  @Test
  void presetFormMapsTitleHoverAndPlaceholder() {
    var player = createPlayer();
    enableFormsFor(player);
    screenFor(player, preset("&6Preset Title", "Enter name", "&bHover hint", true), List.of())
        .open();

    var form = provider.lastForm;
    assertEquals("§6Preset Title", form.title());
    assertEquals("§bHover hint", form.label());
    assertEquals("Enter name", form.placeholder());
    assertEquals("", form.defaultText());
  }

  @Test
  void presetFormWithoutHoverUsesPromptTextAsLabel() {
    var player = createPlayer();
    enableFormsFor(player);
    screenFor(player, preset("Title", "Enter name", "", true), List.of()).open();

    var form = provider.lastForm;
    assertEquals("Enter name", form.label());
    assertEquals("", form.placeholder(), "label and placeholder must not repeat the same string");
  }

  @Test
  void inlineFormWithCustomTitleMapsTitleAndLabel() {
    var player = createPlayer();
    enableFormsFor(player);
    when(promptConfig.enableTitle()).thenReturn(true);
    when(promptConfig.customTitle()).thenReturn("&bCustom Title");
    when(promptConfig.promptMessage()).thenReturn("&7Type here");

    screenFor(player, inline("First line{br}Second line", true), List.of()).open();

    var form = provider.lastForm;
    assertEquals("§bCustom Title", form.title());
    assertEquals("First line\nSecond line", form.label());
    assertEquals("§7Type here", form.placeholder());
  }

  @Test
  void inlineFormWithoutCustomTitleSplitsOnBr() {
    var player = createPlayer();
    enableFormsFor(player);
    when(promptConfig.enableTitle()).thenReturn(true);
    when(promptConfig.customTitle()).thenReturn("");
    when(promptConfig.promptMessage()).thenReturn("Hint");

    screenFor(player, inline("First line{br}Second line", true), List.of()).open();

    var form = provider.lastForm;
    assertEquals("First line", form.title());
    assertEquals("Second line", form.label());
  }

  @Test
  void inlineFormWithTitleDisabledUsesEmptyTitle() {
    var player = createPlayer();
    enableFormsFor(player);
    when(promptConfig.enableTitle()).thenReturn(false);
    when(promptConfig.promptMessage()).thenReturn("BLANK");

    screenFor(player, inline("Just text", true), List.of()).open();

    var form = provider.lastForm;
    assertEquals("", form.title());
    assertEquals("Just text", form.label());
    assertEquals("", form.placeholder(), "BLANK prompt message must not become a placeholder");
  }

  @Test
  void formTextDownsamplesHexColorsToBedrockSectionCodes() {
    var raw = BedrockFormText.format("<gradient:#ff0000:#0000ff>Rainbow</gradient> &aGreen");
    assertFalse(raw.contains("§x"), "Bedrock forms cannot render §x hex sequences: " + raw);
    assertTrue(raw.contains("§aGreen"), raw);
    assertEquals("", BedrockFormText.format(null));
    assertEquals("", BedrockFormText.format(""));
  }

  // endregion

  // region AnvilPromptScreen result handling

  @Test
  void formSubmitDeliversAnswerThroughCallback() {
    var player = createPlayer();
    enableFormsFor(player);
    var screen = screenFor(player, preset("T", "Enter", "", true), List.of());
    var result = new AtomicReference<ScreenResult>();
    screen.onResult(result::set);
    screen.open();

    provider.submit("typed answer");

    assertNotNull(result.get());
    assertEquals("typed answer", result.get().answer());
    assertFalse(result.get().cancelled());
    assertFalse(screen.isOpen());
  }

  @Test
  void formSubmitHonorsSanitizeAndCancelKeyword() {
    var player = createPlayer();
    enableFormsFor(player);

    var sanitized = screenFor(player, preset("T", "Enter", "", true), List.of());
    var sanitizedResult = new AtomicReference<ScreenResult>();
    sanitized.onResult(sanitizedResult::set);
    sanitized.open();
    provider.submit("&aRed text");
    assertEquals("Red text", sanitizedResult.get().answer());

    var unsanitized = screenFor(player, preset("T", "Enter", "", false), List.of());
    var unsanitizedResult = new AtomicReference<ScreenResult>();
    unsanitized.onResult(unsanitizedResult::set);
    unsanitized.open();
    provider.submit("&aRed text");
    assertEquals("&aRed text", unsanitizedResult.get().answer());

    var cancelling = screenFor(player, preset("T", "Enter", "", true), List.of());
    var cancelResult = new AtomicReference<ScreenResult>();
    cancelling.onResult(cancelResult::set);
    cancelling.open();
    provider.submit("cancel");
    assertTrue(cancelResult.get().cancelled());
  }

  @Test
  void formDismissDeliversGuiExit() {
    var player = createPlayer();
    enableFormsFor(player);
    var screen = screenFor(player, preset("T", "Enter", "", true), List.of());
    var result = new AtomicReference<ScreenResult>();
    screen.onResult(result::set);
    screen.open();

    provider.dismiss();

    assertNotNull(result.get());
    assertTrue(result.get().cancelled());
  }

  @Test
  void failedFormSendFallsBackToAnvil() {
    var player = createPlayer();
    enableFormsFor(player);
    provider.sendResult = false;

    var anvil = mock(AnvilInputScreen.class);
    var screenProvider = mock(ScreenProvider.class);
    when(screenProvider.createAnvil(any(), any(), anyString())).thenReturn(anvil);
    var screen = screenFor(player, preset("T", "Enter", "", true), List.of(screenProvider));
    screen.open();

    assertEquals(1, provider.sendCount);
    verify(anvil).open();
    assertTrue(screen.isOpen());
  }

  @Test
  void failedFormSendWithoutAnvilProviderFallsBackToChat() {
    var player = createPlayer();
    enableFormsFor(player);
    provider.sendResult = false;

    var screen = screenFor(player, preset("T", "Enter", "", true), List.of());
    screen.open();

    assertEquals(1, provider.sendCount);
    var message = player.nextMessage();
    assertNotNull(message, "with no anvil provider the chain must end in the chat prompt");
    assertTrue(screen.isOpen());
  }

  // endregion

  // region Lifecycle races

  @Test
  void closingBeforeOpenNeverSendsFormOrFallback() {
    var player = createPlayer();
    enableFormsFor(player);
    provider.sendResult = false;
    var anvil = mock(AnvilInputScreen.class);
    var screenProvider = mock(ScreenProvider.class);
    when(screenProvider.createAnvil(any(), any(), anyString())).thenReturn(anvil);
    var screen = screenFor(player, preset("T", "Enter", "", true), List.of(screenProvider));

    screen.close();
    screen.open();

    assertEquals(0, provider.sendCount);
    verify(anvil, never()).open();
    assertFalse(screen.isOpen());
  }

  @Test
  void closingDuringFormSendFailureSuppressesFallback() {
    var player = createPlayer();
    enableFormsFor(player);
    provider.sendResult = false;
    var anvil = mock(AnvilInputScreen.class);
    var screenProvider = mock(ScreenProvider.class);
    when(screenProvider.createAnvil(any(), any(), anyString())).thenReturn(anvil);
    var screen = screenFor(player, preset("T", "Enter", "", true), List.of(screenProvider));
    provider.onSend = () -> screen.close();

    screen.open();

    assertEquals(1, provider.sendCount);
    verify(anvil, never()).open();
    assertFalse(screen.isOpen());
    assertNull(player.nextMessage(), "a torn-down screen must not register a chat fallback");
  }

  @Test
  void fatalErrorDuringFormOpenPropagatesWithoutFallback() {
    var player = createPlayer();
    enableFormsFor(player);
    provider.sendError = new AssertionError("fatal form failure");
    var anvil = mock(AnvilInputScreen.class);
    var screenProvider = mock(ScreenProvider.class);
    when(screenProvider.createAnvil(any(), any(), anyString())).thenReturn(anvil);
    var screen = screenFor(player, preset("T", "Enter", "", true), List.of(screenProvider));

    var thrown = assertThrows(AssertionError.class, screen::open);
    assertEquals("fatal form failure", thrown.getMessage());
    verify(anvil, never()).open();
    assertFalse(screen.isOpen());
  }

  @Test
  void fatalErrorInsideFallbackAnvilPropagatesWithoutRetryingChain() {
    var player = createPlayer();
    enableFormsFor(player);
    provider.sendResult = false;
    var anvil = mock(AnvilInputScreen.class);
    doThrow(new AssertionError("anvil fatal")).when(anvil).open();
    var screenProvider = mock(ScreenProvider.class);
    when(screenProvider.createAnvil(any(), any(), anyString())).thenReturn(anvil);
    var screen = screenFor(player, preset("T", "Enter", "", true), List.of(screenProvider));

    var thrown = assertThrows(AssertionError.class, screen::open);
    assertEquals("anvil fatal", thrown.getMessage());
    // The fallback chain ran exactly once — the fatal error must not re-enter openAnvilOrChat.
    verify(screenProvider, times(1)).createAnvil(any(), any(), anyString());
    verify(anvil, times(1)).open();
    assertFalse(screen.isOpen());
  }

  @Test
  void asyncFallbackFailureDuringFormFailureEndsInChatPrompt() {
    var player = createPlayer();
    enableFormsFor(player);
    provider.sendResult = false;
    var anvil = mock(AnvilInputScreen.class);
    var openFailure = new AtomicReference<Consumer<Throwable>>();
    doAnswer(
            inv -> {
              openFailure.set(inv.getArgument(0));
              return null;
            })
        .when(anvil)
        .onOpenFailure(any());
    doAnswer(
            inv -> {
              openFailure.get().accept(new RuntimeException("async anvil failure"));
              return null;
            })
        .when(anvil)
        .open();
    var screenProvider = mock(ScreenProvider.class);
    when(screenProvider.createAnvil(any(), any(), anyString())).thenReturn(anvil);
    var screen = screenFor(player, preset("T", "Enter", "", true), List.of(screenProvider));

    screen.open();

    // The anvil fallback failed asynchronously during its own open; the chain must settle on the
    // chat prompt without clobbering or duplicating fallbacks.
    assertTrue(screen.isOpen());
    assertNotNull(player.nextMessage(), "async anvil failure must end in the chat prompt");
    verify(anvil).close();
  }

  @Test
  void playerUiDelayedFatalErrorEndsSearchWithoutFallbackAndNotifiesFailure() throws Exception {
    var player = createPlayer();
    enableFormsFor(player);

    var anvil = mock(AnvilInputScreen.class);
    var screenProvider = mock(ScreenProvider.class);
    when(screenProvider.createAnvil(any(), any(), anyString())).thenReturn(anvil);
    var tag = new PromptTag("<p:Choose>", "p", null, "Choose");
    var screen =
        new PlayerUIScreen(
            plugin,
            player,
            tag,
            null,
            List.of(screenProvider),
            new LocalPlayerSource(plugin, player, null, true));
    var failureRef = new AtomicReference<Throwable>();
    screen.onOpenFailure(failureRef::set);

    // startSearch is what the Search button invokes; the GUI itself need not be open for the
    // delayed form-send path under test.
    var startSearch = PlayerUIScreen.class.getDeclaredMethod("startSearch");
    startSearch.setAccessible(true);
    startSearch.invoke(screen);
    assertEquals(0, provider.sendCount, "the form waits for the chest-close delay");

    // The delayed send runs inside a scheduled task, outside tryOpenBedrockFormSearch's stack
    // frame: the fatal Error must still tear the screen down and reach onOpenFailure, then
    // propagate out of the scheduled task (MockBukkit rethrows task Errors to performTicks).
    provider.sendError = new AssertionError("delayed search boom");
    var thrown = assertThrows(AssertionError.class, () -> performTicks(2));
    assertEquals("delayed search boom", thrown.getMessage());

    var failure = failureRef.get();
    assertNotNull(failure, "the fatal Error must reach PlayerUIScreen.onOpenFailure");
    assertTrue(failure instanceof AssertionError);
    assertEquals("delayed search boom", failure.getMessage());
    assertFalse(screen.isOpen());
    verify(anvil, never()).open();
    assertNull(player.nextMessage(), "a fatal form error must not open an anvil or chat fallback");
  }

  // endregion

  // region ScreenManager integration

  private ScreenManager formManager(PromptEngine engine, AnvilPrompt prompt) {
    return new ScreenManager(
        plugin,
        engine,
        null,
        scheduler,
        (p, tag, context) -> new AnvilPromptScreen(plugin, p, prompt, List.of()));
  }

  @Test
  void validationRejectionReopensTheForm() {
    var player = createPlayer();
    enableFormsFor(player);
    var engine = new PromptEngine(plugin, scheduler);
    var manager = formManager(engine, inline("Enter number", true));

    manager.startSession(player, "cmd <test -int> <next>");
    assertEquals(1, provider.sendCount);

    provider.submit("abc");
    assertEquals(2, provider.sendCount, "rejected answer must re-open the form");
    verify(i18n).get(eq("validation.invalid_integer"), same(player));

    provider.submit("42");
    assertTrue(engine.getSession(player).orElseThrow().answers().contains("42"));
    // The session advanced to the second prompt, which opens its own form.
    assertEquals(3, provider.sendCount, "the next prompt opens its own form");

    provider.submit("done");
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void cancelKeywordClosesFormAndIgnoresLateResponse() {
    var player = createPlayer();
    enableFormsFor(player);
    var engine = new PromptEngine(plugin, scheduler);
    var manager = formManager(engine, preset("T", "Enter", "", true));

    manager.startSession(player, "cmd <test>");
    assertEquals(1, provider.sendCount);

    provider.submit("cancel");

    // The submit already closed the form client-side, so there is nothing left to close; the
    // screen must still tear the session down and ignore late responses.
    assertEquals(0, provider.closeCount);
    assertFalse(manager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));

    provider.submit("late answer");
    assertFalse(manager.hasActiveScreen(player), "late form responses must be ignored");
  }

  @Test
  void externalCancelWhileFormOpenClosesIt() {
    var player = createPlayer();
    enableFormsFor(player);
    var engine = new PromptEngine(plugin, scheduler);
    var manager = formManager(engine, preset("T", "Enter", "", true));

    manager.startSession(player, "cmd <test>");
    assertEquals(1, provider.sendCount);

    manager.cancelAll(player);

    assertEquals(1, provider.closeCount, "/cmdp cancel must close the open Bedrock form");
    assertFalse(manager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));

    provider.submit("late answer");
    assertFalse(engine.hasActiveSession(player), "late form responses must be ignored");
  }

  @Test
  void timeoutClosesTheOpenForm() {
    var player = createPlayer();
    enableFormsFor(player);
    var engine = new PromptEngine(plugin, scheduler);
    var manager = formManager(engine, preset("T", "Enter", "", true));

    manager.startSession(player, "cmd <test -timeout:1>");
    assertEquals(1, provider.sendCount);

    performTicks(21);

    assertEquals(1, provider.closeCount, "session timeout must close the Bedrock form");
    assertFalse(manager.hasActiveScreen(player));
    assertFalse(engine.hasActiveSession(player));
  }

  // endregion

  /** Records the latest form spec and result callbacks; submit/dismiss simulate the client. */
  private static final class RecordingProvider implements BedrockFormProvider {
    int sendCount;
    int closeCount;
    boolean sendResult = true;
    boolean supportsResult = true;
    Error sendError;
    BedrockFormProvider.TextInputForm lastForm;
    private Consumer<String> onSubmit;
    private Runnable onClose;
    Runnable onSend;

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
      if (onSend != null) onSend.run();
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

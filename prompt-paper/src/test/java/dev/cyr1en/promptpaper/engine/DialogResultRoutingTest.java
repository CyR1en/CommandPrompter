package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.SessionResult;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.preset.ActionButtonConfig;
import dev.cyr1en.promptpaper.preset.DialogBaseConfig;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.DialogRow;
import dev.cyr1en.promptpaper.preset.DialogType;
import dev.cyr1en.promptpaper.preset.DialogTypeConfig;
import dev.cyr1en.promptpaper.preset.InputType;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.dialog.AnswerEncoding;
import dev.cyr1en.promptui.DialogScreen;
import dev.cyr1en.promptui.ScreenResult;
import java.util.List;
import java.util.Optional;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A JSON preset dialog can submit 0, 1, or N answers even though its tag is non-compound. Exercise
 * the actual callbacks with a {@link DialogScreen} whose arity and input types are known at open
 * time.
 */
class DialogResultRoutingTest extends MockBukkitTest {

  private static final String CONFIRM = "Confirm";
  private static final String CANCEL = "Cancel";

  private PromptEngine engine;
  private PromptFactory factory;
  private ScreenManager screenManager;
  private PresetRegistry registry;

  @BeforeEach
  void setUpRouting() {
    registry = mock(PresetRegistry.class);
    when(plugin.getPresetRegistry()).thenReturn(registry);

    engine = new PromptEngine(plugin, scheduler);
    factory = new PromptFactory(plugin);
  }

  // ------------------------------------------------------------------
  // Preset dialog arity routing
  // ------------------------------------------------------------------

  @Test
  void zeroAnswerPresetConsumesPromptWithoutShiftingAnswers() {
    registerPreset("d0", confirmation(List.of()));
    var player = createPlayer();
    openDialog(player, "/cmd <@d0> <next>", 0)
        .deliver(ScreenResult.answer(AnswerEncoding.encode(List.of())));

    var session = engine.getSession(player).orElseThrow();
    assertEquals(1, session.currentIndex(), "zero-answer preset must advance the prompt ordinal");
    assertEquals(List.of(), session.answers(), "zero-answer preset adds no flat answers");

    SessionResult completed = engine.submit(player, "c").orElseThrow();
    // The dropped preset leaves the gap between the two tags ("/cmd <@d0> <next>"),
    // matching the existing empty-slot double-space precedent.
    assertEquals(
        "/cmd  c",
        completed.assembledCommand(),
        "preset removed, next prompt answer occupies index 0");
    assertEquals(List.of("c"), completed.answers());
  }

  @Test
  void singleAnswerPresetRoutesThroughBatch() {
    registerPreset("d1", confirmation(List.of(new DialogRow("A", InputType.TEXT, List.of()))));
    var player = createPlayer();
    openDialog(player, "/cmd <@d1> <next>", 1)
        .deliver(ScreenResult.answer(AnswerEncoding.encode(List.of("a"))));

    var session = engine.getSession(player).orElseThrow();
    assertEquals(1, session.currentIndex());
    assertEquals(List.of("a"), session.answers());

    SessionResult completed = engine.submit(player, "c").orElseThrow();
    assertEquals("/cmd a c", completed.assembledCommand());
    assertEquals(List.of("a", "c"), completed.answers());
  }

  @Test
  void twoAnswerPresetRoutesAllAnswersThroughBatch() {
    registerPreset(
        "d2",
        confirmation(
            List.of(
                new DialogRow("A", InputType.TEXT, List.of()),
                new DialogRow("B", InputType.TEXT, List.of()))));
    var player = createPlayer();
    openDialog(player, "/cmd <@d2> <next>", 2)
        .deliver(ScreenResult.answer(AnswerEncoding.encode(List.of("a", "b"))));

    var session = engine.getSession(player).orElseThrow();
    assertEquals(1, session.currentIndex());
    assertEquals(List.of("a", "b"), session.answers());

    SessionResult completed = engine.submit(player, "c").orElseThrow();
    assertEquals(
        "/cmd a b c",
        completed.assembledCommand(),
        "two preset answers join, then the next prompt answer follows at the next index");
    assertEquals(List.of("a", "b", "c"), completed.answers());
  }

  @Test
  void multiAnswerPresetWithPostCommandKeepsRealAnswerIndexes() {
    registerPreset(
        "d3",
        confirmation(
            List.of(
                new DialogRow("A", InputType.TEXT, List.of()),
                new DialogRow("B", InputType.TEXT, List.of()),
                new DialogRow("C", InputType.TEXT, List.of()))));
    var player = createPlayer();
    openDialog(player, "/cmd <@d3> <next> <!log {0} {1} {2} {3}>", 3)
        .deliver(ScreenResult.answer(AnswerEncoding.encode(List.of("a", "b", "c"))));

    SessionResult completed = engine.submit(player, "d").orElseThrow();
    assertEquals("/cmd a b c d", completed.assembledCommand());
    assertEquals(List.of("a", "b", "c", "d"), completed.answers());
    assertEquals(
        "log {0} {1} {2} {3}",
        completed.onCompleteCmds().get(0).command(),
        "PCM {N} references are preserved in SessionResult for deferred binding");
    assertArrayEquals(new int[] {0, 1, 2, 3}, completed.onCompleteCmds().get(0).answerIndices());
  }

  @Test
  void dialogCancelKeywordInsidePayloadCancelsSession() {
    registerPreset(
        "d2c",
        confirmation(
            List.of(
                new DialogRow("A", InputType.TEXT, List.of()),
                new DialogRow("B", InputType.TEXT, List.of()))));
    var player = createPlayer();
    openDialog(player, "/cmd <@d2c> <next>", 2)
        .deliver(ScreenResult.answer(AnswerEncoding.encode(List.of("cancel", "b"))));

    assertFalse(
        engine.hasActiveSession(player),
        "a cancel keyword in any decoded dialog answer must cancel the session");
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  void multiActionButtonWhoseValueIsTheCancelKeywordIsSubmitted() {
    registerPreset(
        "trade",
        new DialogPrompt(
            "dialog",
            "trade",
            "Title",
            new DialogBaseConfig(List.of(), List.of()),
            new DialogTypeConfig(
                DialogType.MULTI_ACTION,
                null,
                List.of(
                    new ActionButtonConfig("Accept", null, "accept"),
                    new ActionButtonConfig("Cancel trade", null, "cancel")),
                null,
                null,
                null,
                null),
            true));
    var player = createPlayer();
    openDialog(player, "/trade <@trade> <next>", 1).deliver(ScreenResult.answer("cancel"));

    // The player clicked a button the preset offers; the cancel keyword is for typed text.
    assertEquals(List.of("cancel"), engine.getSession(player).orElseThrow().answers());
  }

  @Test
  void tabPromptThatFellBackToATextFieldHonoursTheCancelKeyword() {
    var player = createPlayer();
    openDialog(player, "/say <d:tab:Message> <next>", 1, true)
        .deliver(ScreenResult.answer("cancel"));

    assertFalse(engine.hasActiveSession(player), "a typed cancel keyword must cancel the session");
    assertFalse(screenManager.hasActiveScreen(player));
  }

  @Test
  void tabCompletionButtonWhoseValueIsTheCancelKeywordIsSubmitted() {
    var player = createPlayer();
    openDialog(player, "/say <d:tab:Message> <next>", 1).deliver(ScreenResult.answer("cancel"));

    // The player clicked a completion the dialog offered; the keyword is for typed text.
    assertEquals(List.of("cancel"), engine.getSession(player).orElseThrow().answers());
  }

  @Test
  void presetTabFallbackHonoursTheCancelKeywordInItsInjectedTextInput() {
    registerPreset(
        "pick",
        new DialogPrompt(
            "dialog",
            "pick",
            "Title",
            new DialogBaseConfig(List.of(), List.of()),
            new DialogTypeConfig(
                DialogType.MULTI_ACTION,
                null,
                List.of(),
                dev.cyr1en.promptpaper.preset.ActionsSource.TAB_COMPLETION,
                null,
                null,
                null),
            true));
    var player = createPlayer();
    openDialog(player, "/trade <@pick> <next>", 1, true).deliver(ScreenResult.answer("cancel"));

    assertFalse(engine.hasActiveSession(player), "a typed cancel keyword must cancel the session");
  }

  @Test
  void multiActionPresetWithIgnoredInputsSubmitsOneAnswerInBothLayouts() {
    // base.inputs on a multi_action preset are not rendered, so neither the completion buttons nor
    // the text-field fallback shift the answers that follow.
    registerPreset(
        "give",
        new DialogPrompt(
            "dialog",
            "give",
            "Title",
            new DialogBaseConfig(
                List.of(), List.of(new DialogRow("Amount", InputType.NUMBER, List.of()))),
            new DialogTypeConfig(
                DialogType.MULTI_ACTION,
                2,
                List.of(),
                dev.cyr1en.promptpaper.preset.ActionsSource.TAB_COMPLETION,
                null,
                null,
                null),
            true));

    var buttons = createPlayer();
    openDialog(buttons, "/give <@give> <next>", 1).deliver(ScreenResult.answer("diamond"));
    var buttonSession = engine.getSession(buttons).orElseThrow();
    assertEquals(1, buttonSession.currentIndex());
    assertEquals(List.of("diamond"), buttonSession.answers());

    var fallback = createPlayer();
    openDialog(fallback, "/give <@give> <next>", 1, true)
        .deliver(ScreenResult.answer(AnswerEncoding.encode(List.of("diamond"))));
    var fallbackSession = engine.getSession(fallback).orElseThrow();
    assertEquals(1, fallbackSession.currentIndex());
    assertEquals(List.of("diamond"), fallbackSession.answers());
    assertEquals(
        "/give diamond 32", engine.submit(fallback, "32").orElseThrow().assembledCommand());
  }

  /**
   * A malformed payload (wrong framing for the effective arity) is rejected and the prompt is
   * re-shown. With a Paper-free fake dialog screen factory injected, the replacement screen opens
   * cleanly, prompt remains unconsumed at current index, session stays active, and subsequent valid
   * payload advances.
   */
  @Test
  void malformedDialogPayloadIsRejectedAndPromptReshownWithoutError() {
    registerPreset(
        "d2m",
        confirmation(
            List.of(
                new DialogRow("A", InputType.TEXT, List.of()),
                new DialogRow("B", InputType.TEXT, List.of()))));
    var player = createPlayer();

    var initial = openDialog(player, "/cmd <@d2m> <next>", 2);
    // Unframed single answer is not a valid two-answer payload.
    initial.deliver(ScreenResult.answer("a"));

    // Prompt remains unconsumed at index 0, session remains active, replacement screen is opened
    var session = engine.getSession(player).orElseThrow();
    assertEquals(
        0, session.currentIndex(), "Prompt must remain unconsumed after malformed payload");
    assertTrue(engine.hasActiveSession(player), "Session must remain active for retry");
    var replacement = CallbackScreen.current(screenManager, player);
    assertNotSame(initial, replacement);
    assertTrue(replacement.isOpen());

    replacement.deliver(ScreenResult.answer(AnswerEncoding.encode(List.of("valA", "valB"))));

    var sessionAfterValid = engine.getSession(player).orElseThrow();
    assertEquals(
        1,
        sessionAfterValid.currentIndex(),
        "Session must advance to next prompt after valid payload");
    assertEquals(List.of("valA", "valB"), sessionAfterValid.answers());
  }

  @Test
  void dialogAnswerOverLimitRejectsAndKeepsSessionActive() {
    registerPreset(
        "d2len",
        confirmation(
            List.of(
                new DialogRow("A", InputType.TEXT, List.of()),
                new DialogRow("B", InputType.TEXT, List.of()))));
    when(config.maxAnswerLength()).thenReturn(10);
    var player = createPlayer();

    openDialog(player, "/cmd <@d2len>", 2)
        .deliver(
            ScreenResult.answer(AnswerEncoding.encode(List.of("short", "this_is_longer_than_10"))));

    verify(i18n)
        .get(
            eq("validation.answer_too_long"),
            same(player),
            any(dev.cyr1en.promptcore.i18n.Placeholder[].class));
    var session = engine.getSession(player).orElseThrow();
    assertEquals(
        0, session.currentIndex(), "Prompt must remain unconsumed after length validation failure");
    assertTrue(engine.hasActiveSession(player), "Session must remain active for retry");
    assertTrue(screenManager.hasActiveScreen(player), "Screen must be re-shown");
  }

  // ------------------------------------------------------------------
  // Helpers
  // ------------------------------------------------------------------

  private void registerPreset(String id, DialogPrompt prompt) {
    when(registry.getPrompt(id)).thenReturn(Optional.of(prompt));
  }

  private static DialogPrompt confirmation(List<DialogRow> inputs) {
    return new DialogPrompt(
        "dialog",
        "test-" + inputs.size(),
        "Title",
        new DialogBaseConfig(List.of(), inputs),
        new DialogTypeConfig(
            DialogType.CONFIRMATION,
            null,
            List.of(),
            null,
            null,
            new ActionButtonConfig(CONFIRM, null, null),
            new ActionButtonConfig(CANCEL, null, null)),
        true);
  }

  private CallbackScreen openDialog(Player player, String command, int arity, boolean... typed) {
    screenManager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, tag, context) -> new FakeDialogScreen(arity, typed.length == 0 ? null : typed));
    screenManager.startSession(player, command);
    return CallbackScreen.current(screenManager, player);
  }

  /** A Paper-free {@link DialogScreen} carrying a fixed effective arity. */
  private static final class FakeDialogScreen extends CallbackScreen implements DialogScreen {

    private final int effectiveAnswerCount;
    private final boolean[] typedAnswers;

    /**
     * {@code typedAnswers} stands for a flow that fell back to text fields; null is as declared.
     */
    FakeDialogScreen(int effectiveAnswerCount, boolean[] typedAnswers) {
      this.effectiveAnswerCount = effectiveAnswerCount;
      this.typedAnswers = typedAnswers;
    }

    @Override
    public int effectiveAnswerCount() {
      return effectiveAnswerCount;
    }

    @Override
    public boolean[] typedAnswers() {
      return typedAnswers;
    }
  }
}

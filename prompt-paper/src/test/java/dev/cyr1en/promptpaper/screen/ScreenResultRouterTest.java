package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptcore.parser.CommandLineParser;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationOutcome;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationPromptScreen;
import dev.cyr1en.promptpaper.screen.dialog.AnswerEncoding;
import dev.cyr1en.promptui.DialogScreen;
import dev.cyr1en.promptui.ScreenResult;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ScreenResultRouterTest extends MockBukkitTest {
  private final CommandLineParser parser = new CommandLineParser();

  @Test
  void layoutRowsDoNotShiftTypedCancellationOrCountAsAnswers() {
    var player = createPlayer();
    var router = new ScreenResultRouter(plugin, (p, t) -> null);
    var tag =
        parser
            .parse(
                "say <d:title:Header && d:choice[yes,cancel]:Choice && d:body:Note && d:text:Reason>")
            .promptTags()
            .getFirst();
    var screen = mock(DialogScreen.class);
    when(screen.effectiveAnswerCount()).thenReturn(2);

    var picked = ScreenResult.answer(AnswerEncoding.encode(List.of("cancel", "ok")));
    var typed = ScreenResult.answer(AnswerEncoding.encode(List.of("yes", "CaNcEl")));
    assertEquals(new ScreenResultRouter.Batch(2), router.route(player, tag, screen, picked));
    assertEquals(
        new ScreenResultRouter.Cancel(CancelReason.MANUAL),
        router.route(player, tag, screen, typed));
    // A malformed batch is retried by the batch handler, even if the raw payload is the keyword.
    assertEquals(
        new ScreenResultRouter.Batch(2),
        router.route(player, tag, screen, ScreenResult.answer("cancel")));
  }

  @Test
  void confirmationOutcomesDistinguishGatesFromBooleanAnswersAndKeepCancelReasons() {
    var player = createPlayer();
    var router = new ScreenResultRouter(plugin, (p, t) -> null);
    var tag = parser.parse("say <c:Confirm?>").promptTags().getFirst();
    var screen = mock(ConfirmationPromptScreen.class);
    when(screen.lastOutcome()).thenReturn(Optional.of(ConfirmationOutcome.confirmed()));
    var result = ScreenResult.answer("cancel");
    assertEquals(
        new ScreenResultRouter.Confirmation(List.of()), router.route(player, tag, screen, result));

    when(screen.lastOutcome()).thenReturn(Optional.of(ConfirmationOutcome.declined()));
    assertEquals(
        new ScreenResultRouter.Cancel(CancelReason.MANUAL),
        router.route(player, tag, screen, result));
    when(screen.isValueMode()).thenReturn(true);
    assertEquals(
        new ScreenResultRouter.Confirmation(List.of("false")),
        router.route(player, tag, screen, result));

    when(screen.lastOutcome()).thenReturn(Optional.empty());
    assertEquals(
        new ScreenResultRouter.Cancel(CancelReason.BLANK_INPUT),
        router.route(player, tag, screen, ScreenResult.blankInput()));
  }
}

package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.CustomScreenAdapter;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.DialogType;
import dev.cyr1en.promptpaper.preset.InputType;
import dev.cyr1en.promptpaper.preset.PromptDefinition;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationOutcome;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationPromptScreen;
import dev.cyr1en.promptpaper.screen.dialog.AnswerEncoding;
import dev.cyr1en.promptpaper.screen.dialog.DialogInputKind;
import dev.cyr1en.promptpaper.screen.item.ItemPromptScreen;
import dev.cyr1en.promptpaper.screen.playerui.PlayerUIScreen;
import dev.cyr1en.promptpaper.screen.server.ServerPickerScreen;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.DialogScreen;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenResult;
import java.util.List;
import java.util.function.BiFunction;
import org.bukkit.entity.Player;

/**
 * Interprets one screen event without mutating the session. The opened screen determines the arity
 * and which rows were typed, including dialogs that fell back from buttons to a text field.
 */
final class ScreenResultRouter {
  sealed interface Route {}

  record Cancel(CancelReason reason) implements Route {}

  record Confirmation(List<String> answers) implements Route {}

  record Batch(int expected) implements Route {}

  record Single() implements Route {}

  private final CommandPrompter plugin;
  private final BiFunction<Player, PromptTag, PromptDefinition> presetLookup;

  ScreenResultRouter(
      CommandPrompter plugin, BiFunction<Player, PromptTag, PromptDefinition> presetLookup) {
    this.plugin = plugin;
    this.presetLookup = presetLookup;
  }

  Route route(Player player, PromptTag tag, InputScreen screen, ScreenResult result) {
    var inner = unwrap(screen);
    if (inner instanceof ConfirmationPromptScreen confirmation) {
      return confirmation(player, confirmation, result);
    }
    if (result.cancelled()) return new Cancel(result.cancelReason());

    var dialog = inner instanceof DialogScreen d ? d : null;
    var batch = dialog != null || tag.isCompound();
    int expected =
        dialog != null
            ? dialog.effectiveAnswerCount()
            : tag.isCompound() ? answerBearingTags(tag).size() : 1;
    Route route = batch ? new Batch(expected) : new Single();
    var keyword = plugin.getConfigLoader().getConfig().cancelKeyword();
    if (keyword == null || keyword.isBlank()) return route;

    // Invalid frames go to batch validation, never to keyword cancellation.
    var decoded =
        batch ? AnswerEncoding.decode(result.answer(), expected) : List.of(result.answer());
    if (decoded == null) return route;
    var typed = typedAnswers(player, tag, screen, dialog, decoded.size());
    for (int i = 0; i < decoded.size(); i++) {
      if (!typed[i]) continue;
      var clean = ScreenAnswerValidator.stripControls(decoded.get(i));
      if (ComponentUtil.stripColor(clean).trim().equalsIgnoreCase(keyword)) {
        return new Cancel(CancelReason.MANUAL);
      }
    }
    return route;
  }

  private Route confirmation(Player player, ConfirmationPromptScreen screen, ScreenResult result) {
    var outcome =
        screen
            .lastOutcome()
            .orElseGet(
                () ->
                    result.cancelled()
                        ? ConfirmationOutcome.cancelled(result.cancelReason())
                        : ConfirmationOutcome.declined());
    boolean valueMode = screen.isValueMode();
    plugin
        .getPluginLogger()
        .debug(
            "Confirmation outcome for "
                + player.getName()
                + ": "
                + outcome.getClass().getSimpleName()
                + " (valueMode="
                + valueMode
                + ")");
    return switch (outcome) {
      case ConfirmationOutcome.Confirmed ignored ->
          new Confirmation(valueMode ? List.of("true") : List.of());
      case ConfirmationOutcome.Declined ignored ->
          valueMode ? new Confirmation(List.of("false")) : new Cancel(CancelReason.MANUAL);
      case ConfirmationOutcome.Cancelled cancelled -> new Cancel(cancelled.reason());
    };
  }

  static InputScreen unwrap(InputScreen screen) {
    if (screen instanceof TitleWrapperScreen wrapper) screen = wrapper.delegate();
    return screen instanceof CustomScreenAdapter adapter ? adapter.delegate() : screen;
  }

  /**
   * Which answers of a result the player typed as free text. The cancel keyword applies only to
   * those: a value the player picked from options the plugin offered (a player head, an item, a
   * server, a dialog button, a choice or a number) is submitted even when it equals the keyword.
   * Those screens have their own cancel or exit controls.
   */
  private boolean[] typedAnswers(
      Player player, PromptTag tag, InputScreen screen, DialogScreen dialog, int count) {
    var typed = new boolean[count];
    var inner = screen instanceof TitleWrapperScreen wrapper ? wrapper.delegate() : screen;
    if (inner instanceof PlayerUIScreen
        || inner instanceof ItemPromptScreen
        || inner instanceof ServerPickerScreen) {
      return typed;
    }
    if (dialog == null) {
      java.util.Arrays.fill(typed, true);
      return typed;
    }
    // A tab-completion prompt that could not show buttons opened as a text field. Only the opened
    // screen knows that, so it overrides what the tag or preset declares.
    var opened = dialog.typedAnswers();
    if (opened != null && opened.length == count) {
      return opened.clone();
    }
    if (tag.isPreset()) {
      // Preset dialogs: only a confirmation layout reads its input rows; a multi-action layout
      // submits the clicked button's value.
      var definition = presetLookup.apply(player, tag);
      if (definition instanceof DialogPrompt dialogPrompt
          && dialogPrompt.dialogType().type() == DialogType.CONFIRMATION
          && dialogPrompt.base() != null) {
        var rows = dialogPrompt.base().inputs();
        for (int i = 0; i < count && i < rows.size(); i++) {
          typed[i] = rows.get(i).inputType() == InputType.TEXT;
        }
      }
      return typed;
    }
    if (!tag.isCompound()) {
      // A single d:tab row shows completion buttons; only a text row is typed.
      java.util.Arrays.fill(typed, DialogInputKind.parse(tag.filter()) == DialogInputKind.TEXT);
      return typed;
    }
    // Inside a compound dialog a tab row is rendered as a text input.
    var rows = answerBearingTags(tag);
    for (int i = 0; i < count && i < rows.size(); i++) {
      var kind = DialogInputKind.parse(rows.get(i).filter());
      typed[i] = kind == DialogInputKind.TEXT || kind == DialogInputKind.TAB;
    }
    return typed;
  }

  static List<PromptTag> answerBearingTags(PromptTag tag) {
    if (!tag.isCompound()) return List.of(tag);
    return tag.subTags().stream()
        .filter(sub -> DialogInputKind.parse(sub.filter()).isAnswerBearing())
        .toList();
  }
}

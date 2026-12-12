package dev.cyr1en.promptpaper.preset;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class DialogPromptTest {

  private static DialogPrompt multiAction(List<ActionButtonConfig> actions, ActionsSource source) {
    return new DialogPrompt(
        "dialog",
        "id",
        "Title",
        null,
        new DialogTypeConfig(DialogType.MULTI_ACTION, 2, actions, source, null, null, null),
        true);
  }

  @Test
  void multiActionWithAnEmptyActionListIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> multiAction(List.of(), null));
  }

  @Test
  void multiActionWithActionsOrACompletionSourceIsAccepted() {
    assertDoesNotThrow(() -> multiAction(List.of(new ActionButtonConfig("A", null, null)), null));
    assertDoesNotThrow(() -> multiAction(List.of(), ActionsSource.TAB_COMPLETION));
  }

  @Test
  void emptyActionListFailsWhenThePresetIsLoaded() {
    var json =
        """
        {
          "type": "dialog",
          "id": "empty",
          "title": "Empty",
          "sanitize": true,
          "dialog_type": { "type": "multi_action", "columns": 2, "actions": [] }
        }
        """;
    assertThrows(
        RuntimeException.class,
        () -> PresetGson.presetGson().fromJson(json, PromptDefinition.class));
  }

  private static final List<DialogRow> ROWS =
      List.of(
          new DialogRow("Reason", InputType.TEXT, List.of()),
          new DialogRow("Amount", InputType.NUMBER, List.of()));

  private static DialogPrompt withInputs(DialogTypeConfig dialogType) {
    return new DialogPrompt(
        "dialog", "id", "Title", new DialogBaseConfig(List.of(), ROWS), dialogType, true);
  }

  @Test
  void confirmationRendersItsInputRows() {
    var prompt =
        withInputs(
            new DialogTypeConfig(DialogType.CONFIRMATION, null, List.of(), null, null, null, null));
    assertEquals(ROWS, prompt.renderedInputs(), "one answer per input row");
  }

  @Test
  void multiActionRendersNoInputRowsInEitherLayout() {
    var staticButtons =
        withInputs(
            new DialogTypeConfig(
                DialogType.MULTI_ACTION,
                2,
                List.of(new ActionButtonConfig("A", null, null)),
                null,
                null,
                null,
                null));
    var tabCompletion =
        withInputs(
            new DialogTypeConfig(
                DialogType.MULTI_ACTION,
                2,
                List.of(),
                ActionsSource.TAB_COMPLETION,
                null,
                null,
                null));

    // The one answer is the clicked button or the fallback's typed text, never the rows.
    assertEquals(List.of(), staticButtons.renderedInputs());
    assertEquals(List.of(), tabCompletion.renderedInputs());
  }

  @Test
  void aDialogWithoutABaseRendersNoInputRows() {
    assertEquals(
        List.of(),
        multiAction(List.of(new ActionButtonConfig("A", null, null)), null).renderedInputs());
    assertEquals(
        List.of(),
        new DialogPrompt(
                "dialog",
                "id",
                "Title",
                null,
                new DialogTypeConfig(
                    DialogType.CONFIRMATION, null, List.of(), null, null, null, null),
                true)
            .renderedInputs());
  }

  @Test
  void dialogValidatorsRejectMissingOrMalformedAliasesAndIgnoreUnrenderedRows() {
    var gson = PresetGson.presetGson();
    var json =
        """
        {"type":"dialog","id":"form","title":"Form",
        "base":{"inputs":[{"input_type":"text","label":"Name","validator":%s}]},
        "behavior":{"validator":"common"},
        "dialog_type":{"type":"multi_action","columns":1,"actions_source":"tab_completion"}}
        """;
    for (var value : List.of("true", "1", "null", "\" \"", "[]")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> gson.fromJson(json.formatted(value), PromptDefinition.class),
          value);
    }
    var ignored = gson.fromJson(json.formatted("\"unknown\""), PromptDefinition.class);
    assertEquals(List.of("common"), ignored.validatorAliases());
  }
}

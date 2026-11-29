package dev.cyr1en.promptpaper.preset;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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
}

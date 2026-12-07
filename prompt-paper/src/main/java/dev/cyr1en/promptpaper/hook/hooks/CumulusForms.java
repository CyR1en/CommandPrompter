package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import java.util.function.Consumer;
import org.geysermc.cumulus.form.CustomForm;

/**
 * Shared Cumulus CustomForm construction for Bedrock form providers. Kept in its own
 * package-private class so {@code org.geysermc.*} classes load only when a hook actually activates.
 */
final class CumulusForms {

  private CumulusForms() {}

  /**
   * Builds a single-input CustomForm mapping submit/close callbacks onto Cumulus result handlers.
   */
  static CustomForm buildTextInputForm(
      BedrockFormProvider.TextInputForm spec, Consumer<String> onSubmit, Runnable onClose) {
    return CustomForm.builder()
        .title(spec.title())
        .input(spec.label(), spec.placeholder(), spec.defaultText())
        .validResultHandler(
            response -> {
              String value = response.asInput(0);
              onSubmit.accept(value != null ? value : "");
            })
        // The Runnable overload only fires for closed results; the Consumer overload fires for
        // both closed and invalid, exactly once per result.
        .closedOrInvalidResultHandler(result -> onClose.run())
        .build();
  }
}

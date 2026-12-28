package dev.cyr1en.promptpaper.preset;

import com.google.gson.annotations.SerializedName;
import dev.cyr1en.promptcore.TitleConfig;
import java.util.Objects;

/**
 * Server-UI prompt definition: the player picks one of the servers behind the proxy. The answer is
 * the server's name.
 *
 * @param type the discriminator value, always {@code "server_ui"}
 * @param promptText the inventory title
 * @param cancelButton optional button layout; {@code null} uses the {@code PlayerUI} default from
 *     {@code prompt-config.yml}, and {@code "show": false} hides the button. The same goes for
 *     {@code previousButton} and {@code nextButton}.
 */
public record ServerUiPrompt(
    String type,
    String id,
    @SerializedName("prompt_text") String promptText,
    @SerializedName("cancel_button") UIButton cancelButton,
    @SerializedName("previous_button") UIButton previousButton,
    @SerializedName("next_button") UIButton nextButton,
    @SerializedName("title_display") TitleConfig titleDisplay,
    PromptBehavior behavior,
    boolean inline)
    implements PromptDefinition {

  public ServerUiPrompt {
    Objects.requireNonNull(type, "type must not be null");
    Objects.requireNonNull(id, "id must not be null");
    Objects.requireNonNull(promptText, "prompt_text must not be null");
    if (!"server_ui".equals(type)) {
      throw new IllegalArgumentException("ServerUiPrompt.type must be \"server_ui\", got: " + type);
    }
  }

  /** False: the answer is always a name that was offered, and must arrive unchanged. */
  @Override
  public boolean sanitize() {
    return false;
  }
}

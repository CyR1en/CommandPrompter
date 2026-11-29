package dev.cyr1en.promptpaper.preset;

import com.google.gson.annotations.SerializedName;
import dev.cyr1en.promptcore.TitleConfig;
import java.util.Objects;

/**
 * Anvil-prompt definition: the player edits text inside an anvil inventory.
 *
 * @param type the discriminator value, always {@code "anvil"}
 * @param id the unique identifier
 * @param title the anvil inventory title
 * @param promptText the required initial anvil text; empty means an empty field, with no fallback
 *     to left-button text. JSON {@code "BLANK"} is literal, not the legacy YAML empty alias.
 * @param leftButton the item placed in the left slot; it holds the text input, so it is always
 *     shown and {@code show: false} is ignored with a warning
 * @param rightButton the item placed in the right slot
 * @param sanitize whether to strip color codes from the player's input
 * @param titleDisplay optional title-wrapper config; {@code null} when not requested
 */
public record AnvilPrompt(
    String type,
    String id,
    String title,
    @SerializedName("prompt_text") String promptText,
    @SerializedName("left_button") AnvilButton leftButton,
    @SerializedName("right_button") AnvilButton rightButton,
    boolean sanitize,
    @SerializedName("title_display") TitleConfig titleDisplay,
    PromptBehavior behavior,
    boolean inline)
    implements PromptDefinition {
  /** A definition from {@code presets.json} or another trusted source, not from an inline tag. */
  public AnvilPrompt(
      String type,
      String id,
      String title,
      String promptText,
      AnvilButton leftButton,
      AnvilButton rightButton,
      boolean sanitize,
      TitleConfig titleDisplay,
      PromptBehavior behavior) {
    this(
        type,
        id,
        title,
        promptText,
        leftButton,
        rightButton,
        sanitize,
        titleDisplay,
        behavior,
        false);
  }

  /** Constructor for definitions without additional execution options. */
  public AnvilPrompt(
      String type,
      String id,
      String title,
      String promptText,
      AnvilButton leftButton,
      AnvilButton rightButton,
      boolean sanitize,
      TitleConfig titleDisplay) {
    this(type, id, title, promptText, leftButton, rightButton, sanitize, titleDisplay, null);
  }

  /** Canonical constructor. */
  public AnvilPrompt {
    Objects.requireNonNull(type, "type must not be null");
    Objects.requireNonNull(id, "id must not be null");
    Objects.requireNonNull(title, "title must not be null");
    Objects.requireNonNull(promptText, "prompt_text must not be null");
    Objects.requireNonNull(leftButton, "left_button must not be null");
    Objects.requireNonNull(rightButton, "right_button must not be null");
    if (!"anvil".equals(type)) {
      throw new IllegalArgumentException("AnvilPrompt.type must be \"anvil\", got: " + type);
    }
  }

  /**
   * Backward-compatible convenience constructor without the title-wrapper field. Delegates to the
   * canonical constructor with {@code titleDisplay = null}.
   */
  public AnvilPrompt(
      String type,
      String id,
      String title,
      String promptText,
      AnvilButton leftButton,
      AnvilButton rightButton,
      boolean sanitize) {
    this(type, id, title, promptText, leftButton, rightButton, sanitize, null);
  }
}

package dev.cyr1en.promptpaper.preset;

import com.google.gson.annotations.SerializedName;
import dev.cyr1en.promptcore.TitleConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Dialog-prompt definition: an interactive dialog matching Paper's native {@code Dialog} builder
 * shape ({@code DialogBase} + {@code DialogType}).
 *
 * <p>This is the post-refactor shape defined in {@code
 * docs/superpowers/specs/2026-06-16-dialog-ui-refactor-spec.html}. It replaces the legacy flat
 * {@code rows} array with a {@link #base()} + {@link #dialogType()} pair so the preset definition
 * exactly mirrors Paper's builder API.
 *
 * @param type the discriminator value, always {@code "dialog"}
 * @param id the unique identifier
 * @param title the dialog title (rendered into Paper's {@code title} builder field)
 * @param base optional {@code base} block (body elements + input rows); may be {@code null}
 * @param dialogType the required {@code dialog_type} block describing the action layout
 * @param sanitize whether to strip color codes from the player's input
 * @param titleDisplay optional title-wrapper config; {@code null} when not requested. Distinct from
 *     {@code title} (the dialog window title) — this controls the on-screen Adventure title shown
 *     before the dialog opens.
 */
public record DialogPrompt(
    String type,
    String id,
    String title,
    DialogBaseConfig base,
    @SerializedName("dialog_type") DialogTypeConfig dialogType,
    boolean sanitize,
    @SerializedName("title_display") TitleConfig titleDisplay,
    PromptBehavior behavior,
    boolean inline)
    implements PromptDefinition {
  /** A definition from {@code presets.json} or another trusted source, not from an inline tag. */
  public DialogPrompt(
      String type,
      String id,
      String title,
      DialogBaseConfig base,
      DialogTypeConfig dialogType,
      boolean sanitize,
      TitleConfig titleDisplay,
      PromptBehavior behavior) {
    this(type, id, title, base, dialogType, sanitize, titleDisplay, behavior, false);
  }

  /** Constructor for definitions without additional execution options. */
  public DialogPrompt(
      String type,
      String id,
      String title,
      DialogBaseConfig base,
      DialogTypeConfig dialogType,
      boolean sanitize,
      TitleConfig titleDisplay) {
    this(type, id, title, base, dialogType, sanitize, titleDisplay, null);
  }

  /** Canonical constructor. */
  public DialogPrompt {
    Objects.requireNonNull(type, "type must not be null");
    Objects.requireNonNull(id, "id must not be null");
    Objects.requireNonNull(title, "title must not be null");
    Objects.requireNonNull(dialogType, "dialog_type must not be null");
    if (!"dialog".equals(type)) {
      throw new IllegalArgumentException("DialogPrompt.type must be \"dialog\", got: " + type);
    }
    // Paper's multi-action builder throws on an empty button list, so reject it at load.
    if (dialogType.type() == DialogType.MULTI_ACTION
        && dialogType.actionsSource() == null
        && dialogType.actions().isEmpty()) {
      throw new IllegalArgumentException(
          "DialogPrompt '" + id + "' with dialog_type 'multi_action' needs at least one action");
    }
  }

  /**
   * The input rows the dialog renders and reads: the {@code base.inputs} of a {@code confirmation}
   * dialog, one answer per row. A {@code multi_action} dialog submits exactly one answer, the
   * clicked button's value or the text typed into its tab-completion fallback, so it renders no
   * input rows and any {@code base.inputs} it declares are ignored.
   */
  public List<DialogRow> renderedInputs() {
    if (dialogType.type() == DialogType.MULTI_ACTION || base == null) return List.of();
    return base.inputs();
  }

  @Override
  public List<String> validatorAliases() {
    var aliases = new ArrayList<>(PromptDefinition.super.validatorAliases());
    for (var row : renderedInputs()) {
      if (row.validatorAlias() != null) aliases.add(row.validatorAlias());
    }
    return List.copyOf(aliases);
  }

  /**
   * Backward-compatible convenience constructor without the title-wrapper field. Delegates to the
   * canonical constructor with {@code titleDisplay = null}.
   */
  public DialogPrompt(
      String type,
      String id,
      String title,
      DialogBaseConfig base,
      DialogTypeConfig dialogType,
      boolean sanitize) {
    this(type, id, title, base, dialogType, sanitize, null);
  }
}

package dev.cyr1en.promptpaper.preset;

import com.google.gson.annotations.SerializedName;
import java.util.Objects;

/**
 * Represents one element of a {@link DialogPrompt}'s body — either a plain message or an item icon
 * — mapping to a single entry in the JSON {@code base.body} array.
 *
 * <p>Field applicability depends on {@link #type()}:
 *
 * <ul>
 *   <li>{@link DialogBodyType#PLAIN_MESSAGE}: {@code content} is meaningful; {@code material},
 *       {@code amount}, and {@code itemModel} are ignored.
 *   <li>{@link DialogBodyType#ITEM}: {@code material}, {@code amount}, and optional {@code
 *       itemModel} are meaningful; {@code content} is ignored.
 * </ul>
 *
 * @param type the kind of body element
 * @param content the text for {@link DialogBodyType#PLAIN_MESSAGE}, otherwise {@code null}
 * @param material the Bukkit {@code Material} name for {@link DialogBodyType#ITEM}, otherwise
 *     {@code null}
 * @param amount the stack size for {@link DialogBodyType#ITEM}; coerced to {@code 1} when null
 * @param width optional pixel width for {@link DialogBodyType#PLAIN_MESSAGE} text wrapping; {@code
 *     null} means the client auto-calculates. Clamped to the Paper-supported range {@code [1,
 *     1024]} when present.
 * @param itemModel optional {@code minecraft:item_model} resource location for {@link
 *     DialogBodyType#ITEM}; {@code null} when unset
 */
public record DialogBodyConfig(
    DialogBodyType type,
    String content,
    String material,
    Integer amount,
    Integer width,
    @SerializedName("item_model") String itemModel) {

  /** Canonical constructor. Enforces non-null {@code type} and {@code amount >= 1}. */
  public DialogBodyConfig {
    Objects.requireNonNull(type, "type must not be null");
    if (amount == null) {
      amount = 1;
    }
    if (amount < 1) {
      throw new IllegalArgumentException("amount must be >= 1, got: " + amount);
    }
    if (width != null) {
      width = Math.max(1, Math.min(1024, width));
    }
  }

  /** Backward-compatible constructor without the itemModel field. */
  public DialogBodyConfig(
      DialogBodyType type, String content, String material, Integer amount, Integer width) {
    this(type, content, material, amount, width, null);
  }

  /** Backward-compatible constructor without the width and itemModel fields. */
  public DialogBodyConfig(DialogBodyType type, String content, String material, Integer amount) {
    this(type, content, material, amount, null, null);
  }
}

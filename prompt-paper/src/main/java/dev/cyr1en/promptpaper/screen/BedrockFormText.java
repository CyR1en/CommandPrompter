package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptui.ComponentUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/** Converts prompt text into the legacy {@code §}-coded form Bedrock CustomForm labels accept. */
public final class BedrockFormText {

  private BedrockFormText() {}

  /**
   * Formats {@code raw} for a Bedrock form field: parses {@code {br}}/{@code \\n}/{@code \n} line
   * breaks, MiniMessage tags, and {@code &}/{@code §} legacy codes via {@link ComponentUtil#mini},
   * then serializes to section-sign codes. RGB and gradient colors are downsampled to the nearest
   * named color first, so no {@code §x} hex sequences reach Bedrock.
   */
  public static String format(String raw) {
    if (raw == null || raw.isEmpty()) return "";
    var component = ComponentUtil.mini(raw);
    if (component == null) return "";
    return LegacyComponentSerializer.legacySection().serialize(toBedrockPalette(component));
  }

  /** Rewrites every explicit non-named {@link TextColor} to the nearest {@link NamedTextColor}. */
  private static Component toBedrockPalette(Component component) {
    var style = component.style();
    TextColor color = style.color();
    if (color != null && !(color instanceof NamedTextColor)) {
      style = style.color(NamedTextColor.nearestTo(color));
    }
    var children = component.children().stream().map(BedrockFormText::toBedrockPalette).toList();
    return component.children(children).style(style);
  }
}

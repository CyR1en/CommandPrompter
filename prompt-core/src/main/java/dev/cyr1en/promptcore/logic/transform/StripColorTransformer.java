package dev.cyr1en.promptcore.logic.transform;

import java.util.regex.Pattern;

/**
 * Transformer that strips Minecraft legacy color codes, hex formatting, and MiniMessage tags.
 *
 * <p>Its job is to guarantee that no formatting survives, so it removes anything shaped like a tag
 * ({@code <…>}) or a legacy code ({@code &x} or {@code §x}, in either case), even when the text was
 * not meant as formatting. This is intended; do not narrow the patterns. For example, {@code R&D}
 * becomes {@code R}, because {@code &D} is a real legacy code, and {@code I <3 you > them} loses
 * {@code <3 you >} (leaving the spaces on either side), because that text is shaped like a tag.
 */
public record StripColorTransformer() implements Transformer {

  public static final StripColorTransformer INSTANCE = new StripColorTransformer();

  private static final Pattern LEGACY_HEX_COLOR = Pattern.compile("(?i)[§&]x([§&][0-9a-f]){6}");
  private static final Pattern HASH_HEX_COLOR = Pattern.compile("(?i)[§&]#[0-9a-f]{6}");
  private static final Pattern LEGACY_COLOR = Pattern.compile("(?i)[§&][0-9a-fklmnor]");
  private static final Pattern MINIMESSAGE_TAG = Pattern.compile("<[^>]+>");

  @Override
  public SingleTransformResult transform(String input, MathMode mathMode) {
    if (input == null || input.isEmpty()) {
      return SingleTransformResult.success("");
    }
    // Removing one code can join its neighbours into another (e.g. "&&aa" or "&<x>a"), so strip
    // until nothing changes. Every changing pass shortens the bounded input, so this terminates.
    String result = input;
    String previous;
    do {
      previous = result;
      result = LEGACY_HEX_COLOR.matcher(result).replaceAll("");
      result = HASH_HEX_COLOR.matcher(result).replaceAll("");
      result = LEGACY_COLOR.matcher(result).replaceAll("");
      result = MINIMESSAGE_TAG.matcher(result).replaceAll("");
    } while (!result.equals(previous));
    return SingleTransformResult.success(result);
  }

  @Override
  public String name() {
    return "stripcolor";
  }
}

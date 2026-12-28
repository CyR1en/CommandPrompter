package dev.cyr1en.promptpaper.network;

import dev.cyr1en.promptui.ComponentUtil;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;

/** Formatted text that came over the network. */
public final class RemoteText {
  /** Any server can send a text, and a very long one can nest too deep to be read. */
  private static final int LIMIT = 150;

  /**
   * Knows only tags that change how text looks, so nothing it returns can act when a player clicks
   * it or points at it. The tags that would do that are read as nothing. All others stay text.
   */
  private static final MiniMessage LOOKS =
      MiniMessage.builder()
          .tags(
              TagResolver.resolver(
                  StandardTags.color(),
                  StandardTags.shadowColor(),
                  StandardTags.decorations(),
                  StandardTags.gradient(),
                  StandardTags.rainbow(),
                  StandardTags.transition(),
                  StandardTags.pride(),
                  StandardTags.font(),
                  StandardTags.reset(),
                  StandardTags.newline(),
                  TagResolver.resolver(
                      Set.of("click", "hover", "insert"), (arguments, context) -> Tag.styling())))
          .build();

  private RemoteText() {}

  /**
   * Reads a formatted text like {@code Skull-Name-Format}, but without any action.
   *
   * @param plain what to show, as it is, if the text is blank or too long
   */
  public static Component format(String text, String plain) {
    return text.isBlank() || text.length() > LIMIT
        ? Component.text(plain)
        : ComponentUtil.mini(text, LOOKS);
  }
}

package dev.cyr1en.promptpaper.network;

import dev.cyr1en.promptui.ComponentUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.TranslationArgument;

/** Formatted text that came over the network. */
public final class RemoteText {
  private RemoteText() {}

  /**
   * Reads the text like {@code Skull-Name-Format}, but without anything that acts when a player
   * clicks it or points at it.
   */
  public static Component format(String text) {
    return withoutActions(ComponentUtil.mini(text));
  }

  private static Component withoutActions(Component text) {
    var safe =
        text.style(style -> style.clickEvent(null).hoverEvent(null).insertion(null))
            .children(text.children().stream().map(RemoteText::withoutActions).toList());
    if (!(safe instanceof TranslatableComponent translatable)) return safe;
    return translatable.arguments(
        translatable.arguments().stream()
            .map(argument -> TranslationArgument.component(withoutActions(argument.asComponent())))
            .toList());
  }
}

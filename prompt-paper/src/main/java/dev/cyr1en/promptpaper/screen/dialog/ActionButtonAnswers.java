package dev.cyr1en.promptpaper.screen.dialog;

import dev.cyr1en.promptpaper.preset.ActionButtonConfig;
import dev.cyr1en.promptui.ComponentUtil;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/** Answers submitted by preset multi-action buttons, kept free of Paper's dialog classes. */
public final class ActionButtonAnswers {

  private ActionButtonAnswers() {}

  /**
   * The answer a static multi-action button submits: its {@code return} value, or else the text the
   * player sees on the button. The label is MiniMessage, so submitting it raw would put markup such
   * as {@code <green>Survival</green>} into the command.
   */
  public static String answerFor(ActionButtonConfig config) {
    if (config.returnValue() != null) return config.returnValue();
    return PlainTextComponentSerializer.plainText().serialize(ComponentUtil.mini(config.label()));
  }
}

package dev.cyr1en.promptpaper.hook.capability;

import java.util.function.Consumer;
import org.bukkit.entity.Player;

/**
 * Capability for substituting a native Bedrock form (for example a Geyser/Floodgate CustomForm) for
 * a Java inventory prompt. Implementations are provided by hooks and composed by {@link
 * BedrockFormService}; this interface deliberately avoids any {@code org.geysermc.*} types so it
 * stays loadable without optional plugin classes on the classpath.
 */
public interface BedrockFormProvider {

  /** Declarative single-text-input form specification, free of any Bedrock API types. */
  record TextInputForm(String title, String label, String placeholder, String defaultText) {
    public TextInputForm {
      title = title != null ? title : "";
      label = label != null ? label : "";
      placeholder = placeholder != null ? placeholder : "";
      defaultText = defaultText != null ? defaultText : "";
    }
  }

  /**
   * Returns {@code true} when this provider can serve forms to {@code player} right now.
   *
   * @param player the player to check
   */
  boolean supports(Player player);

  /**
   * Sends {@code form} to {@code player}. {@code onSubmit} receives the submitted text exactly once
   * on a valid response; {@code onClose} runs when the form is dismissed or the response is
   * invalid. Implementations may invoke either callback on a network thread.
   *
   * @return {@code true} when the form was accepted for delivery
   */
  boolean sendTextInputForm(
      Player player, TextInputForm form, Consumer<String> onSubmit, Runnable onClose);

  /** Best-effort close of any open form for {@code player}; must never throw. */
  void closeForm(Player player);
}

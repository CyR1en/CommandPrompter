package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptpaper.listener.PromptInputListener;
import io.papermc.paper.math.BlockPosition;
import java.util.List;
import net.kyori.adventure.text.Component;

/**
 * A prompt screen that takes its player's input from server events. {@link PromptInputListener}
 * calls it on the player's scheduler. Each method does nothing unless the screen uses that input.
 */
public interface PromptInputReceiver {

  /**
   * Takes a sign change the player sent.
   *
   * @param position the position of the edited sign
   * @param lines the lines the player submitted
   * @return whether the change answers this prompt; the event is then cancelled
   */
  default boolean onSignChange(BlockPosition position, List<Component> lines) {
    return false;
  }

  /** The player died or changed worlds, so the server drops the change of a sign opened before. */
  default void onSignUnreachable() {}
}

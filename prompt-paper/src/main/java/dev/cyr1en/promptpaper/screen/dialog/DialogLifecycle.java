package dev.cyr1en.promptpaper.screen.dialog;

import dev.cyr1en.promptui.ScreenResult;
import java.time.Duration;
import java.util.function.Consumer;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;

/**
 * Tracks the open/result lifecycle of a native dialog without depending on Paper's versioned dialog
 * API.
 */
public final class DialogLifecycle {

  private Consumer<ScreenResult> callback;
  private boolean open;
  private long render;

  public static boolean isOwner(Player player, Audience audience) {
    return audience instanceof Player responder
        && responder.getUniqueId().equals(player.getUniqueId());
  }

  public static Duration responseLifetime(int timeoutSeconds) {
    // The session counts ticks, so give wall-clock expiry room for slow ticks.
    return timeoutSeconds > 0
        ? Duration.ofSeconds(4L * timeoutSeconds)
        : ClickCallback.DEFAULT_LIFETIME;
  }

  /**
   * Seconds until the click callbacks of a dialog with no timeout expire. After that its buttons do
   * nothing and it cannot be closed with Escape, so the session must end then.
   */
  public static int callbackLifetimeSeconds() {
    return (int) responseLifetime(0).toSeconds();
  }

  public static ClickCallback.Options clickOptions(Duration lifetime) {
    // Paper counts a use before passing us the audience. The screen guards completion itself.
    return ClickCallback.Options.builder()
        .uses(ClickCallback.UNLIMITED_USES)
        .lifetime(lifetime)
        .build();
  }

  /** Invalidate actions from the previous page, including clicks queued on the player scheduler. */
  public void beginRender() {
    render++;
  }

  public long render() {
    return render;
  }

  public boolean isCurrent(long expectedRender) {
    return open && render == expectedRender;
  }

  /** Marks the client dialog as open. */
  public void opened() {
    open = true;
  }

  /** Returns whether the dialog is awaiting a terminal result. */
  public boolean isOpen() {
    return open;
  }

  /** Registers the single result callback. */
  public void onResult(Consumer<ScreenResult> callback) {
    this.callback = callback;
  }

  /**
   * Closes the dialog without delivering a result.
   *
   * @return whether this call transitioned an open dialog to closed
   */
  public boolean close(Runnable closeDialog) {
    if (!open) return false;
    open = false;
    callback = null;
    closeDialog.run();
    return true;
  }

  /**
   * Closes the client dialog before delivering its result. The ordering is important because the
   * result callback may immediately open the next dialog in the prompt session.
   *
   * @return whether this call completed an open dialog
   */
  public boolean finish(ScreenResult result, Runnable closeDialog) {
    if (!open) return false;
    open = false;
    var resultCallback = callback;
    callback = null;
    try {
      closeDialog.run();
    } finally {
      if (resultCallback != null) resultCallback.accept(result);
    }
    return true;
  }
}

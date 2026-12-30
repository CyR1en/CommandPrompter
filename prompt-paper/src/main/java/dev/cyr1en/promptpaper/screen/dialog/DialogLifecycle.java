package dev.cyr1en.promptpaper.screen.dialog;

import dev.cyr1en.promptui.ScreenResult;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;

/**
 * Tracks the open/result lifecycle of a native dialog without depending on Paper's versioned dialog
 * API.
 */
public final class DialogLifecycle {

  private Consumer<ScreenResult> callback;
  private boolean open;
  private boolean shown;
  private long render;

  public static boolean isOwner(Player player, Audience audience) {
    return audience instanceof Player responder
        && responder.getUniqueId().equals(player.getUniqueId());
  }

  /**
   * Whether the player currently has a non-player container inventory open (such as a chest GUI or
   * menu plugin window). Reads only the inventory type — never {@code getHolder()}, which is unsafe
   * for block inventories on Folia.
   */
  public static boolean hasOpenContainerInventory(Player player) {
    if (player == null) return false;
    var view = player.getOpenInventory();
    if (view == null) return false;
    var top = view.getTopInventory();
    if (top == null) return false;
    var type = top.getType();
    return type != null
        && type != InventoryType.CRAFTING
        && type != InventoryType.CREATIVE
        && type != InventoryType.PLAYER;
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

  /**
   * Shows the current render as soon as its content is there, which may be now. Content that comes
   * after the dialog was closed or rendered again is dropped.
   *
   * @param player runs what it is given on the player's scheduler
   * @param failed receives why the content or the dialog cannot be shown, if that turns out later.
   *     Otherwise it is thrown.
   */
  public <T> void showWhenReady(
      CompletableFuture<T> content, Executor player, Consumer<T> show, Consumer<Throwable> failed) {
    if (content.isDone()) {
      show.accept(content.join());
      return;
    }
    long expected = render;
    content.whenCompleteAsync(
        (value, missing) -> {
          if (render != expected) return;
          if (missing != null) {
            failed.accept(missing);
            return;
          }
          try {
            show.accept(value);
          } catch (Throwable error) {
            failed.accept(error);
          }
        },
        player);
  }

  /** Marks the dialog as pending a deferred open (not yet sent to the client). */
  public void beginPendingOpen() {
    open = true;
    shown = false;
  }

  /** Marks a pending dialog as sent to the client. */
  public void markShown() {
    if (open) shown = true;
  }

  /** Marks the client dialog as open and shown. */
  public void opened() {
    open = true;
    shown = true;
  }

  /** Returns whether the dialog is awaiting a terminal result (including a deferred open). */
  public boolean isOpen() {
    return open;
  }

  /** Returns whether the dialog has actually been sent to the client and is still open. */
  public boolean isShown() {
    return open && shown;
  }

  /**
   * Invalidates pending callbacks and renders without closing an already-shown client dialog, so a
   * subsequent {@link #close(Runnable)} during teardown can still dismiss it on the client.
   */
  public void invalidate() {
    render++;
    callback = null;
    if (!shown) open = false;
  }

  /**
   * Transitions a pending (not-yet-shown) open to closed when deferred opening fails or its
   * scheduler retires.
   *
   * @return whether this render was still pending open
   */
  public boolean failPendingOpen(long expectedRender) {
    if (!open || shown || render != expectedRender) return false;
    open = false;
    callback = null;
    return true;
  }

  /** Registers the single result callback. */
  public void onResult(Consumer<ScreenResult> callback) {
    this.callback = callback;
  }

  /**
   * Closes the dialog without delivering a result. One that still waits for its content never
   * opens, and {@code closeDialog} only runs if the dialog was actually shown to the client.
   *
   * @return whether this call transitioned an open dialog to closed
   */
  public boolean close(Runnable closeDialog) {
    beginRender();
    if (!open) return false;
    boolean wasShown = shown;
    open = false;
    shown = false;
    callback = null;
    if (wasShown) closeDialog.run();
    return true;
  }

  /**
   * Completes an already-shown dialog that was dismissed externally by a client screen change (such
   * as an inventory close/open or world change). Ignored while the dialog is still pending open so
   * closing a previous menu before showing the dialog does not self-cancel.
   *
   * @return whether this call completed a shown dialog
   */
  public boolean dismiss(ScreenResult result, Runnable closeDialog) {
    return dismiss(result, closeDialog, false);
  }

  /**
   * Completes a dialog that was dismissed externally. When {@code cancelPending} is {@code true}
   * (for example, player death), a dialog still waiting on its deferred open is also completed
   * without invoking {@code closeDialog}.
   *
   * @return whether this call completed the dialog
   */
  public boolean dismiss(ScreenResult result, Runnable closeDialog, boolean cancelPending) {
    if (!open || (!shown && !cancelPending)) return false;
    return finish(result, closeDialog);
  }

  /**
   * Closes the client dialog before delivering its result. The ordering is important because the
   * result callback may immediately open the next dialog in the prompt session.
   *
   * @return whether this call completed an open dialog
   */
  public boolean finish(ScreenResult result, Runnable closeDialog) {
    if (!open) return false;
    boolean wasShown = shown;
    open = false;
    shown = false;
    var resultCallback = callback;
    callback = null;
    try {
      if (wasShown) closeDialog.run();
    } finally {
      if (resultCallback != null) resultCallback.accept(result);
    }
    return true;
  }
}

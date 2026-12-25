package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormService;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenResult;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.function.Consumer;
import org.bukkit.entity.Player;

/**
 * {@link InputScreen} that substitutes a native Bedrock CustomForm (via {@link BedrockFormService})
 * for an anvil prompt. Cumulus result callbacks can arrive on Geyser/Floodgate network threads, so
 * the state machine is synchronized and results are re-delivered on the player's entity scheduler
 * before reaching the prompt pipeline.
 */
public final class BedrockFormInputScreen implements InputScreen {

  private enum State {
    NEW,
    OPENING,
    OPEN,
    COMPLETED,
    CLOSED
  }

  private final CommandPrompter plugin;
  private final Player player;
  private final BedrockFormService formService;
  private final BedrockFormProvider.TextInputForm form;
  private final long delayTicks;

  private final Object lock = new Object();
  private State state = State.NEW;
  private ScheduledTask pendingTask;
  private Runnable closeHandle;
  private Consumer<ScreenResult> callback;
  private Consumer<Throwable> openFailure;

  public BedrockFormInputScreen(
      CommandPrompter plugin,
      Player player,
      BedrockFormService formService,
      BedrockFormProvider.TextInputForm form) {
    this(plugin, player, formService, form, 0L);
  }

  public BedrockFormInputScreen(
      CommandPrompter plugin,
      Player player,
      BedrockFormService formService,
      BedrockFormProvider.TextInputForm form,
      long delayTicks) {
    this.plugin = plugin;
    this.player = player;
    this.formService = formService;
    this.form = form;
    this.delayTicks = delayTicks;
  }

  @Override
  public boolean isOpen() {
    synchronized (lock) {
      return state == State.OPENING || state == State.OPEN;
    }
  }

  @Override
  public void open() {
    synchronized (lock) {
      if (state != State.NEW) return;
      state = State.OPENING;
    }
    if (delayTicks <= 0L) {
      sendFormNow();
      return;
    }
    ScheduledTask task;
    try {
      task =
          player
              .getScheduler()
              .runDelayed(
                  plugin,
                  ignored -> sendFormNow(),
                  () -> failOpen(new IllegalStateException("Player scheduler retired")),
                  delayTicks);
    } catch (Throwable failure) {
      if (isFatal(failure)) {
        close();
        throw (Error) failure;
      }
      failOpen(failure);
      return;
    }
    if (task == null) {
      failOpen(new IllegalStateException("Player scheduler returned no task"));
      return;
    }
    boolean cancelTask = false;
    synchronized (lock) {
      if (state == State.OPENING) {
        pendingTask = task;
      } else {
        cancelTask = true;
      }
    }
    if (cancelTask) {
      runSafely(task::cancel);
    }
  }

  private void sendFormNow() {
    Runnable toClose = null;
    synchronized (lock) {
      if (state != State.OPENING) return;
      pendingTask = null;
      state = State.OPEN;
    }
    Optional<Runnable> sent;
    try {
      sent = formService.sendTextInputForm(player, form, this::onFormSubmit, this::onFormClose);
    } catch (Throwable failure) {
      sent = Optional.empty();
      if (isFatal(failure)) {
        if (delayTicks > 0L) {
          // A delayed send runs outside the caller's open() stack frame, so the owner never sees
          // the Error propagate through open(); notify onOpenFailure first so it can tear down
          // its active state before the Error unwinds the scheduled task.
          try {
            failOpen(failure);
          } catch (Throwable callbackFailure) {
            if (callbackFailure != failure) {
              failure.addSuppressed(callbackFailure);
            }
          }
        } else {
          close();
        }
        throw (Error) failure;
      }
      failOpen(failure);
      return;
    }
    if (sent.isEmpty()) {
      failOpen(new IllegalStateException("No Bedrock form provider accepted the form"));
      return;
    }
    Runnable handle = sent.get();
    synchronized (lock) {
      if (state == State.OPEN) {
        closeHandle = handle;
        return;
      }
      if (state == State.CLOSED) {
        // close() raced with the in-flight send: the form may already be visible to the
        // client, so close it outside the lock.
        toClose = handle;
      }
      // COMPLETED means a synchronous submit/close callback already finished the screen; the
      // form closed itself, so closing again could dismiss a follow-up form.
    }
    if (toClose != null) {
      runSafely(toClose);
    }
  }

  private void onFormSubmit(String value) {
    complete(ScreenResult.answer(value != null ? value : ""));
  }

  private void onFormClose() {
    complete(ScreenResult.guiExit());
  }

  private void complete(ScreenResult result) {
    Consumer<ScreenResult> cb;
    synchronized (lock) {
      if (state != State.OPEN) return;
      state = State.COMPLETED;
      closeHandle = null;
      cb = callback;
    }
    if (cb == null) return;
    deliverOnPlayerThread(cb, result);
  }

  private void deliverOnPlayerThread(Consumer<ScreenResult> cb, ScreenResult result) {
    try {
      var scheduler = player.getScheduler();
      if (scheduler == null) {
        cb.accept(result);
        return;
      }
      scheduler.run(plugin, ignored -> cb.accept(result), () -> {});
    } catch (RuntimeException e) {
      debug("Failed to schedule Bedrock form result delivery: " + e.getMessage());
    }
  }

  @Override
  public void close() {
    ScheduledTask task;
    Runnable handle;
    synchronized (lock) {
      if (state == State.CLOSED || state == State.COMPLETED) return;
      state = State.CLOSED;
      task = pendingTask;
      pendingTask = null;
      handle = closeHandle;
      closeHandle = null;
    }
    if (task != null) {
      runSafely(task::cancel);
    }
    if (handle != null) {
      runSafely(handle);
    }
  }

  private void failOpen(Throwable failure) {
    ScheduledTask task;
    Consumer<Throwable> cb;
    synchronized (lock) {
      if (state != State.OPENING && state != State.OPEN) return;
      state = State.CLOSED;
      task = pendingTask;
      pendingTask = null;
      closeHandle = null;
      cb = openFailure;
    }
    if (task != null) {
      runSafely(task::cancel);
    }
    if (cb != null) {
      cb.accept(failure);
    }
  }

  private void runSafely(Runnable action) {
    try {
      action.run();
    } catch (Throwable t) {
      if (t instanceof Error) throw (Error) t;
      debug("Bedrock form cleanup failed: " + t.getMessage());
    }
  }

  /**
   * Provider fault isolation covers {@link RuntimeException}, {@link LinkageError}, and {@link
   * ServiceConfigurationError}; anything more severe (e.g. {@link OutOfMemoryError}) must still
   * propagate after the screen is closed — without triggering the open-failure fallback.
   */
  private static boolean isFatal(Throwable failure) {
    return failure instanceof Error
        && !(failure instanceof LinkageError)
        && !(failure instanceof ServiceConfigurationError);
  }

  private void debug(String message) {
    PluginLogger logger = plugin != null ? plugin.getPluginLogger() : null;
    if (logger != null) {
      logger.debug(message);
    }
  }

  @Override
  public void onResult(Consumer<ScreenResult> callback) {
    synchronized (lock) {
      this.callback = callback;
    }
  }

  @Override
  public void onOpenFailure(Consumer<Throwable> callback) {
    synchronized (lock) {
      this.openFailure = callback;
    }
  }
}

package dev.cyr1en.promptpaper.engine;

import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenResult;
import java.util.function.Consumer;
import org.bukkit.entity.Player;

/** Keeps the callbacks after close so tests can deliver duplicate and out-of-order events. */
class CallbackScreen implements InputScreen {
  private Consumer<ScreenResult> result;
  private Consumer<Throwable> failure;
  private boolean open;

  static CallbackScreen current(ScreenManager manager, Player player) {
    return (CallbackScreen) manager.getActiveScreen(player);
  }

  void deliver(ScreenResult value) {
    open = false;
    result.accept(value);
  }

  void fail(Throwable error) {
    failure.accept(error);
  }

  @Override
  public void open() {
    open = true;
  }

  @Override
  public void close() {
    open = false;
  }

  @Override
  public boolean isOpen() {
    return open;
  }

  @Override
  public void onResult(Consumer<ScreenResult> callback) {
    result = callback;
  }

  @Override
  public void onOpenFailure(Consumer<Throwable> callback) {
    failure = callback;
  }
}

package dev.cyr1en.promptpaper.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * A call to a fast-path script on a thread of its own, which keeps its runtime busy. Its regex
 * backtracks, and each further letter of the answer doubles the time it takes. The call runs for
 * about 1.6 s or more, unless the JVM pauses several times in a row while {@link #start} measures,
 * which can cut it to 0.2 s.
 */
public final class SlowFastPathCall implements AutoCloseable {

  private final FutureTask<Object> call;

  private SlowFastPathCall(FutureTask<Object> call) {
    this.call = call;
  }

  /** Starts the call and returns once its regex is running. */
  public static SlowFastPathCall start(JsRuntime runtime) throws Exception {
    var input = runtime.bindingPrefix() + "input";
    var script = runtime.compile("slow", "/^(a+)+$/.test('" + input + "')");
    assertTrue(script.fastPath());

    int letters = 15;
    long slow = TimeUnit.MILLISECONDS.toNanos(100);
    long nanos;
    do {
      var answer = "a".repeat(++letters) + "!";
      // A pause of the JVM makes one call look slow, so a length counts as slow only when three
      // calls in a row are.
      nanos = Long.MAX_VALUE;
      for (int call = 0; call < 3 && nanos >= slow; call++) {
        var start = System.nanoTime();
        assertEquals(false, script.evaluate(Map.of(input, answer), null, null));
        nanos = System.nanoTime() - start;
      }
    } while (nanos < slow);

    var slowAnswer = "a".repeat(letters + 4) + "!";
    var call = new FutureTask<Object>(() -> script.evaluate(Map.of(input, slowAnswer), null, null));
    var thread = Thread.ofPlatform().daemon().name("slow fast-path call").start(call);
    while (!matches(thread)) {
      assertTrue(thread.isAlive(), "the slow call ended before its regex was seen running");
      Thread.sleep(1);
    }
    return new SlowFastPathCall(call);
  }

  private static boolean matches(Thread thread) {
    return Arrays.stream(thread.getStackTrace())
        .anyMatch(frame -> frame.getClassName().contains(".regexp.joni."));
  }

  public boolean isRunning() {
    return !call.isDone();
  }

  /** Waits until the call ends, so it slows no later test. */
  @Override
  public void close() throws Exception {
    assertEquals(false, call.get(5, TimeUnit.MINUTES));
  }
}

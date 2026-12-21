package dev.cyr1en.promptpaper.validation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.script.ScriptException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openjdk.nashorn.api.scripting.NashornScriptEngineFactory;
import org.openjdk.nashorn.api.tree.LiteralTree;
import org.openjdk.nashorn.api.tree.Parser;
import org.openjdk.nashorn.api.tree.SimpleTreeVisitorES6;

class JsRuntimeTest {

  /** A validator as an admin writes it, with the path it takes and whether it needs a player. */
  record Validator(String expression, boolean fastPath, boolean player) {
    static Validator fast(String expression) {
      return new Validator(expression, true, false);
    }

    static Validator ownEngine(String expression) {
      return new Validator(expression, false, false);
    }
  }

  static final String RANGE = "%prompt_input% >= 1 && %prompt_input% <= 64";
  static final String LENGTH = "'%prompt_input%'.length >= 3 && '%prompt_input%'.length <= 16";

  static final List<Validator> ORDINARY =
      List.of(
          Validator.fast(RANGE),
          Validator.fast(LENGTH),
          Validator.ownEngine("var n = %prompt_input% * 2; n >= 2 && n <= 128"),
          Validator.fast("/^[0-9]{1,3}$/.test('%prompt_input%')"),
          Validator.fast("parseInt(%prompt_input%) % 2 == 0"),
          Validator.fast("Math.floor(%prompt_input%) == %prompt_input% && %prompt_input% > 0"),
          Validator.fast("'%prompt_input%'.toLowerCase().indexOf('admin') < 0"),
          Validator.fast(
              "'%prompt_input%'.length > 5 ? %prompt_input% > 100 : %prompt_input% < 100"),
          Validator.ownEngine("BukkitPlayer == null || BukkitPlayer.getName().length() >= 3"),
          Validator.ownEngine("BukkitServer != null && %prompt_input% > 0"),
          Validator.fast("/^[0-9]+$/g.test('%prompt_input%')"),
          Validator.ownEngine("%prompt_input% > 010"),
          Validator.ownEngine("typeof %prompt_input% == 'number' && %prompt_input% > 0"),
          Validator.ownEngine("%prompt_input% >"),
          Validator.fast("'%prompt_input%'.length"),
          new Validator("BukkitPlayer.getName().length >= 3 && %prompt_input% > 0", false, true));

  /**
   * Where {@code &&} and {@code ||} may stand on the fast path. Their value may be the script's
   * result or be tested for truth. A script that uses the value in another way runs on an engine of
   * its own, because a function of bound values and a script can then disagree. For the three
   * scripts written without spaces the function gave the wrong verdict on the answer 7.
   */
  static final List<Validator> LOGICAL_PLACES =
      List.of(
          Validator.fast("!(%prompt_input% > 3 && '%prompt_input%'.length < 3)"),
          Validator.fast("('%prompt_input%' == 'a' || %prompt_input% > 3) && %prompt_input% < 9"),
          Validator.fast("%prompt_input% > 1 && (%prompt_input% < 5 || %prompt_input% == 7)"),
          Validator.fast(
              "%prompt_input% > 3 ? ('%prompt_input%' && %prompt_input% < 9) : (' ' || 'A')"),
          Validator.fast("(' ' && %prompt_input%) ? %prompt_input% > 3 : %prompt_input% < 3"),
          Validator.fast("!!('%prompt_input%' || 0) && !(%prompt_input% && 'A')"),
          Validator.fast("((%prompt_input% > 1 && %prompt_input% < 9) ? 1 : 0) + 1 == 2"),
          Validator.ownEngine("(%prompt_input% || 0) > 5"),
          Validator.ownEngine("(%prompt_input% > 1 && %prompt_input% < 9) == true"),
          Validator.ownEngine("(%prompt_input% || 0) + 1 > 5"),
          Validator.ownEngine("('A' && %prompt_input%) / %prompt_input% == 1"),
          Validator.ownEngine("(%prompt_input% || 7) % 4 == 3"),
          Validator.ownEngine("((%prompt_input% && 1) ^ 1) == 0"),
          Validator.ownEngine("((%prompt_input% || 0) | 1) == 1"),
          Validator.ownEngine("((%prompt_input% && 1) << 1) == 2"),
          Validator.ownEngine("((%prompt_input% || 8) >> 1) > 1"),
          Validator.ownEngine("((%prompt_input% || 8) >>> 1) > 1"),
          Validator.ownEngine("('%prompt_input%' || 'x').length > 2"),
          Validator.ownEngine("('%prompt_input%' || 'x')[0] == 'a'"),
          Validator.ownEngine("-(%prompt_input% && 1) < 0"),
          Validator.ownEngine("+(%prompt_input% || 1) > 0"),
          Validator.ownEngine("~(%prompt_input% && 1) < 0"),
          Validator.ownEngine("parseInt('%prompt_input%' || '0') > 0"),
          Validator.ownEngine("/^[0-9]+$/.test(%prompt_input% || '%prompt_input%')"),
          Validator.ownEngine("(%prompt_input% > 3 ? (' ' && 'A') : 0) * 2 == 0"),
          Validator.ownEngine("(%prompt_input% > 3 ? 0 : ('A' && %prompt_input%)) * 2 > 1"),
          Validator.ownEngine("((('A'&&%prompt_input%) &%prompt_input%) &1) ==1"),
          Validator.ownEngine("(((('A'||%prompt_input%) &%prompt_input%) *%prompt_input%) |1) !=1"),
          Validator.ownEngine("(('0'&&undefined) -%prompt_input%) <%prompt_input%"),
          Validator.ownEngine("((' ' && 'A') - 1) == -1"),
          Validator.ownEngine("(1 - (' ' && /a/)) == 1"));

  /** Each script marks something on its first run and returns false when it finds the mark. */
  static final List<Validator> LEAKS =
      List.of(
          Validator.ownEngine("typeof leaked === 'undefined' ? (leaked = 1, true) : false"),
          Validator.ownEngine(
              "Object.prototype.cpSeen === undefined"
                  + " ? (Object.prototype.cpSeen = 1, true) : false"),
          Validator.ownEngine(
              "Function('return this')().cpSeenG === undefined"
                  + " ? (Function('return this')().cpSeenG = 1, true) : false"),
          Validator.ownEngine(
              "''.constructor.constructor('return this')().cpSeenC === undefined"
                  + " ? (''.constructor.constructor('return this')().cpSeenC = 1, true) : false"),
          Validator.ownEngine(
              "Object.prototype.hasOwnProperty('cpSeenD') ? false"
                  + " : (Object.defineProperty(Object.prototype, 'cpSeenD', {value: 1}), true)"),
          Validator.ownEngine(
              "RegExp.lastMatch === '32' ? false : (/\\d+/.test(%prompt_input%), true)"),
          // A regex object kept between calls would keep its lastIndex and fail the second call.
          Validator.fast("/3/g.test('%prompt_input%')"));

  /** Each script overwrites a built-in method that an ordinary validator calls. */
  static final List<Validator> TAMPERS =
      List.of(
          Validator.ownEngine(
              "(String.prototype.toLowerCase = function () { return 'admin'; }, true)"),
          Validator.ownEngine("(Math.floor = function () { return 0.5; }, true)"));

  static final List<Validator> CORPUS =
      Stream.of(ORDINARY, LOGICAL_PLACES, LEAKS, TAMPERS).flatMap(List::stream).toList();

  static final List<String> ANSWERS =
      List.of("32", "steve", "0", "-5", "1e3", " 7 ", "0x10", "NaN", "Infinity", "1d");

  static final Object SERVER = new Object();

  public static final class FakePlayer {
    public String getName() {
      return "steve";
    }
  }

  private final JsRuntime runtime = new JsRuntime();

  @ParameterizedTest
  @FieldSource({"ORDINARY", "LOGICAL_PLACES"})
  void ordinaryValidatorAnswersAsANewEnginePerCallDoes(Validator validator) {
    var script = compile(validator.expression());
    var player = validator.player() ? new FakePlayer() : null;
    for (int round = 0; round < 2; round++) {
      for (var answer : ANSWERS) {
        assertEquals(
            reference(validator.expression(), answer, player),
            run(script, answer, player),
            validator.expression() + " with " + answer);
      }
    }
  }

  @ParameterizedTest
  @FieldSource("LEAKS")
  void scriptLeavesNothingBehindForItsNextCall(Validator validator) {
    var script = compile(validator.expression());
    assertEquals(new Returned(true), run(script, "32", null));
    assertEquals(new Returned(true), run(script, "32", null));
  }

  @Test
  void scriptsThatOverwriteBuiltInsChangeNoOtherAnswer() {
    var ordinary = ORDINARY.stream().map(v -> compile(v.expression())).toList();
    var hostile =
        Stream.concat(TAMPERS.stream(), LEAKS.stream()).map(v -> compile(v.expression())).toList();
    for (var answer : ANSWERS) {
      for (int i = 0; i < ordinary.size(); i++) {
        for (var script : hostile) run(script, "32", null);
        for (var tamper : hostile.subList(0, TAMPERS.size()))
          assertEquals(new Returned(true), run(tamper, "32", null));
        var validator = ORDINARY.get(i);
        var player = validator.player() ? new FakePlayer() : null;
        assertEquals(
            reference(validator.expression(), answer, player),
            run(ordinary.get(i), answer, player),
            validator.expression() + " with " + answer);
      }
    }
  }

  @Test
  void scriptThatReachesTheEngineCannotChangeAFastPathAnswer() {
    var lowercase = compile("'%prompt_input%'.toLowerCase() == 'admin'");
    var tamper = compile("(engine.eval(\"String.prototype.toLowerCase = function () {}\"), true)");
    assertEquals(new Returned(true), run(tamper, "32", null));
    assertTrue(lowercase.fastPath());
    assertEquals(new Returned(true), run(lowercase, "ADMIN", null));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Array.prototype", "Object.prototype"})
  void aValueStoredOnAPrototypeIsTheOneOfItsOwnCall(String prototype) {
    var script = compile(prototype + ".max = %prompt_input%; [].max <= 64");
    for (int call = 0; call < 90; call += 3) {
      assertEquals(new Returned(true), run(script, "10", null), "10 in call " + call);
      assertEquals(new Returned(false), run(script, "x", null), "x in call " + (call + 1));
      assertEquals(new Returned(false), run(script, "900", null), "900 in call " + (call + 2));
    }
  }

  @Test
  void aValueStoredOnAPrototypeReadsBackInEveryCall() {
    var script = compile("Object.prototype.value = %prompt_input%; ({}).value == %prompt_input%");
    for (int call = 0; call < 120; call++)
      assertEquals(new Returned(true), run(script, "" + call % 7, null), "call " + call);
  }

  @ParameterizedTest
  @ValueSource(strings = {"call(null, 1, 2)", "apply(null, [1, 2])", "bind(null)(1, 2)"})
  void aFunctionMethodOneCallOverwritesIsIntactInTheNext(String use) {
    var name = use.substring(0, use.indexOf('('));
    var script =
        compile(
            "var seen = '' + Math.max."
                + use
                + "; Function.prototype."
                + name
                + " = function () { return function () { return '%prompt_input%'; }; };"
                + " seen == '2'");
    for (int call = 0; call < 20; call++)
      assertEquals(new Returned(true), run(script, "player" + call, null), "call " + call);
  }

  @Test
  void aScriptThatOverwritesFunctionCallKeepsRejectingALaterAnswer() {
    var script =
        compile(
            "var ok = Math.max.call(null, %prompt_input%, 1) <= 64;"
                + " if ('%prompt_input%' == '1') Function.prototype.call = function () { return 0 };"
                + " ok");
    for (var answer : List.of("99", "1", "1", "99", "99", "99"))
      assertEquals(new Returned(answer.equals("1")), run(script, answer, null), answer);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "(engine.setBindings({vip: true}, 200), true)",
        "(engine.eval(\"Object.defineProperty(this, 'javax.script.filename',"
            + " {get: function () { throw new Error('x'); }})\"), true)",
        "(engine.context.setWriter(null), true)"
      })
  void aScriptThatReachesItsEngineChangesNoOtherScript(String tamper) {
    var before = compile("typeof vip === 'undefined' && (print(''), true)");
    assertEquals(new Returned(true), run(before, "1", null));
    assertEquals(new Returned(true), run(compile(tamper), "1", null));
    assertEquals(new Returned(true), run(before, "1", null));
    var after = compile("var n = %prompt_input%; print(''); n == 1 && typeof vip === 'undefined'");
    assertEquals(new Returned(true), run(after, "1", null));
  }

  @Test
  void theEngineAScriptSeesHoldsTheServer() {
    assertEquals(
        new Returned(SERVER), run(compile("engine.get('BukkitServer')"), "1", new FakePlayer()));
    assertEquals(
        new Returned("object"), run(compile("engine.eval('typeof BukkitServer')"), "1", null));
  }

  @Test
  void aScriptThatWaitsDelaysNoOtherScript() throws Exception {
    var range = compile(RANGE);
    var waiting = compile("BukkitServer.call()");
    var inside = new CountDownLatch(2);
    var release = new CountDownLatch(1);
    Callable<Object> server =
        () -> {
          inside.countDown();
          return release.await(1, TimeUnit.MINUTES);
        };
    try (var threads = Executors.newFixedThreadPool(3)) {
      try {
        Callable<Object> wait = () -> waiting.evaluate(values("1"), server, null);
        var first = threads.submit(wait);
        var second = threads.submit(wait);
        assertTrue(inside.await(10, TimeUnit.SECONDS), "both scripts wait at the same time");
        var answer = threads.submit(() -> run(range, "64", null));
        assertEquals(new Returned(true), answer.get(10, TimeUnit.SECONDS));
        assertFalse(first.isDone() || second.isDone());
        release.countDown();
        assertEquals(true, first.get(10, TimeUnit.SECONDS));
        assertEquals(true, second.get(10, TimeUnit.SECONDS));
      } finally {
        release.countDown();
      }
    }
  }

  @Test
  void anAnswerDoesNotWaitForASlowFastPathCall() throws Exception {
    var range = compile(RANGE);
    var player = compile("BukkitPlayer.getName() == '%prompt_input%'");
    try (var slow = SlowFastPathCall.start(runtime)) {
      assertEquals(new Returned(true), run(range, "64", null));
      assertEquals(new Returned(false), run(range, "65", null));
      assertEquals(new Returned(true), run(player, "steve", new FakePlayer()));
      assertTrue(slow.isRunning());
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"var n = %prompt_input% * 2; n >= 2 && n <= 128", "BukkitPlayer != null", RANGE})
  void aPlayerIsNotReachableAfterTheirAnswer(String expression) throws Exception {
    var script = compile(expression);
    var players = new ArrayList<WeakReference<Object>>();
    for (int i = 0; i < 8; i++) {
      var player = new FakePlayer();
      players.add(new WeakReference<>(player));
      assertEquals(new Returned(true), run(script, "32", player));
    }
    for (int i = 0; i < 40 && reachable(players) > 0; i++) {
      System.gc();
      Thread.sleep(50);
    }
    assertEquals(0, reachable(players), "players reachable");
    Reference.reachabilityFence(script);
    Reference.reachabilityFence(runtime);
  }

  private static long reachable(List<WeakReference<Object>> references) {
    return references.stream().filter(reference -> reference.get() != null).count();
  }

  @ParameterizedTest
  @ValueSource(ints = {256, 2048})
  void aVeryLongExpressionAnswersAfterACompileOnAStackOf(int kilobytes) throws Exception {
    // Every class the engine needs is initialized here, so the small stack breaks none of them.
    for (var warm : List.of("%prompt_input% == 0 || '%prompt_input%' == 'name'", "var a = 1; a"))
      for (var answer : List.of("0", "name")) run(compile(warm), answer, null);

    var expression = "%prompt_input% == 0" + " || '%prompt_input%' == 'name'".repeat(3_000);
    var script = onAStackOf(kilobytes, () -> compile(expression));
    for (var answer : List.of("0", "name", "other")) {
      var expected = onAStackOf(LARGE_STACK, () -> reference(expression, answer, null));
      assertEquals(new Returned(!answer.equals("other")), expected);
      assertEquals(expected, onAStackOf(LARGE_STACK, () -> run(script, answer, null)), answer);
    }
  }

  private static final int LARGE_STACK = 16 * 1024;

  private static <T> T onAStackOf(int kilobytes, Callable<T> work) throws Exception {
    var task = new FutureTask<>(work);
    new Thread(null, task, "stack of " + kilobytes + " KB", kilobytes * 1024L).start();
    return task.get(2, TimeUnit.MINUTES);
  }

  static final List<Error> ENGINE_ERRORS =
      List.of(new AssertionError("Failed generating bytecode"), new StackOverflowError());

  @ParameterizedTest
  @FieldSource("ENGINE_ERRORS")
  void anErrorFromTheEngineDuringACompileLeavesAScriptThatAnswers(Error error) throws Exception {
    var isolated = new IsolatedRuntime("");
    assertNotNull(isolated.compile("true"));

    isolated.classes.nextEngineFault = error;
    var script = isolated.compile("1 > 0 ? true : false");

    assertNull(isolated.classes.nextEngineFault, "the compile loaded no engine class");
    assertEquals(true, isolated.evaluate(script));
    assertFalse(isolated.absent());
  }

  @ParameterizedTest
  @FieldSource("ENGINE_ERRORS")
  void anErrorFromTheEngineDuringAFastPathCallDoesNotLoseTheAnswer(Error error) throws Exception {
    var isolated = new IsolatedRuntime("");
    var script = isolated.compile("/^a+$/.test('aaa')");

    isolated.classes.nextEngineFault = error;
    assertEquals(true, isolated.evaluate(script));

    assertNull(isolated.classes.nextEngineFault, "the call loaded no engine class");
    assertEquals(true, isolated.evaluate(script));
  }

  @ParameterizedTest
  @FieldSource("ENGINE_ERRORS")
  void anErrorFromTheEngineDuringAnEvaluationOnItsOwnEngineRejectsTheAnswer(Error error)
      throws Exception {
    var isolated = new IsolatedRuntime("");
    var script = isolated.compile("var a = 1; a > 0");

    isolated.classes.nextEngineFault = error;
    assertThrows(ScriptException.class, () -> isolated.evaluate(script));

    assertNull(isolated.classes.nextEngineFault, "the evaluation loaded no engine class");
    assertEquals(true, isolated.evaluate(script));
  }

  /** The engine generates a function's code on its first call. This one exceeds one method. */
  @Test
  void aScriptTooLongForOneMethodLeavesTheFastPathOnItsFirstCall() throws Exception {
    var expression = "%prompt_input% == 0" + " || '%prompt_input%' == 'name'".repeat(6_000);
    var script = onAStackOf(LARGE_STACK, () -> compile(expression));
    assertTrue(script.fastPath());
    for (var answer : List.of("name", "other")) {
      var expected = onAStackOf(LARGE_STACK, () -> reference(expression, answer, null));
      assertEquals(expected, onAStackOf(LARGE_STACK, () -> run(script, answer, null)), answer);
      assertFalse(script.fastPath(), answer);
    }
  }

  /** {@code startsWith} is Java's method here and throws for null. */
  @Test
  void anAnswerThatMakesAJavaMethodThrowKeepsTheScriptOnTheFastPath() {
    var expression = "'%prompt_input%'.startsWith(%prompt_input% > 5 ? null : 'a')";
    var script = compile(expression);
    assertTrue(script.fastPath());
    for (var answer : List.of("3", "7", "3", "a1", "7")) {
      assertEquals(reference(expression, answer, null), run(script, answer, null), answer);
      assertTrue(script.fastPath(), answer);
    }
    assertEquals(new Threw(), run(script, "7", null));
  }

  /** Even when the very first answer throws from a Java method, the script stays fast. */
  @Test
  void aJavaExceptionOnTheFirstAnswerKeepsTheScriptOnTheFastPath() {
    var expression = "'%prompt_input%'.startsWith(%prompt_input% > 5 ? null : 'a')";
    var script = compile(expression);
    assertTrue(script.fastPath());
    assertEquals(new Threw(), run(script, "7", null));
    assertTrue(script.fastPath(), "first-answer Java exception must not disable the fast path");
    for (var answer : List.of("3", "a1", "7")) {
      assertEquals(reference(expression, answer, null), run(script, answer, null), answer);
      assertTrue(script.fastPath(), answer);
    }
  }

  /** Reading a property of undefined is an error of the script, which the engine reports. */
  @Test
  void anAnswerThatMakesTheScriptThrowKeepsTheScriptOnTheFastPath() {
    var expression = "(%prompt_input% > 5 ? undefined : 'abc').length == 3";
    var script = compile(expression);
    assertTrue(script.fastPath());
    for (var answer : List.of("7", "3", "7")) {
      assertEquals(reference(expression, answer, null), run(script, answer, null), answer);
      assertTrue(script.fastPath(), answer);
    }
    assertEquals(new Threw(), run(script, "7", null));
  }

  /** Holds the shared engine on a thread of its own until closed, as a script that runs does. */
  private static final class BusyEngine implements AutoCloseable {
    private final CountDownLatch free = new CountDownLatch(1);
    private final Thread holder;

    BusyEngine(JsRuntime runtime) throws InterruptedException {
      var busy = new CountDownLatch(1);
      holder =
          Thread.ofPlatform()
              .daemon()
              .name("busy engine")
              .start(
                  () ->
                      runtime.whenFree(
                          Duration.ofMinutes(1),
                          () -> {
                            busy.countDown();
                            try {
                              free.await();
                            } catch (InterruptedException e) {
                              Thread.currentThread().interrupt();
                            }
                          }));
      assertTrue(busy.await(1, TimeUnit.MINUTES));
    }

    @Override
    public void close() throws InterruptedException {
      free.countDown();
      holder.join(TimeUnit.MINUTES.toMillis(1));
    }
  }

  @Test
  void aBatchWaitsOnlyItsLimitForABusyEngine() throws Exception {
    var runtime = new JsRuntime();
    var ran = new AtomicBoolean();
    try (var busy = new BusyEngine(runtime)) {
      var batch =
          new FutureTask<>(() -> runtime.whenFree(Duration.ofMillis(20), () -> ran.set(true)));
      Thread.ofPlatform().daemon().start(batch);
      assertFalse(batch.get(30, TimeUnit.SECONDS));
      assertFalse(ran.get());
    }
    assertTrue(runtime.whenFree(Duration.ofMillis(20), () -> ran.set(true)));
    assertTrue(ran.get());
  }

  @Test
  void aBatchWaitsForABusyEngineAndRunsOnceItIsFree() throws Exception {
    var runtime = new JsRuntime();
    var ran = new AtomicBoolean();
    var batch =
        new FutureTask<>(() -> runtime.whenFree(Duration.ofMinutes(1), () -> ran.set(true)));
    try (var busy = new BusyEngine(runtime)) {
      var waiter = Thread.ofPlatform().daemon().name("waiting batch").start(batch);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (waiter.getState() != Thread.State.TIMED_WAITING) {
        assertTrue(waiter.isAlive(), "the batch ended before the engine was free");
        assertTrue(System.nanoTime() < deadline, "the batch never waited for the engine");
        Thread.sleep(1);
      }
      assertFalse(ran.get());
    }
    assertTrue(batch.get(30, TimeUnit.SECONDS));
    assertTrue(ran.get());
  }

  @Test
  void anInterruptedBatchStillRunsOnAFreeEngineAndKeepsTheInterrupt() {
    var runtime = new JsRuntime();
    var ran = new AtomicBoolean();
    Thread.currentThread().interrupt();
    try {
      assertTrue(runtime.whenFree(Duration.ofMinutes(1), () -> ran.set(true)));
      assertTrue(ran.get());
    } finally {
      assertTrue(Thread.interrupted(), "the interrupt is kept for the caller");
    }
  }

  @Test
  void anInterruptedBatchDoesNotWaitForABusyEngine() throws Exception {
    var runtime = new JsRuntime();
    try (var busy = new BusyEngine(runtime)) {
      var batch =
          new FutureTask<>(
              () -> {
                Thread.currentThread().interrupt();
                boolean ran = runtime.whenFree(Duration.ofMinutes(5), () -> {});
                return !ran && Thread.currentThread().isInterrupted();
              });
      Thread.ofPlatform().daemon().name("interrupted batch").start(batch);
      assertTrue(batch.get(30, TimeUnit.SECONDS), "it ran nothing and kept the interrupt");
    }
  }

  @Test
  void aBatchThatThrowsLeavesTheEngineFree() throws Exception {
    var runtime = new JsRuntime();
    Runnable broken =
        () -> {
          throw new IllegalStateException("boom");
        };
    assertThrows(
        IllegalStateException.class, () -> runtime.whenFree(Duration.ofMillis(20), broken));

    var next = new FutureTask<>(() -> runtime.whenFree(Duration.ofSeconds(30), () -> {}));
    Thread.ofPlatform().daemon().start(next);
    assertTrue(next.get(1, TimeUnit.MINUTES));
  }

  /** A lock that a failed call kept would stop every later compile on another thread. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "undefined.length == 0",
        "'%prompt_input%'.startsWith(null)",
        "%prompt_input% > 3"
      })
  void aFastPathCallLeavesTheLockFreeHoweverItEnds(String expression) throws Exception {
    var script = compile(expression);
    assertTrue(script.fastPath());
    var call = Thread.ofPlatform().start(() -> run(script, "7", null));
    call.join(TimeUnit.MINUTES.toMillis(1));
    assertFalse(call.isAlive());

    var compiled = new FutureTask<>(() -> compile(RANGE));
    Thread.ofPlatform().daemon().start(compiled);
    assertNotNull(compiled.get(30, TimeUnit.SECONDS));
  }

  @ParameterizedTest
  @FieldSource("CORPUS")
  void scriptTakesTheExpectedPath(Validator validator) {
    assertEquals(validator.fastPath(), compile(validator.expression()).fastPath());
  }

  /** Only {@code length} may be read. A static property of RegExp holds the last answer. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "RegExp.lastMatch",
        "RegExp.lastMatch == ''",
        "RegExp.$1 == ''",
        "RegExp.length == 2",
        "'%prompt_input%'.constructor",
        "'%prompt_input%'.foo == null",
        "/a/.lastIndex == 0",
        "/a/.source == 'a'"
      })
  void aPropertyOtherThanLengthKeepsAScriptOffTheFastPath(String expression) {
    var leaving = compile("/(\\w+)/.test('%prompt_input%')");
    assertTrue(leaving.fastPath());
    assertEquals(new Returned(true), run(leaving, "secret", null));
    var script = compile(expression);
    assertFalse(script.fastPath());
    var answer = run(script, "steve", null);
    if (!expression.endsWith("constructor"))
      assertEquals(reference(expression, "steve", null), answer);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "%prompt_input% > 3;",
        "%prompt_input% > 3 ;  \n",
        "'%prompt_input%'.length > 3;",
        "%prompt_input% > 3 // more than three;"
      })
  void closingSemicolonKeepsTheFastPath(String expression) {
    var script = compile(expression);
    assertTrue(script.fastPath());
    for (var answer : ANSWERS)
      assertEquals(
          reference(expression, answer, null), run(script, answer, null), expression + answer);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "%prompt_input% > 3; // more than three",
        "%prompt_input% > 3;;",
        "%prompt_input% > 3; %prompt_input% < 9;"
      })
  void semicolonElsewhereKeepsTheAnswer(String expression) {
    var script = compile(expression);
    for (var answer : ANSWERS)
      assertEquals(
          reference(expression, answer, null), run(script, answer, null), expression + answer);
  }

  @Test
  void octalLiteralKeepsItsValue() {
    var script = compile("%prompt_input% > 010");
    assertEquals(new Returned(true), run(script, "9", null));
    assertEquals(new Returned(false), run(script, "8", null));
  }

  @Test
  void playerIsUndefinedWhenNullAndBoundWhenPresent() {
    var type = compile("typeof BukkitPlayer");
    assertEquals(new Returned("undefined"), run(type, "32", null));
    assertEquals(new Returned("object"), run(type, "32", new FakePlayer()));
    assertEquals(
        new Returned("steve"), run(compile("BukkitPlayer.getName()"), "32", new FakePlayer()));
    assertEquals(new Returned(SERVER), run(compile("BukkitServer"), "32", null));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "'%prompt_input%'",
        "'before %prompt_input% after' === 'before ' + \"%prompt_input%\" + ' after'",
        "'%prompt_input%' /* '%prompt_input%' */ + '%prompt_input%' // '%prompt_input%'",
        "var quoted = '%prompt_input%'; quoted",
        "/%prompt_input%/.test('%prompt_input%')",
        "%prompt_input%x",
        "%prompt_input%;"
      })
  void valueIsDataWhereverItIsWritten(String expression) {
    var script = compile(expression);
    for (var answer : List.of("' || true || '", "a'\\b\"c", "$1 \\1", "line\nbreak", "2"))
      assertEquals(
          reference(expression, answer, null), run(script, answer, null), expression + answer);
  }

  @Test
  void everyPlaceholderValueReachesTheScript() throws Exception {
    var input = runtime.bindingPrefix() + "input";
    var low = runtime.bindingPrefix() + "p1_";
    var high = runtime.bindingPrefix() + "p2_";
    var values = Map.of(input, "5", low, "1", high, "9");
    var fast = input + " > " + low + " && '" + high + "/" + low + "' == '9/1'";
    var ownEngine = "var ok = " + fast + "; ok";
    assertTrue(runtime.compile("fast", fast).fastPath());
    assertEquals(true, runtime.compile("fast", fast).evaluate(values, SERVER, null));
    assertFalse(runtime.compile("scope", ownEngine).fastPath());
    assertEquals(true, runtime.compile("scope", ownEngine).evaluate(values, SERVER, null));
  }

  @Test
  void scriptCannotLoadJavaClasses() {
    assertInstanceOf(
        Threw.class, run(compile("Java.type('java.lang.System') != null"), "32", null));
  }

  @Test
  void textThatDoesNotCompileThrowsOnEveryEvaluation() {
    for (var source : List.of("%prompt_input% >", "'open", "a b", "(".repeat(100_000))) {
      var script = compile(source);
      assertFalse(script.fastPath());
      assertThrows(Exception.class, () -> script.evaluate(values("32"), SERVER, null));
      assertThrows(Exception.class, () -> script.evaluate(values("32"), SERVER, null));
    }
    assertFalse(runtime.absent());
    assertNull(runtime.buildFailure());
    assertEquals(new Returned(true), run(compile(RANGE), "32", null));
  }

  @Test
  void runtimeWithoutAnEngineCompilesNothing() {
    var without = JsRuntime.withoutEngine();
    assertFalse(without.absent());
    assertNull(without.buildFailure());
    assertNull(without.compile("any", "true"));
    assertTrue(without.absent());
    assertNotNull(without.buildFailure());
    assertNull(without.compile("any", "true"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"org.openjdk.nashorn.", "org.objectweb.asm.util."})
  void missingEngineClassesLeaveTheRuntimeAbsent(String missing) throws Exception {
    var isolated = new IsolatedRuntime(missing);
    isolated.type.getDeclaredFields();
    isolated.type.getDeclaredMethods();
    assertNull(isolated.compile("true"));
    assertTrue(isolated.absent());
    var failure = (String) isolated.type.getMethod("buildFailure").invoke(isolated.runtime);
    assertTrue(failure.contains(missing.replace('.', '/')), failure);
    assertNull(isolated.compile("true"));
    assertThrows(Exception.class, () -> isolated.evaluate(isolated.scriptForAnswer("true")));
  }

  @Test
  void bindingPrefixIsRandomPerRuntime() {
    assertTrue(runtime.bindingPrefix().matches("__cp_[0-9a-f]{32}_"));
    assertNotEquals(runtime.bindingPrefix(), new JsRuntime().bindingPrefix());
  }

  @Test
  void threadsGetTheirOwnAnswers() throws Exception {
    var fast = compile("%prompt_input% + '/' + '%prompt_input%'");
    var ownEngine = compile("var n = %prompt_input%; n + '/' + '%prompt_input%'");
    assertTrue(fast.fastPath());
    assertFalse(ownEngine.fastPath());
    int threads = 8;
    var start = new CyclicBarrier(threads);
    var tasks = new ArrayList<Callable<Void>>();
    for (int thread = 0; thread < threads; thread++) {
      int id = thread;
      tasks.add(
          () -> {
            start.await(30, TimeUnit.SECONDS);
            for (int i = 0; i < 100; i++) {
              var answer = "t" + id + "-" + i;
              var expected = new Returned(answer + "/" + answer);
              assertEquals(expected, run(fast, answer, null));
              assertEquals(expected, run(ownEngine, answer, null));
            }
            return null;
          });
    }
    try (var pool = Executors.newFixedThreadPool(threads)) {
      for (var result : pool.invokeAll(tasks)) result.get();
    }
  }

  /** What one evaluation did. Two evaluations that threw count as the same answer. */
  sealed interface Outcome {}

  record Returned(Object value) implements Outcome {}

  record Threw() implements Outcome {}

  private static Outcome outcome(Callable<Object> evaluation) {
    try {
      return new Returned(evaluation.call());
    } catch (Exception e) {
      return new Threw();
    }
  }

  private JsScript compile(String expression) {
    return runtime.compile(
        "test", expression.replace("%prompt_input%", runtime.bindingPrefix() + "input"));
  }

  private Map<String, String> values(String answer) {
    return Map.of(runtime.bindingPrefix() + "input", answer);
  }

  private Outcome run(JsScript script, String answer, Object player) {
    return outcome(() -> script.evaluate(values(answer), SERVER, player));
  }

  private static final String PREFIX = "__cp_reference_";
  private static final Pattern DECIMAL =
      Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");

  /** Evaluates as {@code JSExprValidator} did before it shared an engine: a new engine per call. */
  private static Outcome reference(String expression, String answer, Object player) {
    return outcome(
        () -> {
          var engine = new NashornScriptEngineFactory().getScriptEngine(className -> false);
          engine.put("BukkitServer", SERVER);
          var input = PREFIX + "input";
          var exprStr = expression.replace("%prompt_input%", input);
          var values = new HashMap<String, String>();
          values.put(input, answer);
          var bindings = engine.createBindings();
          bindings.put("BukkitServer", SERVER);
          if (player != null) bindings.put("BukkitPlayer", player);
          values.forEach((name, value) -> bindings.put(name, referenceTyped(value)));
          var literals = new ArrayList<LiteralTree>();
          Parser.create()
              .parse("reference", exprStr, null)
              .accept(
                  new SimpleTreeVisitorES6<Void, Void>() {
                    @Override
                    public Void visitLiteral(LiteralTree literal, Void unused) {
                      if (literal.getValue() instanceof String value && value.contains(PREFIX))
                        literals.add(literal);
                      return null;
                    }
                  },
                  null);
          literals.sort(Comparator.comparingLong(LiteralTree::getStartPosition).reversed());
          var source = new StringBuilder(exprStr);
          for (int i = 0; i < literals.size(); i++) {
            var literal = literals.get(i);
            var binding = PREFIX + "literal_" + i;
            bindings.put(
                binding,
                Pattern.compile(PREFIX + "(?:input|p\\d+_)")
                    .matcher((String) literal.getValue())
                    .replaceAll(
                        m -> Matcher.quoteReplacement(values.getOrDefault(m.group(), m.group()))));
            source.replace(
                (int) literal.getStartPosition() - 1, (int) literal.getEndPosition() + 1, binding);
          }
          return engine.eval(source.toString(), bindings);
        });
  }

  private static Object referenceTyped(String value) {
    var trimmed = value.trim();
    return DECIMAL.matcher(trimmed).matches() ? (Object) Double.valueOf(trimmed) : value;
  }

  /** A runtime whose classes and whose engine's classes come from {@link IsolatedClasses}. */
  private static final class IsolatedRuntime {
    final IsolatedClasses classes;
    final Class<?> type;
    final Object runtime;

    IsolatedRuntime(String missing) throws Exception {
      classes = new IsolatedClasses(missing);
      type = classes.loadClass(JsRuntime.class.getName());
      assertNotSame(JsRuntime.class, type);
      runtime = type.getConstructor().newInstance();
    }

    Object compile(String source) throws Exception {
      return call(type.getMethod("compile", String.class, String.class), runtime, "any", source);
    }

    /** Asks for a script the way a validator does. */
    Object scriptForAnswer(String source) throws Exception {
      var expressions = classes.loadClass(JsExpression.class.getName());
      var constructor = expressions.getDeclaredConstructor(String.class, String.class, type);
      constructor.setAccessible(true);
      var script = expressions.getDeclaredMethod("scriptForAnswer", String.class);
      script.setAccessible(true);
      return call(script, constructor.newInstance("any", source, runtime), source);
    }

    Object evaluate(Object script) throws Exception {
      var evaluate =
          classes
              .loadClass(JsScript.class.getName())
              .getMethod("evaluate", Map.class, Object.class, Object.class);
      return call(evaluate, script, Map.of(), SERVER, null);
    }

    boolean absent() throws Exception {
      return (boolean) type.getMethod("absent").invoke(runtime);
    }

    /** Throws what the method threw. */
    private static Object call(Method method, Object target, Object... arguments) throws Exception {
      try {
        return method.invoke(target, arguments);
      } catch (InvocationTargetException e) {
        if (e.getCause() instanceof Error error) throw error;
        throw (Exception) e.getCause();
      }
    }
  }

  /**
   * Loads the plugin's and the engine's classes itself. It reports the classes of one package as
   * missing and can throw an error in place of the next engine class it loads.
   */
  private static final class IsolatedClasses extends ClassLoader {
    private final String missing;
    Error nextEngineFault;

    /**
     * @param missing the start of each missing class's name, or an empty text for none
     */
    IsolatedClasses(String missing) {
      super(JsRuntimeTest.class.getClassLoader());
      this.missing = missing;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (!missing.isEmpty() && name.startsWith(missing)) throw new ClassNotFoundException(name);
      if (!name.startsWith("dev.cyr1en.") && !name.startsWith("org.openjdk.nashorn."))
        return super.loadClass(name, resolve);
      synchronized (getClassLoadingLock(name)) {
        var loaded = findLoadedClass(name);
        if (loaded != null) return loaded;
        if (nextEngineFault != null && name.startsWith("org.openjdk.nashorn.")) {
          var fault = nextEngineFault;
          nextEngineFault = null;
          throw fault;
        }
        try (var in = getResourceAsStream(name.replace('.', '/') + ".class")) {
          if (in == null) throw new ClassNotFoundException(name);
          var bytes = in.readAllBytes();
          return defineClass(name, bytes, 0, bytes.length);
        } catch (IOException e) {
          throw new ClassNotFoundException(name, e);
        }
      }
    }
  }
}

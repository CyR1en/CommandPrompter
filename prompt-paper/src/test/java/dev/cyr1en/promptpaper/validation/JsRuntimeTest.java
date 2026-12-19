package dev.cyr1en.promptpaper.validation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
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

    static Validator newScope(String expression) {
      return new Validator(expression, false, false);
    }
  }

  static final String RANGE = "%prompt_input% >= 1 && %prompt_input% <= 64";
  static final String LENGTH = "'%prompt_input%'.length >= 3 && '%prompt_input%'.length <= 16";

  static final List<Validator> ORDINARY =
      List.of(
          Validator.fast(RANGE),
          Validator.fast(LENGTH),
          Validator.newScope("var n = %prompt_input% * 2; n >= 2 && n <= 128"),
          Validator.fast("/^[0-9]{1,3}$/.test('%prompt_input%')"),
          Validator.fast("parseInt(%prompt_input%) % 2 == 0"),
          Validator.fast("Math.floor(%prompt_input%) == %prompt_input% && %prompt_input% > 0"),
          Validator.fast("'%prompt_input%'.toLowerCase().indexOf('admin') < 0"),
          Validator.fast(
              "'%prompt_input%'.length > 5 ? %prompt_input% > 100 : %prompt_input% < 100"),
          Validator.newScope("BukkitPlayer == null || BukkitPlayer.getName().length() >= 3"),
          Validator.newScope("BukkitServer != null && %prompt_input% > 0"),
          Validator.fast("/^[0-9]+$/g.test('%prompt_input%')"),
          Validator.newScope("%prompt_input% > 010"),
          Validator.newScope("typeof %prompt_input% == 'number' && %prompt_input% > 0"),
          Validator.newScope("%prompt_input% >"),
          Validator.fast("'%prompt_input%'.length"),
          new Validator("BukkitPlayer.getName().length >= 3 && %prompt_input% > 0", false, true));

  /** Each script marks something on its first run and returns false when it finds the mark. */
  static final List<Validator> LEAKS =
      List.of(
          Validator.newScope("typeof leaked === 'undefined' ? (leaked = 1, true) : false"),
          Validator.newScope(
              "Object.prototype.cpSeen === undefined"
                  + " ? (Object.prototype.cpSeen = 1, true) : false"),
          Validator.newScope(
              "Function('return this')().cpSeenG === undefined"
                  + " ? (Function('return this')().cpSeenG = 1, true) : false"),
          Validator.newScope(
              "''.constructor.constructor('return this')().cpSeenC === undefined"
                  + " ? (''.constructor.constructor('return this')().cpSeenC = 1, true) : false"),
          Validator.newScope(
              "Object.prototype.hasOwnProperty('cpSeenD') ? false"
                  + " : (Object.defineProperty(Object.prototype, 'cpSeenD', {value: 1}), true)"),
          Validator.newScope(
              "RegExp.lastMatch === '32' ? false : (/\\d+/.test(%prompt_input%), true)"),
          // A regex object kept between calls would keep its lastIndex and fail the second call.
          Validator.fast("/3/g.test('%prompt_input%')"));

  /** Each script overwrites a built-in method that an ordinary validator calls. */
  static final List<Validator> TAMPERS =
      List.of(
          Validator.newScope(
              "(String.prototype.toLowerCase = function () { return 'admin'; }, true)"),
          Validator.newScope("(Math.floor = function () { return 0.5; }, true)"));

  static final List<Validator> CORPUS =
      Stream.of(ORDINARY, LEAKS, TAMPERS).flatMap(List::stream).toList();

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
  @FieldSource("ORDINARY")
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
  @FieldSource("CORPUS")
  void scriptTakesTheExpectedPath(Validator validator) {
    assertEquals(validator.fastPath(), compile(validator.expression()).fastPath());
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
    var newScope = "var ok = " + fast + "; ok";
    assertTrue(runtime.compile("fast", fast).fastPath());
    assertEquals(true, runtime.compile("fast", fast).evaluate(values, SERVER, null));
    assertFalse(runtime.compile("scope", newScope).fastPath());
    assertEquals(true, runtime.compile("scope", newScope).evaluate(values, SERVER, null));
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
    var isolated = new WithoutPackage(missing).loadClass(JsRuntime.class.getName());
    assertNotSame(JsRuntime.class, isolated);
    isolated.getDeclaredFields();
    isolated.getDeclaredMethods();
    var absentRuntime = isolated.getConstructor().newInstance();
    var compile = isolated.getMethod("compile", String.class, String.class);
    assertNull(compile.invoke(absentRuntime, "any", "true"));
    assertEquals(true, isolated.getMethod("absent").invoke(absentRuntime));
    var failure = (String) isolated.getMethod("buildFailure").invoke(absentRuntime);
    assertTrue(failure.contains(missing.replace('.', '/')), failure);
    assertNull(compile.invoke(absentRuntime, "any", "true"));
  }

  @Test
  void bindingPrefixIsRandomPerRuntime() {
    assertTrue(runtime.bindingPrefix().matches("__cp_[0-9a-f]{32}_"));
    assertNotEquals(runtime.bindingPrefix(), new JsRuntime().bindingPrefix());
  }

  @Test
  void threadsGetTheirOwnAnswers() throws Exception {
    var fast = compile("%prompt_input% + '/' + '%prompt_input%'");
    var newScope = compile("var n = %prompt_input%; n + '/' + '%prompt_input%'");
    assertTrue(fast.fastPath());
    assertFalse(newScope.fastPath());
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
              assertEquals(expected, run(newScope, answer, null));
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

  /** Loads the plugin's and the engine's classes itself and reports one package as missing. */
  private static final class WithoutPackage extends ClassLoader {
    private final String missing;

    WithoutPackage(String missing) {
      super(JsRuntimeTest.class.getClassLoader());
      this.missing = missing;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (name.startsWith(missing)) throw new ClassNotFoundException(name);
      if (!name.startsWith("dev.cyr1en.") && !name.startsWith("org.openjdk.nashorn."))
        return super.loadClass(name, resolve);
      synchronized (getClassLoadingLock(name)) {
        var loaded = findLoadedClass(name);
        if (loaded != null) return loaded;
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

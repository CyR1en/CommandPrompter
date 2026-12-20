package dev.cyr1en.promptpaper.validation;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.script.Bindings;
import javax.script.Invocable;
import javax.script.ScriptEngine;
import javax.script.ScriptException;
import org.openjdk.nashorn.api.scripting.NashornScriptEngineFactory;
import org.openjdk.nashorn.api.tree.ArrayAccessTree;
import org.openjdk.nashorn.api.tree.BinaryTree;
import org.openjdk.nashorn.api.tree.ConditionalExpressionTree;
import org.openjdk.nashorn.api.tree.ExpressionStatementTree;
import org.openjdk.nashorn.api.tree.FunctionCallTree;
import org.openjdk.nashorn.api.tree.IdentifierTree;
import org.openjdk.nashorn.api.tree.LiteralTree;
import org.openjdk.nashorn.api.tree.MemberSelectTree;
import org.openjdk.nashorn.api.tree.ParenthesizedTree;
import org.openjdk.nashorn.api.tree.Parser;
import org.openjdk.nashorn.api.tree.RegExpLiteralTree;
import org.openjdk.nashorn.api.tree.SimpleTreeVisitorES6;
import org.openjdk.nashorn.api.tree.Tree;
import org.openjdk.nashorn.api.tree.UnaryTree;

/**
 * Runs validator scripts. Scripts cannot load Java classes. Every evaluation does one of two
 * things:
 *
 * <ul>
 *   <li>The fast path calls a function that was compiled once on the engine all such functions
 *       share. Only a script built from an allow-list of shapes takes it. No such script can store
 *       anything or see what another stored, and the list leaves out each shape the engine is known
 *       to evaluate differently in a function, so its answer is the one an engine of its own gives.
 *   <li>Any other evaluation builds a new engine, runs the script's text on it and drops it.
 *       Nothing is kept between two calls, and the calling thread holds no lock.
 * </ul>
 *
 * <p>Keep it that way. When scripts off the allow-list were compiled once and ran on the shared
 * engine, later calls got wrong answers, players stayed in memory, and Nashorn's {@code engine}
 * variable carried state from one validator to another.
 *
 * <p>The shared engine is not safe for concurrent use, so one lock guards each compile and each
 * fast-path call. Only {@link #compile} and {@link #whenFree} wait for it. An answer that finds it
 * taken runs on an engine of its own instead, which takes longer and gives the same answer.
 *
 * <p>The engine's classes may be missing at run time. Only {@link Nashorn} names them, and each
 * first touch of it is inside a {@code try} that catches {@link LinkageError}. A field, signature,
 * superclass or catch clause of this class that names an engine type would throw {@link
 * NoClassDefFoundError} at the caller instead.
 */
public final class JsRuntime {

  private static final Pattern DECIMAL =
      Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");

  private static final String NOT_BUILDABLE = "this runtime was created without an engine";

  private final String bindingPrefix =
      "__cp_" + UUID.randomUUID().toString().replace("-", "") + "_";
  private final Pattern valueName = Pattern.compile(bindingPrefix + "(?:input|p\\d+_)");
  private final ReentrantLock lock = new ReentrantLock();
  private final boolean buildable;
  private Nashorn engine;
  private volatile String buildFailure;
  private volatile boolean absent;

  /** Creates a runtime. The engine is built by the first {@link #compile} call. */
  public JsRuntime() {
    this(true);
  }

  private JsRuntime(boolean buildable) {
    this.buildable = buildable;
  }

  /** Creates a runtime whose engine build always fails, as it does when the library is missing. */
  public static JsRuntime withoutEngine() {
    return new JsRuntime(false);
  }

  /**
   * Returns the text every binding name starts with: {@code __cp_}, 32 hex digits and {@code _}. It
   * is random per runtime, so a script cannot contain one by accident.
   */
  public String bindingPrefix() {
    return bindingPrefix;
  }

  /**
   * Compiles one script for the fast path, or finds that it cannot take it. The first call builds
   * the shared engine. Waits while another thread uses that engine. Never throws.
   *
   * @param name the name a syntax error reports
   * @param source the script, with every bound value written as a binding name: {@link
   *     #bindingPrefix()} followed by {@code input} or {@code p<N>_}
   * @return the script, or {@code null} when there is no engine. A script that cannot take the fast
   *     path for any reason, a syntax error included, runs on an engine of its own per call, and
   *     {@link JsScript#evaluate} throws what is wrong with it.
   */
  public JsScript compile(String name, String source) {
    lock.lock();
    try {
      return compileLocked(name, source);
    } finally {
      lock.unlock();
    }
  }

  /**
   * Runs a batch of {@link #compile} calls while this thread holds the shared engine, so the batch
   * waits once. It waits at most {@code limit} for the threads that use the engine. Answers do not
   * queue for it, so they can take it in turn and the wait can outlast any one script. An
   * interrupted thread does not wait. It runs the batch if the engine is free at that moment, and
   * it stays interrupted.
   *
   * @return {@code false}, having run nothing, when another thread still used the engine
   */
  public boolean whenFree(Duration limit, Runnable compiles) {
    boolean held;
    try {
      held = lock.tryLock(limit.toNanos(), TimeUnit.NANOSECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      held = lock.tryLock();
    }
    if (!held) return false;
    try {
      compiles.run();
      return true;
    } finally {
      lock.unlock();
    }
  }

  /**
   * Compiles one script as {@link #compile} does, but returns {@code null} at once when another
   * thread uses the shared engine.
   */
  JsScript tryCompile(String name, String source) {
    if (!lock.tryLock()) return null;
    try {
      return compileLocked(name, source);
    } finally {
      lock.unlock();
    }
  }

  /** Returns the script on an engine of its own per call. Compiles nothing and takes no lock. */
  JsScript uncompiled(String name, String source) {
    return new OwnEngine(name, source);
  }

  private JsScript compileLocked(String name, String source) {
    var ownEngine = new OwnEngine(name, source);
    try {
      var built = engine();
      return built == null ? null : built.compile(ownEngine);
    } catch (Throwable notOnTheFastPath) {
      // Nashorn also throws errors, such as an AssertionError around a stack overflow.
      return ownEngine;
    }
  }

  /**
   * Returns whether the engine build was tried and failed. The answer is final for this runtime. It
   * is {@code false} until the first {@link #compile} call.
   */
  public boolean absent() {
    return absent;
  }

  /** Returns why the engine build failed, or {@code null} while {@link #absent()} is false. */
  public String buildFailure() {
    return buildFailure;
  }

  /** Returns the engine, or null when there is none. The caller holds the lock. */
  private Nashorn engine() {
    if (engine == null && !absent) {
      try {
        if (buildable) engine = new Nashorn();
        else buildFailure = NOT_BUILDABLE;
      } catch (Exception | LinkageError e) {
        buildFailure = e.toString();
      }
      absent = engine == null;
    }
    return engine;
  }

  private static Object typed(String value) {
    var trimmed = value.trim();
    return DECIMAL.matcher(trimmed).matches() ? (Object) Double.valueOf(trimmed) : value;
  }

  /** Maps each binding name to what the script sees: typed values and the text of each literal. */
  private Map<String, Object> bind(Map<String, String> values, List<String> literals) {
    var bound = new HashMap<String, Object>();
    values.forEach((name, value) -> bound.put(name, typed(value)));
    for (int i = 0; i < literals.size(); i++) {
      var text =
          valueName
              .matcher(literals.get(i))
              .replaceAll(m -> Matcher.quoteReplacement(values.getOrDefault(m.group(), m.group())));
      bound.put(literalName(bindingPrefix, i), text);
    }
    return bound;
  }

  private static String literalName(String bindingPrefix, int index) {
    return bindingPrefix + "literal_" + index;
  }

  /**
   * A script's text with a binding name in place of each string literal that held one. {@code
   * literals} has the text of each replaced literal.
   */
  private record Rewritten(String source, List<String> literals) {}

  /** A function on the shared engine. */
  private interface SharedFunction {
    Object call(Map<String, Object> bound) throws Exception;
  }

  /** A script on the allow-list. */
  private final class FastPath implements JsScript {
    private final List<String> literals;
    private final OwnEngine ownEngine;

    /** Null once Nashorn failed to generate code for this function. */
    private volatile SharedFunction function;

    FastPath(List<String> literals, SharedFunction function, OwnEngine ownEngine) {
      this.literals = literals;
      this.function = function;
      this.ownEngine = ownEngine;
    }

    @Override
    public boolean fastPath() {
      return function != null;
    }

    @Override
    public Object evaluate(Map<String, String> values, Object server, Object player)
        throws Exception {
      var shared = function;
      if (shared != null && lock.tryLock()) {
        try {
          return shared.call(bind(values, literals));
        } catch (ScriptException thrownByTheScript) {
          throw thrownByTheScript;
        } catch (Throwable notOnTheFastPath) {
          // Nashorn generates a function's code on its first call, so a script that is too long
          // for one method fails here and not in compile, and would fail on every call. Clear the
          // fast path only for confirmed code-generation failures, not Java exceptions triggered by
          // an answer (even on the first call).
          if (isCodegenFailure(notOnTheFastPath)) function = null;
        } finally {
          lock.unlock();
        }
      }
      // The script has no effects, so this answer can run again.
      return ownEngine.evaluate(values, server, player);
    }
  }

  /**
   * Returns whether {@code failure} came from Nashorn's lazy bytecode generation or class loading
   * rather than from a Java method called by the script on a particular answer. Checked by class
   * name so {@code JsRuntime} never links against Nashorn or ASM types directly.
   */
  private static boolean isCodegenFailure(Throwable failure) {
    for (var cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof LinkageError
          || cause instanceof StackOverflowError
          || cause instanceof AssertionError) {
        return true;
      }
      var type = cause.getClass().getName();
      if (type.startsWith("org.objectweb.asm.")
          || type.startsWith("org.openjdk.nashorn.internal.codegen.")) {
        return true;
      }
      var trace = cause.getStackTrace();
      if (trace.length > 0) {
        var origin = trace[0].getClassName();
        if (origin.startsWith("org.objectweb.asm.")
            || origin.startsWith("org.openjdk.nashorn.internal.codegen.")) {
          return true;
        }
      }
    }
    return false;
  }

  /** A script's text, which each call parses and runs on a new engine. */
  private final class OwnEngine implements JsScript {
    private final String name;
    private final String source;

    OwnEngine(String name, String source) {
      this.name = name;
      this.source = source;
    }

    @Override
    public boolean fastPath() {
      return false;
    }

    @Override
    public Object evaluate(Map<String, String> values, Object server, Object player)
        throws Exception {
      if (!buildable) throw new ScriptException(NOT_BUILDABLE);
      try {
        var rewritten = Nashorn.bindLiterals(name, source, bindingPrefix);
        var bound = bind(values, rewritten.literals());
        return Nashorn.evaluateOnNewEngine(rewritten.source(), bound, server, player);
      } catch (LinkageError | StackOverflowError | AssertionError e) {
        var failure = new ScriptException(e.toString());
        failure.initCause(e);
        throw failure;
      }
    }
  }

  /** The shared engine, and the only class that names the engine's types. */
  private final class Nashorn {

    private static final Set<String> VALUES = Set.of("undefined", "NaN", "Infinity");
    private static final Set<String> FUNCTIONS =
        Set.of("parseInt", "parseFloat", "isNaN", "isFinite", "Number", "String", "Boolean");
    private static final Set<String> PROPERTIES = Set.of("length");
    private static final Set<String> METHODS =
        Set.of(
            "test",
            "match",
            "search",
            "indexOf",
            "lastIndexOf",
            "charAt",
            "charCodeAt",
            "substring",
            "substr",
            "slice",
            "split",
            "trim",
            "toLowerCase",
            "toUpperCase",
            "toString",
            "toFixed",
            "startsWith",
            "endsWith",
            "includes",
            "localeCompare");
    private static final Set<String> MATH_MEMBERS =
        Set.of("abs", "floor", "ceil", "round", "min", "max", "pow", "sqrt", "PI", "E");
    private static final Set<Tree.Kind> BINARY_OPERATORS =
        Set.of(
            Tree.Kind.MULTIPLY,
            Tree.Kind.DIVIDE,
            Tree.Kind.REMAINDER,
            Tree.Kind.PLUS,
            Tree.Kind.MINUS,
            Tree.Kind.LEFT_SHIFT,
            Tree.Kind.RIGHT_SHIFT,
            Tree.Kind.UNSIGNED_RIGHT_SHIFT,
            Tree.Kind.LESS_THAN,
            Tree.Kind.GREATER_THAN,
            Tree.Kind.LESS_THAN_EQUAL,
            Tree.Kind.GREATER_THAN_EQUAL,
            Tree.Kind.EQUAL_TO,
            Tree.Kind.NOT_EQUAL_TO,
            Tree.Kind.STRICT_EQUAL_TO,
            Tree.Kind.STRICT_NOT_EQUAL_TO,
            Tree.Kind.AND,
            Tree.Kind.XOR,
            Tree.Kind.OR);
    private static final Set<Tree.Kind> LOGICAL_OPERATORS =
        Set.of(Tree.Kind.CONDITIONAL_AND, Tree.Kind.CONDITIONAL_OR);
    private static final Set<Tree.Kind> UNARY_OPERATORS =
        Set.of(
            Tree.Kind.UNARY_MINUS,
            Tree.Kind.UNARY_PLUS,
            Tree.Kind.BITWISE_COMPLEMENT,
            Tree.Kind.LOGICAL_COMPLEMENT);

    private final Pattern boundName =
        Pattern.compile(bindingPrefix + "(?:input|p\\d+_|literal_\\d+)");
    private final ScriptEngine engine = newEngine();

    /** The scope every fast-path function shares. */
    private final Bindings sharedScope = engine.createBindings();

    Nashorn() throws ScriptException {
      // Nashorn loads part of its code generator on the first compile, so a missing class shows
      // here.
      engine.eval("true", sharedScope);
    }

    private static ScriptEngine newEngine() {
      return new NashornScriptEngineFactory().getScriptEngine(className -> false);
    }

    /** Runs a script the way every script ran before there was a shared engine. */
    static Object evaluateOnNewEngine(
        String source, Map<String, Object> bound, Object server, Object player)
        throws ScriptException {
      var engine = newEngine();
      engine.put("BukkitServer", server);
      var scope = engine.createBindings();
      scope.put("BukkitServer", server);
      if (player != null) scope.put("BukkitPlayer", player);
      scope.putAll(bound);
      // Server admin configured JS expression evaluation is architectural intent.
      // nosemgrep: java.lang.security.audit.script-engine-injection
      return engine.eval(source, scope);
    }

    /** Returns the script as a shared function, or as it is when it is not on the allow-list. */
    JsScript compile(OwnEngine script) throws ScriptException {
      var rewritten = bindLiterals(script.name, script.source, bindingPrefix);
      var params = fastPathParameters(script.name, rewritten.source());
      if (params == null) return script;
      var function = strictFunction(params, rewritten.source());
      return new FastPath(rewritten.literals(), bound -> call(function, params, bound), script);
    }

    /**
     * Replaces each string literal that contains a binding name with a binding of its own. The
     * parser finds the literals, so quotes, escapes, comments and regex literals cannot turn a
     * value into executable JavaScript.
     */
    static Rewritten bindLiterals(String name, String source, String bindingPrefix) {
      var found = new ArrayList<LiteralTree>();
      Parser.create()
          .parse(name, source, null)
          .accept(
              new SimpleTreeVisitorES6<Void, Void>() {
                @Override
                public Void visitLiteral(LiteralTree literal, Void unused) {
                  if (literal.getValue() instanceof String value && value.contains(bindingPrefix))
                    found.add(literal);
                  return null;
                }
              },
              null);
      found.sort(Comparator.comparingLong(LiteralTree::getStartPosition).reversed());
      var literals = new ArrayList<String>();
      var rewritten = new StringBuilder(source);
      for (var literal : found) {
        // Nashorn's string-literal offsets exclude the surrounding quotes.
        rewritten.replace(
            (int) literal.getStartPosition() - 1,
            (int) literal.getEndPosition() + 1,
            literalName(bindingPrefix, literals.size()));
        literals.add((String) literal.getValue());
      }
      return new Rewritten(rewritten.toString(), literals);
    }

    /**
     * Returns the binding names the source uses when it is one expression built only from shapes
     * that leave nothing a later script can read, or null when it is anything else. {@code RegExp}
     * must stay unlisted: a listed regex call records the last answer in its static properties.
     */
    private List<String> fastPathParameters(String name, String source) {
      var elements = Parser.create().parse(name, source, null).getSourceElements();
      if (elements.size() != 1
          || !(elements.getFirst() instanceof ExpressionStatementTree statement)) return null;
      var names = new LinkedHashSet<String>();
      return listed(statement.getExpression(), names, true) ? List.copyOf(names) : null;
    }

    /**
     * Returns whether the tree is built only from listed shapes. {@code logical} says whether
     * {@code &&} and {@code ||} may stand here. They may where their value is the script's result
     * or is only tested for truth. Where another operator, a call or a member read uses the value,
     * they keep the script off the fast path: when arithmetic uses it, the engine can convert the
     * left operand to a number before it tests it, and it does so for other operands in a function
     * than in a script. {@code (' ' && 'A') - 1} is -1 as a script and NaN as a function.
     */
    private boolean listed(Tree tree, Set<String> names, boolean logical) {
      return switch (tree) {
        case LiteralTree literal -> true;
        case RegExpLiteralTree regex -> true;
        case IdentifierTree id -> {
          if (VALUES.contains(id.getName())) yield true;
          if (!boundName.matcher(id.getName()).matches()) yield false;
          names.add(id.getName());
          yield true;
        }
        case ParenthesizedTree group -> listed(group.getExpression(), names, logical);
        case ConditionalExpressionTree choice ->
            listed(choice.getCondition(), names, true)
                && listed(choice.getTrueExpression(), names, logical)
                && listed(choice.getFalseExpression(), names, logical);
        case BinaryTree binary -> {
          boolean isLogical = LOGICAL_OPERATORS.contains(binary.getKind());
          yield (isLogical ? logical : BINARY_OPERATORS.contains(binary.getKind()))
              && listed(binary.getLeftOperand(), names, isLogical)
              && listed(binary.getRightOperand(), names, isLogical);
        }
        case UnaryTree unary ->
            UNARY_OPERATORS.contains(unary.getKind())
                && listed(
                    unary.getExpression(), names, unary.getKind() == Tree.Kind.LOGICAL_COMPLEMENT);
        case ArrayAccessTree access ->
            access.getIndex().getKind() == Tree.Kind.NUMBER_LITERAL
                && listed(access.getExpression(), names, false);
        case MemberSelectTree member -> listedMember(member, PROPERTIES, names);
        case FunctionCallTree call -> {
          for (var argument : call.getArguments()) if (!listed(argument, names, false)) yield false;
          yield switch (call.getFunctionSelect()) {
            case IdentifierTree id -> FUNCTIONS.contains(id.getName());
            case MemberSelectTree member -> listedMember(member, METHODS, names);
            default -> false;
          };
        }
        case null, default -> false;
      };
    }

    private boolean listedMember(MemberSelectTree member, Set<String> allowed, Set<String> names) {
      if (member.getExpression() instanceof IdentifierTree id && id.getName().equals("Math"))
        return MATH_MEMBERS.contains(member.getIdentifier());
      return allowed.contains(member.getIdentifier())
          && listed(member.getExpression(), names, false);
    }

    /**
     * Compiles the expression into a function of its bound values. Throws when strict code refuses
     * it. An octal literal is one such case. The semicolon that closes the statement is left out,
     * because it cannot stand inside the parentheses that wrap the expression.
     */
    private Object strictFunction(List<String> params, String source) throws ScriptException {
      var expression = source.stripTrailing();
      if (expression.endsWith(";")) expression = expression.substring(0, expression.length() - 1);
      // nosemgrep: java.lang.security.audit.script-engine-injection
      return engine.eval(
          "(function(){ 'use strict'; return function("
              + String.join(",", params)
              + "){ return (\n"
              + expression
              + "\n); }; })()",
          sharedScope);
    }

    private Object call(Object function, List<String> params, Map<String, Object> bound)
        throws Exception {
      // The first argument of Function.prototype.call is `this`, which stays null.
      var arguments = new Object[params.size() + 1];
      for (int i = 0; i < params.size(); i++) {
        var name = params.get(i);
        if (!bound.containsKey(name)) throw new IllegalArgumentException("No value for " + name);
        arguments[i + 1] = bound.get(name);
      }
      return ((Invocable) engine).invokeMethod(function, "call", arguments);
    }
  }
}

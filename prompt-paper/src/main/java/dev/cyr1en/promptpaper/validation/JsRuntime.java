package dev.cyr1en.promptpaper.validation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.script.Bindings;
import javax.script.Compilable;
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
 * Owns the one JavaScript engine of a server run and compiles validator scripts on it. Scripts
 * cannot load Java classes. Every compile and every evaluation holds one lock, because the engine
 * is not safe for concurrent use.
 *
 * <p>The engine's classes may be missing at run time. Only {@link Nashorn} names them, and it is
 * first touched inside the {@code try} in {@link #engine()}. A field, signature, superclass or
 * catch clause of this class that names an engine type would throw {@link NoClassDefFoundError} at
 * the caller instead.
 */
public final class JsRuntime {

  private static final Pattern DECIMAL =
      Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");

  private final String bindingPrefix =
      "__cp_" + UUID.randomUUID().toString().replace("-", "") + "_";
  private final Pattern valueName = Pattern.compile(bindingPrefix + "(?:input|p\\d+_)");
  private final Object lock = new Object();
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
   * Compiles one script. The first call builds the engine. Never throws.
   *
   * @param name the name a syntax error reports
   * @param source the script, with every bound value written as a binding name: {@link
   *     #bindingPrefix()} followed by {@code input} or {@code p<N>_}
   * @return the script, or {@code null} when there is no engine. A source that does not compile
   *     yields a script whose {@link JsScript#evaluate} throws.
   */
  public JsScript compile(String name, String source) {
    synchronized (lock) {
      var built = engine();
      if (built == null) return null;
      try {
        return built.compile(name, source);
      } catch (Exception | LinkageError | StackOverflowError e) {
        return new Uncompiled(e);
      }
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
        else buildFailure = "this runtime was created without an engine";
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

  /** Runs a compiled script with its values bound by name. */
  private interface Body {
    Object run(Map<String, Object> bound, Object server, Object player) throws Exception;
  }

  /** A script that compiled. {@code literals} holds the text of each rewritten string literal. */
  private final class Compiled implements JsScript {
    private final List<String> literals;
    private final boolean fastPath;
    private final Body body;

    Compiled(List<String> literals, boolean fastPath, Body body) {
      this.literals = literals;
      this.fastPath = fastPath;
      this.body = body;
    }

    @Override
    public boolean fastPath() {
      return fastPath;
    }

    @Override
    public Object evaluate(Map<String, String> values, Object server, Object player)
        throws Exception {
      var bound = new HashMap<String, Object>();
      values.forEach((name, value) -> bound.put(name, typed(value)));
      for (int i = 0; i < literals.size(); i++) {
        var text =
            valueName
                .matcher(literals.get(i))
                .replaceAll(
                    m -> Matcher.quoteReplacement(values.getOrDefault(m.group(), m.group())));
        bound.put(literalName(i), text);
      }
      synchronized (lock) {
        return body.run(bound, server, player);
      }
    }
  }

  private String literalName(int index) {
    return bindingPrefix + "literal_" + index;
  }

  /** A script that did not compile. Each evaluation throws the reason. */
  private record Uncompiled(Throwable reason) implements JsScript {
    @Override
    public boolean fastPath() {
      return false;
    }

    @Override
    public Object evaluate(Map<String, String> values, Object server, Object player)
        throws ScriptException {
      var failure = new ScriptException(reason.toString());
      failure.initCause(reason);
      throw failure;
    }
  }

  /** The engine, and the only class that names its types. */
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
            Tree.Kind.OR,
            Tree.Kind.CONDITIONAL_AND,
            Tree.Kind.CONDITIONAL_OR);
    private static final Set<Tree.Kind> UNARY_OPERATORS =
        Set.of(
            Tree.Kind.UNARY_MINUS,
            Tree.Kind.UNARY_PLUS,
            Tree.Kind.BITWISE_COMPLEMENT,
            Tree.Kind.LOGICAL_COMPLEMENT);

    private final Pattern boundName =
        Pattern.compile(bindingPrefix + "(?:input|p\\d+_|literal_\\d+)");
    private final ScriptEngine engine =
        new NashornScriptEngineFactory().getScriptEngine(className -> false);

    /**
     * The scope every fast-path function shares. It is not the engine's default scope, because a
     * script in a scope of its own can reach that one through Nashorn's {@code engine} variable.
     */
    private final Bindings sharedScope = engine.createBindings();

    Nashorn() throws ScriptException {
      // Nashorn loads part of its code generator on the first compile, so a missing class shows
      // here.
      engine.eval("true", sharedScope);
    }

    JsScript compile(String name, String source) throws ScriptException {
      var literals = new ArrayList<String>();
      var rewritten = bindLiterals(name, source, literals);
      var params = fastPathParameters(name, rewritten);
      var function = params == null ? null : strictFunction(params, rewritten);
      if (function != null) {
        return new Compiled(
            literals, true, (bound, server, player) -> call(function, params, bound));
      }
      var program = ((Compilable) engine).compile(rewritten);
      return new Compiled(
          literals,
          false,
          (bound, server, player) -> {
            var scope = engine.createBindings();
            scope.put("BukkitServer", server);
            if (player != null) scope.put("BukkitPlayer", player);
            scope.putAll(bound);
            return program.eval(scope);
          });
    }

    /**
     * Replaces each string literal that contains a binding name with a binding of its own and adds
     * the literal's text to {@code literals}. The parser finds the literals, so quotes, escapes,
     * comments and regex literals cannot turn a value into executable JavaScript.
     */
    private String bindLiterals(String name, String source, List<String> literals) {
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
      var rewritten = new StringBuilder(source);
      for (var literal : found) {
        // Nashorn's string-literal offsets exclude the surrounding quotes.
        rewritten.replace(
            (int) literal.getStartPosition() - 1,
            (int) literal.getEndPosition() + 1,
            literalName(literals.size()));
        literals.add((String) literal.getValue());
      }
      return rewritten.toString();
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
      return listed(statement.getExpression(), names) ? List.copyOf(names) : null;
    }

    private boolean listed(Tree tree, Set<String> names) {
      return switch (tree) {
        case LiteralTree literal -> true;
        case RegExpLiteralTree regex -> true;
        case IdentifierTree id -> {
          if (VALUES.contains(id.getName())) yield true;
          if (!boundName.matcher(id.getName()).matches()) yield false;
          names.add(id.getName());
          yield true;
        }
        case ParenthesizedTree group -> listed(group.getExpression(), names);
        case ConditionalExpressionTree choice ->
            listed(choice.getCondition(), names)
                && listed(choice.getTrueExpression(), names)
                && listed(choice.getFalseExpression(), names);
        case BinaryTree binary ->
            BINARY_OPERATORS.contains(binary.getKind())
                && listed(binary.getLeftOperand(), names)
                && listed(binary.getRightOperand(), names);
        case UnaryTree unary ->
            UNARY_OPERATORS.contains(unary.getKind()) && listed(unary.getExpression(), names);
        case ArrayAccessTree access ->
            access.getIndex().getKind() == Tree.Kind.NUMBER_LITERAL
                && listed(access.getExpression(), names);
        case MemberSelectTree member -> listedMember(member, PROPERTIES, names);
        case FunctionCallTree call -> {
          for (var argument : call.getArguments()) if (!listed(argument, names)) yield false;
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
      return allowed.contains(member.getIdentifier()) && listed(member.getExpression(), names);
    }

    /**
     * Compiles the expression into a function of its bound values, or returns null when strict code
     * refuses it. An octal literal is one such case. The semicolon that closes the statement is
     * left out, because it cannot stand inside the parentheses that wrap the expression.
     */
    private Object strictFunction(List<String> params, String source) {
      var expression = source.stripTrailing();
      if (expression.endsWith(";")) expression = expression.substring(0, expression.length() - 1);
      try {
        // nosemgrep: java.lang.security.audit.script-engine-injection
        return engine.eval(
            "(function(){ 'use strict'; return function("
                + String.join(",", params)
                + "){ return (\n"
                + expression
                + "\n); }; })()",
            sharedScope);
      } catch (ScriptException refused) {
        return null;
      }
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

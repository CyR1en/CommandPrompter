package dev.cyr1en.promptcore.logic.transform;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Compiles template source strings into immutable, single-pass {@link CompiledTemplate} instances.
 *
 * <p>Validates resource limits, rejects nested or chained transformers, enforces escape syntax, and
 * compiles placeholders into literal and reference segments.
 */
public final class TemplateCompiler {

  /** Rewrites a placeholder body before the core transformer grammar is compiled. */
  @FunctionalInterface
  public interface PlaceholderNormalizer {
    String normalize(String body, int sourceOffset);
  }

  private static final Pattern KEY_PATTERN = Pattern.compile("^[a-zA-Z0-9_.-]+$");

  /** {@code {N.uuid}} or {@code {N.server}}, with the space that may follow it. */
  private static final Pattern PICKED_KEY = Pattern.compile("\\s*\\d+\\.(?:uuid|server)\\s*");

  private TemplateCompiler() {}

  /**
   * Compiles a template string into a {@link CompiledTemplate} using legacy default syntax.
   *
   * @param source the raw template source
   * @return the compiled template
   * @throws TransformException if the template is malformed or exceeds bounds
   */
  public static CompiledTemplate compile(String source) {
    return compile(source, TemplateSyntax.DEFAULT);
  }

  /**
   * Compiles a template string into a {@link CompiledTemplate} using the specified syntax.
   *
   * @param source the raw template source
   * @param syntax the template syntax delimiters
   * @return the compiled template
   * @throws TransformException if the template is malformed or exceeds bounds
   */
  public static CompiledTemplate compile(String source, TemplateSyntax syntax) {
    return compile(source, syntax, (body, _) -> body, Set.of());
  }

  /** Compiles each fragment independently so template syntax cannot cross fragment boundaries. */
  public static CompiledTemplate compileFragments(List<String> fragments, TemplateSyntax syntax) {
    Objects.requireNonNull(syntax, "syntax must not be null");
    var source = String.join("", fragments);
    checkSourceLength(source);
    var segments = new ArrayList<TemplateSegment>();
    for (var fragment : fragments) {
      segments.addAll(compile(fragment, syntax).segments());
    }
    return new CompiledTemplate(source, segments);
  }

  /**
   * Compiles with a placeholder normalizer and additional single-pass literal escapes. Escaped
   * literals remain typed so downstream compilers cannot reinterpret them as extension syntax.
   */
  public static CompiledTemplate compile(
      String source,
      TemplateSyntax syntax,
      PlaceholderNormalizer placeholderNormalizer,
      Set<String> additionalLiteralEscapes) {
    Objects.requireNonNull(source, "source must not be null");
    Objects.requireNonNull(syntax, "syntax must not be null");
    Objects.requireNonNull(placeholderNormalizer, "placeholderNormalizer must not be null");
    additionalLiteralEscapes =
        Set.copyOf(
            Objects.requireNonNull(
                additionalLiteralEscapes, "additionalLiteralEscapes must not be null"));
    if (additionalLiteralEscapes.stream().anyMatch(String::isEmpty)) {
      throw new IllegalArgumentException("additional literal escapes must not be empty");
    }

    checkSourceLength(source);

    for (int i = 0; i < source.length(); i++) {
      char c = source.charAt(i);
      if (c < 0x20 || c == 0x7F) {
        throw new TransformException(
            TransformErrorCode.CONTROL_CHARACTER_DETECTED,
            "Control character detected in template source at index " + i);
      }
    }

    String open = syntax.open();
    String close = syntax.close();
    String escape = syntax.escape();

    List<TemplateSegment> segments = new ArrayList<>();
    StringBuilder literalBuffer = new StringBuilder();
    int i = 0;
    int n = source.length();

    while (i < n) {
      if (source.startsWith(escape, i)) {
        int nextIdx = i + escape.length();
        if (nextIdx >= n) {
          throw new TransformException(
              TransformErrorCode.MALFORMED_ESCAPE, "Dangling escape character at end of template");
        }
        if (source.startsWith(open, nextIdx)) {
          literalBuffer.append(open);
          i = nextIdx + open.length();
        } else if (source.startsWith(close, nextIdx)) {
          literalBuffer.append(close);
          i = nextIdx + close.length();
        } else if (source.startsWith(escape, nextIdx)) {
          literalBuffer.append(escape);
          i = nextIdx + escape.length();
        } else {
          String extraLiteral = null;
          for (var candidate : additionalLiteralEscapes) {
            if (source.startsWith(candidate, nextIdx)) {
              extraLiteral = candidate;
              break;
            }
          }
          if (extraLiteral == null) {
            throw new TransformException(
                TransformErrorCode.MALFORMED_ESCAPE,
                "Invalid escape sequence starting at index " + i);
          }
          flushLiteral(segments, literalBuffer);
          segments.add(new EscapedLiteralSegment(extraLiteral));
          i = nextIdx + extraLiteral.length();
        }
      } else if (source.startsWith(close, i)) {
        throw new TransformException(
            TransformErrorCode.MALFORMED_TEMPLATE,
            "Unescaped closing delimiter '"
                + close
                + "' at index "
                + i
                + "; use '"
                + escape
                + close
                + "' for literal delimiter");
      } else if (source.startsWith(open, i)) {
        int placeholderStart = i;
        i += open.length(); // skip open delimiter

        boolean inQuotes = false;
        boolean inMathArgs = false;
        boolean closed = false;
        StringBuilder body = new StringBuilder();

        while (i < n) {
          if (inMathArgs) {
            // Math operands cannot be quoted, so configured tokens made of '(' ')' or math
            // operators must not be recognized until the math call is closed.
            char m = source.charAt(i);
            if (m == ')' || isMathArgChar(m)) {
              inMathArgs = m != ')';
              body.append(m);
              i++;
              continue;
            }
            inMathArgs = false;
          }

          if (source.startsWith(escape, i)) {
            int nextIdx = i + escape.length();
            if (nextIdx >= n) {
              throw new TransformException(
                  TransformErrorCode.MALFORMED_ESCAPE,
                  "Dangling escape inside placeholder starting at index " + placeholderStart);
            }
            if (inQuotes) {
              if (source.startsWith("\"", nextIdx)) {
                body.append('\\').append('"');
                i = nextIdx + 1;
                continue;
              } else if (source.startsWith(escape, nextIdx)) {
                // The body is re-read with backslash escapes, so emit the literal escape token.
                body.append(escape.replace("\\", "\\\\"));
                i = nextIdx + escape.length();
                continue;
              } else {
                throw new TransformException(
                    TransformErrorCode.MALFORMED_ESCAPE,
                    "Invalid escape sequence inside quoted string at index " + i);
              }
            } else {
              throw new TransformException(
                  TransformErrorCode.MALFORMED_ESCAPE,
                  "Unexpected escape sequence outside quotes inside placeholder at index " + i);
            }
          }

          char inner = source.charAt(i);
          if (inQuotes && inner == '\\') {
            // Only reachable with a custom escape token: a raw backslash is literal text.
            body.append('\\').append('\\');
            i++;
            continue;
          }
          if (inner == '"') {
            inQuotes = !inQuotes;
            body.append(inner);
            i++;
            continue;
          }

          if (!inQuotes) {
            if (inner == '(' && opensMathArgs(body, syntax.transformSeparator())) {
              inMathArgs = true;
              body.append(inner);
              i++;
              continue;
            }
            if (source.startsWith(open, i)) {
              throw new TransformException(
                  TransformErrorCode.MALFORMED_PLACEHOLDER,
                  "Nested '" + open + "' inside placeholder at index " + i);
            }
            if (source.startsWith(close, i)) {
              closed = true;
              i += close.length(); // consume close delimiter
              break;
            }
          }

          body.append(inner);
          i++;
        }

        if (!closed) {
          throw new TransformException(
              TransformErrorCode.MALFORMED_TEMPLATE,
              "Unclosed placeholder starting at index " + placeholderStart);
        }

        flushLiteral(segments, literalBuffer);

        String normalizedBody = placeholderNormalizer.normalize(body.toString(), placeholderStart);
        if (normalizedBody == null) {
          throw new TransformException(
              TransformErrorCode.MALFORMED_PLACEHOLDER,
              "Placeholder normalizer returned null at index " + placeholderStart);
        }
        ReferenceSegment refSegment = parsePlaceholder(normalizedBody, placeholderStart, syntax);
        segments.add(refSegment);
      } else {
        literalBuffer.append(source.charAt(i));
        i++;
      }
    }

    flushLiteral(segments, literalBuffer);

    return new CompiledTemplate(source, segments);
  }

  /** Whether the placeholder body so far ends with {@code <separator> math}, before its '('. */
  private static boolean opensMathArgs(CharSequence body, String separator) {
    var text = body.toString().stripTrailing();
    if (!text.endsWith("math")) return false;
    return text.substring(0, text.length() - "math".length()).stripTrailing().endsWith(separator);
  }

  private static boolean isMathArgChar(char c) {
    return (c >= '0' && c <= '9')
        || c == '.'
        || c == ' '
        || c == '+'
        || c == '-'
        || c == '*'
        || c == '/';
  }

  private static void checkSourceLength(String source) {
    if (source.length() > TransformLimits.MAX_TEMPLATE_LENGTH) {
      throw new TransformException(
          TransformErrorCode.TEMPLATE_TOO_LONG,
          "Template source length exceeds limit of "
              + TransformLimits.MAX_TEMPLATE_LENGTH
              + ": "
              + source.length());
    }
  }

  private static void flushLiteral(List<TemplateSegment> segments, StringBuilder literalBuffer) {
    if (literalBuffer.length() == 0) return;
    segments.add(new LiteralSegment(literalBuffer.toString()));
    literalBuffer.setLength(0);
  }

  private static ReferenceSegment parsePlaceholder(
      String body, int sourceOffset, TemplateSyntax syntax) {
    int sepIdx = -1;
    boolean inQuotes = false;
    String sep = syntax.transformSeparator();

    // A configured separator may be part of ".uuid" or ".server", so such a key is read first.
    var picked = PICKED_KEY.matcher(body);
    int i = 0;
    if (picked.lookingAt()) {
      int next = picked.end();
      if (next == body.length() || body.startsWith(sep, next)) i = next;
    }
    while (i < body.length()) {
      if (body.charAt(i) == '\\' && inQuotes && i + 1 < body.length()) {
        i += 2;
        continue;
      }
      char c = body.charAt(i);
      if (c == '"') {
        inQuotes = !inQuotes;
        i++;
      } else if (!inQuotes && body.startsWith(sep, i)) {
        sepIdx = i;
        break;
      } else {
        i++;
      }
    }

    String key;
    Transformer transformer;

    if (sepIdx == -1) {
      key = body.strip();
      transformer = NoOpTransformer.INSTANCE;
    } else {
      key = body.substring(0, sepIdx).strip();
      String transformSpec = body.substring(sepIdx + sep.length()).strip();

      if (transformSpec.isEmpty()) {
        throw new TransformException(
            TransformErrorCode.MALFORMED_PLACEHOLDER,
            "Empty transformer specification after '" + sep + "' at index " + sourceOffset);
      }

      boolean specInQuotes = false;
      int j = 0;
      while (j < transformSpec.length()) {
        if (transformSpec.charAt(j) == '\\' && specInQuotes && j + 1 < transformSpec.length()) {
          j += 2;
          continue;
        }
        char c = transformSpec.charAt(j);
        int mathArgsEnd =
            !specInQuotes && c == '(' && transformSpec.substring(0, j).strip().equals("math")
                ? transformSpec.indexOf(')', j)
                : -1;
        if (mathArgsEnd != -1) {
          // A separator token inside the math arguments is an operator, not a chain.
          j = mathArgsEnd + 1;
        } else if (c == '"') {
          specInQuotes = !specInQuotes;
          j++;
        } else if (!specInQuotes && transformSpec.startsWith(sep, j)) {
          throw new TransformException(
              TransformErrorCode.CHAINED_TRANSFORMER,
              "Chained transformers are not allowed: " + transformSpec);
        } else {
          j++;
        }
      }

      transformer = parseTransformer(transformSpec);
    }

    if (key.isEmpty()) {
      throw new TransformException(
          TransformErrorCode.MALFORMED_PLACEHOLDER,
          "Reference key must not be empty at index " + sourceOffset);
    }

    if (!KEY_PATTERN.matcher(key).matches()) {
      throw new TransformException(
          TransformErrorCode.MALFORMED_PLACEHOLDER,
          "Reference key contains invalid characters: '" + key + "' at index " + sourceOffset);
    }

    return new ReferenceSegment(key, transformer);
  }

  private static Transformer parseTransformer(String spec) {
    if (spec.equals("upper")) {
      return UpperTransformer.INSTANCE;
    }
    if (spec.equals("lower")) {
      return LowerTransformer.INSTANCE;
    }
    if (spec.equals("capitalize")) {
      return CapitalizeTransformer.INSTANCE;
    }
    if (spec.equals("trim")) {
      return TrimTransformer.INSTANCE;
    }
    if (spec.equals("stripcolor")) {
      return StripColorTransformer.INSTANCE;
    }
    if (spec.equals("round")) {
      return RoundTransformer.INSTANCE;
    }
    if (spec.startsWith("round")) {
      throw new TransformException(
          TransformErrorCode.MALFORMED_TRANSFORMER_ARGUMENT,
          "The 'round' transformer takes no arguments, got: " + spec);
    }

    if (spec.startsWith("default")) {
      return parseDefaultTransformer(spec);
    }

    if (spec.startsWith("math")) {
      return parseMathTransformer(spec);
    }

    throw new TransformException(
        TransformErrorCode.UNKNOWN_TRANSFORMER, "Unknown transformer: '" + spec + "'");
  }

  private static DefaultTransformer parseDefaultTransformer(String spec) {
    String afterDefault = spec.substring("default".length()).strip();
    if (!afterDefault.startsWith("=")) {
      throw new TransformException(
          TransformErrorCode.MALFORMED_TRANSFORMER_ARGUMENT,
          "Expected '=' after 'default' in transformer spec: " + spec);
    }
    String afterEquals = afterDefault.substring(1).strip();
    if (!afterEquals.startsWith("\"")) {
      throw new TransformException(
          TransformErrorCode.MALFORMED_TRANSFORMER_ARGUMENT,
          "Default value must be quoted with double quotes in: " + spec);
    }

    int i = 1; // skip leading '"'
    int n = afterEquals.length();
    StringBuilder defaultVal = new StringBuilder();
    boolean closed = false;

    while (i < n) {
      char c = afterEquals.charAt(i);
      if (c == '\\') {
        if (i + 1 >= n) {
          throw new TransformException(
              TransformErrorCode.MALFORMED_ESCAPE, "Dangling escape in default value: " + spec);
        }
        char next = afterEquals.charAt(i + 1);
        if (next == '"' || next == '\\') {
          defaultVal.append(next);
          i += 2;
          continue;
        } else {
          throw new TransformException(
              TransformErrorCode.MALFORMED_ESCAPE,
              "Invalid escape sequence \\" + next + " in default value: " + spec);
        }
      }
      if (c == '"') {
        closed = true;
        i++;
        break;
      }
      defaultVal.append(c);
      i++;
    }

    if (!closed) {
      throw new TransformException(
          TransformErrorCode.MALFORMED_TRANSFORMER_ARGUMENT,
          "Unclosed quote in default value: " + spec);
    }

    String trailing = afterEquals.substring(i).strip();
    if (!trailing.isEmpty()) {
      throw new TransformException(
          TransformErrorCode.MALFORMED_TRANSFORMER_ARGUMENT,
          "Unexpected trailing characters after default value: " + trailing);
    }

    return new DefaultTransformer(defaultVal.toString());
  }

  private static MathTransformer parseMathTransformer(String spec) {
    String afterMath = spec.substring("math".length()).strip();
    if (!afterMath.startsWith("(") || !afterMath.endsWith(")")) {
      throw new TransformException(
          TransformErrorCode.MALFORMED_TRANSFORMER_ARGUMENT,
          "Math expression must be enclosed in parentheses 'math(...)', got: " + spec);
    }

    String inner = afterMath.substring(1, afterMath.length() - 1);
    return MathTransformer.parse(inner);
  }
}

package dev.cyr1en.promptcore.parser;

import dev.cyr1en.promptcore.BuiltInPromptType;
import dev.cyr1en.promptcore.ConfirmationGrammar;
import dev.cyr1en.promptcore.DispatchTarget;
import dev.cyr1en.promptcore.ItemGrammar;
import dev.cyr1en.promptcore.ParsedCommand;
import dev.cyr1en.promptcore.ParserConfig;
import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.TagFilter;
import dev.cyr1en.promptcore.TitleConfig;
import dev.cyr1en.promptcore.logic.condition.Condition;
import dev.cyr1en.promptcore.logic.condition.ConditionCompileOptions;
import dev.cyr1en.promptcore.logic.condition.ConditionCompiler;
import dev.cyr1en.promptcore.logic.condition.ConditionException;
import dev.cyr1en.promptcore.plan.PostActionSpec;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/**
 * Parses command strings into structured {@link ParsedCommand} objects.
 *
 * <p>Thread-safe after construction. No platform dependencies.
 *
 * <h2>Tag filtering</h2>
 *
 * <p>An optional {@link TagFilter} (a {@code Predicate<String>} on the raw tag content) can be
 * supplied at construction time. When set, any tag whose content matches the predicate is
 * <b>skipped</b> — it is neither treated as a prompt tag nor as a PCM, and is left intact in the
 * template command. This is how MiniMessage syntax (e.g. {@code <red>}, {@code </red>}, {@code
 * <gradient:gold:yellow>}) is ignored when the prompt delimiters are angle brackets.
 *
 * <h2>Key aliases</h2>
 *
 * <p>An optional key resolver maps a key that is not built in (for example a {@code
 * screen-mappings} alias such as {@code approve}) to the {@link BuiltInPromptType} it stands for. A
 * tag with such a key is parsed exactly like a tag with the built-in key it maps to: the same
 * flags, the same confirmation or item grammar and the same compound rules. Its {@link
 * PromptTag#key()} stays the key as written; {@link #resolvePromptType(String)} gives the type.
 */
public class CommandLineParser {

  private static final Logger LOG = Logger.getLogger(CommandLineParser.class.getName());
  private static final Pattern PCM_TARGET = Pattern.compile("(?<!\\S)@(console|player)(?=\\s|$)");
  private static final Pattern ANSWER_REF = Pattern.compile("\\{(\\d+)}");
  private static final Pattern FIELD_VALIDATOR =
      Pattern.compile("(?<!\\S)-field-iv(?![A-Za-z0-9_])(\\S*)");
  private static final Pattern TRAILING_KIND_DETECT =
      Pattern.compile("\\b(?:text|bool|num)(?:\\[[^\\]]*\\])?\\s*$", Pattern.CASE_INSENSITIVE);
  private static final String DISPLAY_ESCAPABLE = "&:";
  private static final String VALUE_ESCAPABLE = "\"|";
  private static final Pattern GATE_KEYWORD =
      Pattern.compile("gate\\s*[:@]", Pattern.CASE_INSENSITIVE);
  private static final Pattern GATE_EXECUTOR_PREFIX =
      Pattern.compile("@(?:console|player)\\s+", Pattern.CASE_INSENSITIVE);

  /**
   * A player filter that takes a name, such as {@code lpg<group>;} or {@code wgrm<region>;s}, with
   * the {@code :} after it. A name comes after its filter's key and ends in {@code ;}, so a dash
   * inside it cannot start a flag. Brackets are left out because a {@code :} inside them does not
   * end the filter.
   */
  private static final Pattern NAMED_PLAYER_FILTER =
      Pattern.compile("(?:[^:;\\[\"\\s-][^:;\\[\"\\s]*+;)++[^:;\\[\"\\s-]*+:");

  private final ParserConfig config;
  private final TagFilter tagFilter;
  private final Function<String, Optional<BuiltInPromptType>> keyResolver;
  private final FlagSet standardFlags;
  private final FlagSet confirmationFlags;
  private final AtomicBoolean trailingKindWarningLogged;

  /** Maximum allowed prompt tags in a single command. */
  public static final int MAX_PROMPT_TAGS = 16;

  /** Maximum allowed pre-dispatch gate tags in a single command. */
  public static final int MAX_GATE_TAGS = 16;

  /** Maximum number of arbitrary custom flags allowed on a single prompt tag. */
  public static final int MAX_CUSTOM_FLAGS = 16;

  /** Maximum character length allowed for a single custom flag name. */
  public static final int MAX_CUSTOM_FLAG_NAME_LENGTH = 32;

  /** Maximum character length allowed for a single custom flag value. */
  public static final int MAX_CUSTOM_FLAG_VALUE_LENGTH = 512;

  /**
   * Maximum aggregate character length allowed across all custom flag values on a single prompt
   * tag.
   */
  public static final int MAX_CUSTOM_FLAGS_AGGREGATE_LENGTH = 1024;

  /**
   * Pattern validating custom flag names (starts with a letter, lowercase/digits/underscore, <= 32
   * chars).
   */
  private static final Pattern CUSTOM_FLAG_NAME_PATTERN =
      Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]{0,31}$");

  /** Result container for -breakIf flag extraction. */
  public record BreakIfResult(String remainingContent, Condition condition) {}

  /** Result container for trailing custom flag extraction. */
  public record CustomFlagsResult(String remainingContent, Map<String, String> flags) {}

  /** Creates a parser with angle-bracket delimiters and no tag filtering. */
  public CommandLineParser() {
    this(ParserConfig.ANGLE_BRACKETS, null);
  }

  /**
   * Creates a parser with the given config and no tag filtering.
   *
   * @param config the delimiter configuration
   */
  public CommandLineParser(ParserConfig config) {
    this(config, null);
  }

  /**
   * Creates a parser with the given config and an optional tag filter.
   *
   * <p>When {@code tagFilter} is non-null, any matched tag whose content (the text between the
   * delimiters) passes the predicate is skipped — it is not classified as a prompt tag or a PCM and
   * is left intact in the template command. This is how MiniMessage syntax is ignored.
   *
   * @param config the delimiter configuration
   * @param tagFilter a predicate that returns {@code true} for tags to skip, or {@code null} to
   *     disable filtering
   */
  public CommandLineParser(ParserConfig config, TagFilter tagFilter) {
    this(config, tagFilter, null);
  }

  /**
   * Creates a parser with the given config, an optional tag filter and an optional key resolver.
   *
   * <p>The resolver is asked only about keys that are not built in, and receives the key trimmed
   * and lower-cased. When it returns a type, the tag is parsed as if it had been written with that
   * type's built-in key, while {@link PromptTag#key()} keeps the key as written. Built-in keys
   * always resolve to their own type and cannot be redirected.
   *
   * @param config the delimiter configuration
   * @param tagFilter a predicate that returns {@code true} for tags to skip, or {@code null} to
   *     disable filtering
   * @param keyResolver maps a custom key to the built-in prompt type it aliases, returning an empty
   *     {@link Optional} for any other key, or {@code null} to recognise only the built-in keys
   */
  public CommandLineParser(
      ParserConfig config,
      TagFilter tagFilter,
      Function<String, Optional<BuiltInPromptType>> keyResolver) {
    this.config = config;
    this.tagFilter = tagFilter;
    this.keyResolver = keyResolver;
    this.trailingKindWarningLogged = new AtomicBoolean();
    this.standardFlags = flagSet("\\s", config.escape());
    this.confirmationFlags = flagSet("\\s|", config.escape());
  }

  private CommandLineParser(
      CommandLineParser base, Function<String, Optional<BuiltInPromptType>> keyResolver) {
    this.config = base.config;
    this.tagFilter = base.tagFilter;
    this.keyResolver = keyResolver;
    this.standardFlags = base.standardFlags;
    this.confirmationFlags = base.confirmationFlags;
    this.trailingKindWarningLogged = base.trailingKindWarningLogged;
  }

  /** Whether this parser has a key resolver, so it recognises key aliases at all. */
  public boolean hasKeyResolver() {
    return keyResolver != null;
  }

  /**
   * A parser identical to this one except for its key resolver. The copy shares this parser's
   * compiled flag patterns and its one-shot deprecation warning, so it is cheap to make per parse,
   * for example to resolve keys against one fixed snapshot of the key aliases.
   *
   * @param keyResolver the resolver for the copy, as for {@link #CommandLineParser(ParserConfig,
   *     TagFilter, Function)}
   * @return the copy
   */
  public CommandLineParser withKeyResolver(
      Function<String, Optional<BuiltInPromptType>> keyResolver) {
    return new CommandLineParser(this, keyResolver);
  }

  /** The built-in flag patterns for one set of token separators. */
  private record FlagSet(
      Pattern validator,
      Pattern ds,
      Pattern intFlag,
      Pattern strFlag,
      Pattern allowArgs,
      Pattern sensitive,
      Pattern follow,
      Pattern timeout,
      Pattern title) {}

  /**
   * Builds the built-in flag patterns. A flag starts and ends at one of {@code separators}: only
   * whitespace normally, and whitespace or a {@code |} in a confirmation tag, whose grammar splits
   * prompt and button segments at pipes. The {@code -timeout} name must end after "timeout", so
   * custom flags such as {@code -timeout_mode} are left alone while malformed uses of the exact
   * name ({@code -timeout}, {@code -timeout=10}) are still matched and rejected.
   *
   * <p>The title flag is a bare {@code -t} or {@code -t:} followed by unquoted and quoted parameter
   * text. Its value may contain pipes (they separate title, subtitle and duration), so it always
   * starts after whitespace. Inside the value the configured escape and a backslash before a quote
   * are escapes, so an escaped quote never ends a quoted part.
   */
  private static FlagSet flagSet(String separators, String escape) {
    var before = "(?<![^" + separators + "])";
    var after = "(?![^" + separators + "])";
    var value = "[^" + separators + "]*";
    var esc = Pattern.quote(escape);
    var unquoted = "(?:" + esc + "\\S|\\\\\"|[^\"\\s])++";
    var quoted = "\"(?:" + esc + ".|\\\\.|[^\"\\\\])*\"";
    return new FlagSet(
        Pattern.compile(before + "-iv:(" + value + ")" + after),
        Pattern.compile(before + "-ds" + after),
        Pattern.compile(before + "-int" + after),
        Pattern.compile(before + "-str" + after),
        Pattern.compile(before + "-" + PromptTag.ALLOW_ARGS_FLAG + after),
        Pattern.compile(before + "-" + PromptTag.SENSITIVE_FLAG + after),
        Pattern.compile(before + "-" + PromptTag.FOLLOW_FLAG + after),
        Pattern.compile(before + "-timeout(?![A-Za-z0-9_])" + value),
        Pattern.compile("(?<!\\S)-t(?:" + after + "|:(?:" + unquoted + "|" + quoted + ")*+)"));
  }

  /** Returns the {@link ParserConfig} used by this parser. */
  public ParserConfig getConfig() {
    return config;
  }

  /**
   * Parse a raw command string into a structured {@link ParsedCommand}.
   *
   * <p>Extracts all tags delimited by the configured {@link ParserConfig}, classifies each as a
   * prompt tag or a PCM, and parses their contents including flags, answer references, and dispatch
   * targets.
   *
   * @param rawCommand the full command string (e.g. {@code "/kick <a:Why?> <! ban {0}>"})
   * @return the parsed result with ordered prompt tags and PCMs
   */
  public ParsedCommand parse(String rawCommand) {
    if (rawCommand == null || rawCommand.isBlank()) {
      return new ParsedCommand(
          rawCommand == null ? "" : rawCommand,
          List.of(),
          List.of(),
          List.of(),
          config,
          rawCommand == null ? "" : rawCommand,
          List.of());
    }

    var promptTags = new ArrayList<PromptTag>();
    var postCmds = new ArrayList<PostCommandMeta>();
    var preDispatchGates = new ArrayList<PreDispatchGateSpec>();
    var seenGateIds = new HashSet<String>();
    var spans = new ArrayList<ParsedCommand.TemplateSpan>();

    LOG.fine("Parsing command template");

    for (var match : scanTags(rawCommand)) {
      var rawContent = match.content();
      var fullTag = match.rawText();

      // Skip tags that the filter says to ignore (e.g. MiniMessage syntax).
      if (tagFilter != null && tagFilter.test(rawContent)) {
        LOG.fine("Skipping filtered tag");
        continue;
      }

      if (isGateTag(rawContent)) {
        var gateSpec = parseGateTag(rawContent, seenGateIds, preDispatchGates.size(), rawCommand);
        preDispatchGates.add(gateSpec);
        spans.add(
            new ParsedCommand.TemplateSpan(
                match.start(),
                match.end(),
                match.rawText(),
                false,
                preDispatchGates.size() - 1,
                true));
      } else if (isPCM(rawContent)) {
        parsePCM(rawContent, fullTag, postCmds);
        spans.add(
            new ParsedCommand.TemplateSpan(
                match.start(), match.end(), match.rawText(), true, postCmds.size() - 1));
      } else {
        int before = promptTags.size();
        parsePromptTag(rawContent, fullTag, promptTags);
        if (promptTags.size() > MAX_PROMPT_TAGS) {
          throw new IllegalArgumentException(
              "Command exceeds maximum allowed prompt tags ("
                  + MAX_PROMPT_TAGS
                  + "): "
                  + rawCommand);
        }
        if (promptTags.size() > before) {
          spans.add(
              new ParsedCommand.TemplateSpan(
                  match.start(), match.end(), match.rawText(), false, promptTags.size() - 1));
        }
      }
    }

    var template = unescape(rawCommand);

    LOG.fine(
        "Parsed "
            + promptTags.size()
            + " prompt tags, "
            + postCmds.size()
            + " PCMs, "
            + preDispatchGates.size()
            + " gates");

    return new ParsedCommand(
        template, promptTags, postCmds, preDispatchGates, config, rawCommand, spans);
  }

  /**
   * Whether the raw command string contains at least one non-filtered tag (prompt or PCM). Used by
   * callers that need to distinguish "no tag form at all" from "had tag form but parsing returned
   * empty for some reason" — for example, the fail-fast path in the engine.
   *
   * <p>When a {@link TagFilter} is configured, tags that match the filter are not counted — a
   * command containing only MiniMessage tags (e.g. {@code <red>}) will return {@code false}.
   */
  public boolean hasTagForm(String rawCommand) {
    if (rawCommand == null || rawCommand.isBlank()) return false;
    for (var match : scanTags(rawCommand)) {
      if (tagFilter == null || !tagFilter.test(match.content())) {
        return true;
      }
    }
    return false;
  }

  /** Returns the {@link TagFilter} used by this parser, or {@code null} if none is set. */
  public TagFilter getTagFilter() {
    return tagFilter;
  }

  /**
   * The built-in prompt type a tag key stands for: the type of a built-in key, else the type the
   * key resolver maps it to. This is how the parser itself treats the key.
   *
   * @param key a tag key as written, in any case
   * @return the prompt type, or empty for a custom key (and for {@code null})
   */
  public Optional<BuiltInPromptType> resolvePromptType(String key) {
    if (key == null) return Optional.empty();
    var builtIn = BuiltInPromptType.resolve(key);
    if (builtIn.isPresent() || keyResolver == null) return builtIn;
    var aliased = keyResolver.apply(key.trim().toLowerCase(Locale.ROOT));
    return aliased == null ? Optional.empty() : aliased;
  }

  private boolean isGrammarType(Optional<BuiltInPromptType> type) {
    return type.isPresent()
        && (type.get() == BuiltInPromptType.CONFIRMATION || type.get() == BuiltInPromptType.ITEM);
  }

  private boolean isGateTag(String content) {
    if (content == null) return false;
    if (content.startsWith("!gate\t")) {
      return true;
    }
    return content.startsWith("!") && looksLikeGate(content);
  }

  /**
   * Whether a {@code !}-tag is evidently meant as an approval gate: after the {@code !}/{@code !!}
   * marker, an optional {@code :N} delay and an optional executor prefix, the body starts with
   * {@code gate:}, {@code gate@} or {@code gate :} in any case and spacing. Such a tag must never
   * run as an ordinary post-command, so every spelling other than {@code <!gate:@id>} is rejected
   * by {@link #parseGateTag}. A body such as {@code gate open} stays a post-command.
   */
  private static boolean looksLikeGate(String content) {
    var body = (content.startsWith("!!") ? content.substring(2) : content.substring(1)).strip();
    if (body.startsWith(":")) {
      var end = 1;
      while (end < body.length() && Character.isDigit(body.charAt(end))) {
        end++;
      }
      body = body.substring(end).strip();
    }
    var executor = GATE_EXECUTOR_PREFIX.matcher(body);
    if (executor.lookingAt()) {
      body = body.substring(executor.end());
    }
    return GATE_KEYWORD.matcher(body).lookingAt();
  }

  private PreDispatchGateSpec parseGateTag(
      String rawContent, Set<String> seenGateIds, int currentGateCount, String rawCommand) {
    if (rawContent.startsWith("!!")) {
      throw new IllegalArgumentException(
          "Cancel gates (!!gate) are not supported: <" + rawContent + ">");
    }
    if (rawContent.matches("^!:\\d+.*")) {
      throw new IllegalArgumentException(
          "Delayed gates (!:N gate) are not supported: <" + rawContent + ">");
    }
    if (rawContent.matches("^!\\s*@(console|player)\\s+.*")) {
      throw new IllegalArgumentException(
          "Executor prefixes are not supported on gates: <" + rawContent + ">");
    }
    if (!rawContent.startsWith("!gate:@")) {
      throw new IllegalArgumentException(
          "Malformed gate tag (expected <!gate:@id>): <" + rawContent + ">");
    }

    var id = rawContent.substring("!gate:@".length());
    if (id.isBlank()) {
      throw new IllegalArgumentException("Gate preset ID must not be blank: <" + rawContent + ">");
    }
    if (id.length() > PreDispatchGateSpec.Approval.MAX_PRESET_ID_LENGTH) {
      throw new IllegalArgumentException(
          "Gate preset ID exceeds maximum length of "
              + PreDispatchGateSpec.Approval.MAX_PRESET_ID_LENGTH
              + " characters: "
              + id.length());
    }
    if (!id.matches("^[a-z0-9_.-]+$")) {
      if (id.matches(".*[A-Z].*")) {
        throw new IllegalArgumentException("Gate preset ID must be lowercase: " + id);
      }
      throw new IllegalArgumentException(
          "Gate preset ID contains invalid characters or extra arguments: " + id);
    }
    if (!seenGateIds.add(id)) {
      throw new IllegalArgumentException("Duplicate gate ID in command: " + id);
    }
    if (currentGateCount >= MAX_GATE_TAGS) {
      throw new IllegalArgumentException(
          "Command exceeds maximum allowed gates (" + MAX_GATE_TAGS + "): " + rawCommand);
    }

    return new PreDispatchGateSpec.Approval(id);
  }

  private boolean isPCM(String content) {
    return content.startsWith("!");
  }

  /**
   * Scans delimiter pairs in one pass. An escape consumes the following character or delimiter
   * token, and an unterminated opener consumes the remainder of the input rather than restarting a
   * search at every later opener. That makes repeated unterminated openers linear instead of
   * quadratic.
   */
  private List<TagMatch> scanTags(String rawCommand) {
    var matches = new ArrayList<TagMatch>();
    String opening = config.opening();
    String closing = config.closing();
    String escape = config.escape();
    int i = 0;
    while (i < rawCommand.length()) {
      if (rawCommand.startsWith(escape, i)) {
        int nextIdx = i + escape.length();
        if (rawCommand.startsWith(opening, nextIdx)) {
          i = nextIdx + opening.length();
          continue;
        } else if (rawCommand.startsWith(closing, nextIdx)) {
          i = nextIdx + closing.length();
          continue;
        } else if (rawCommand.startsWith(escape, nextIdx)) {
          i = nextIdx + escape.length();
          continue;
        } else {
          i = nextIdx;
          continue;
        }
      }
      if (!rawCommand.startsWith(opening, i)) {
        i++;
        continue;
      }

      int start = i;
      i += opening.length();
      boolean closed = false;
      boolean inQuotes = false;
      boolean isConfirmation = isConfirmationOpener(rawCommand, i);
      boolean isItem = isItemOpener(rawCommand, i);
      while (i < rawCommand.length()) {
        if (rawCommand.startsWith(escape, i)) {
          int nextIdx = i + escape.length();
          if (rawCommand.startsWith(closing, nextIdx)) {
            i = nextIdx + closing.length();
          } else if (rawCommand.startsWith(opening, nextIdx)) {
            i = nextIdx + opening.length();
          } else if (rawCommand.startsWith(escape, nextIdx)) {
            i = nextIdx + escape.length();
          } else if (rawCommand.startsWith("\"", nextIdx)) {
            i = nextIdx + 1;
          } else {
            i = nextIdx;
          }
        } else if (backslashEscapeLength(rawCommand, i, inQuotes) > 0) {
          i += backslashEscapeLength(rawCommand, i, inQuotes);
        } else {
          char current = rawCommand.charAt(i);
          if (current == '"') {
            inQuotes = !inQuotes;
            i++;
          } else if (!inQuotes && rawCommand.startsWith(closing, i)) {
            int end = i + closing.length();
            matches.add(
                new TagMatch(
                    start,
                    end,
                    rawCommand.substring(start + opening.length(), i),
                    rawCommand.substring(start, end)));
            closed = true;
            i = end;
            break;
          } else {
            i++;
          }
        }
      }
      if (!closed) {
        if (inQuotes
            || isConfirmation
            || isItem
            || isGrammarAliasOpener(rawCommand.substring(start + opening.length()))) {
          throw new IllegalArgumentException(
              "Unclosed tag or unbalanced quotes: " + rawCommand.substring(start));
        }
        break;
      }
    }
    return matches;
  }

  private boolean isConfirmationOpener(String s, int index) {
    return s.regionMatches(true, index, "c:", 0, 2)
        || s.regionMatches(true, index, "confirm:", 0, 8)
        || s.regionMatches(true, index, "confirmation:", 0, 13);
  }

  private boolean isItemOpener(String s, int index) {
    return s.regionMatches(true, index, "i:", 0, 2) || s.regionMatches(true, index, "item:", 0, 5);
  }

  /**
   * Whether an unclosed tag body starts with a key alias of a confirmation or item prompt, read the
   * way {@link #splitTagContent} reads the key of a closed tag. Like the built-in openers, such a
   * tag must not silently fall back to plain text.
   */
  private boolean isGrammarAliasOpener(String content) {
    if (keyResolver == null || content.startsWith("@") || content.startsWith("!")) return false;
    var key = splitTagContent(content, false).key();
    return BuiltInPromptType.resolve(key).isEmpty() && isGrammarType(resolvePromptType(key));
  }

  private record TagMatch(int start, int end, String content, String rawText) {}

  /**
   * Length of the escape sequence starting at {@code i}, or 0 when there is none. The configured
   * escape consumes itself and the character after it. Independently of that token, a backslash
   * before a quote (and, inside quotes, before another backslash) is an escape too, because the
   * condition, confirmation and item languages embedded in tags always escape with a backslash.
   * With the default backslash escape the two rules coincide.
   */
  private static int escapeLength(String s, int i, String escape, boolean inQuotes) {
    if (s.startsWith(escape, i)) {
      return Math.min(escape.length() + 1, s.length() - i);
    }
    return backslashEscapeLength(s, i, inQuotes);
  }

  private static int backslashEscapeLength(String s, int i, boolean inQuotes) {
    if (s.charAt(i) != '\\' || i + 1 >= s.length()) return 0;
    char next = s.charAt(i + 1);
    return next == '"' || (inQuotes && next == '\\') ? 2 : 0;
  }

  private void parsePCM(String rawContent, String fullTag, List<PostCommandMeta> postCmds) {
    var content = rawContent;

    var onCancel = content.startsWith("!!");
    if (onCancel) {
      content = content.substring(2);
    } else {
      content = content.substring(1);
    }

    // Extract delay (!:N)
    var delay = 0;
    if (content.startsWith(":")) {
      var end = 1;
      while (end < content.length() && Character.isDigit(content.charAt(end))) {
        end++;
      }
      if (end == 1) {
        throw new IllegalArgumentException(
            "Invalid PCM delay syntax: expected digits after ':', got: " + content);
      }
      try {
        delay = Integer.parseInt(content.substring(1, end));
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException(
            "PCM delay overflow or invalid number: " + content.substring(1, end), e);
      }
      if (delay < 0 || delay > PostActionSpec.MAX_DELAY_TICKS) {
        throw new IllegalArgumentException(
            "PCM delay out of bounds (0.." + PostActionSpec.MAX_DELAY_TICKS + "): " + delay);
      }
      content = content.substring(end);
    }

    content = content.trim();

    // Parse preset post-command reference: <!@id>
    if (content.startsWith("@")) {
      var id = presetId(content);
      if (!id.isEmpty()) {
        if (!content.substring(id.length() + 1).isBlank()) {
          throw new IllegalArgumentException(
              "Text after the preset id in "
                  + fullTag
                  + ": a preset post-command takes no arguments");
        }
        LOG.fine("Preset PCM: id=" + id + " onCancel=" + onCancel + " delay=" + delay);
        postCmds.add(
            new PostCommandMeta(id, new int[0], delay, onCancel, DispatchTarget.PASSTHROUGH, true));
        return;
      }
      throw new IllegalArgumentException("Blank preset post-command id: ''");
    }

    // Extract dispatch target (@console / @player)
    var target = DispatchTarget.PASSTHROUGH;
    var targets = flagMatches(PCM_TARGET, content);
    if (!targets.isEmpty()) {
      var match = targets.getFirst();
      target = DispatchTarget.valueOf(match.group(1).toUpperCase(Locale.ROOT));
      content = (content.substring(0, match.start()) + content.substring(match.end())).trim();
    }

    // Extract answer references ({N})
    var indices = new ArrayList<Integer>();
    var refMatcher = ANSWER_REF.matcher(content);
    while (refMatcher.find()) {
      try {
        indices.add(Integer.parseInt(refMatcher.group(1)));
      } catch (NumberFormatException e) {
        LOG.warning("Answer reference index too large, ignoring: " + refMatcher.group(1));
      }
    }

    // Clean up command text
    var command = unescapePostCommand(content.trim());

    LOG.fine("PCM: delay=" + delay + " onCancel=" + onCancel + " target=" + target);

    postCmds.add(
        new PostCommandMeta(
            command,
            indices.stream().mapToInt(Integer::intValue).toArray(),
            delay,
            onCancel,
            target,
            false));
  }

  /**
   * Undoes the parser's own escapes in an inline post-command body: an escaped delimiter or
   * {@code @} (which keeps {@code @console}/{@code @player} literal) becomes the plain character.
   * An escaped escape and an escaped quote are left as both characters, so the template compiler's
   * own escapes (an escaped backslash, brace, percent sign or quote) reach it unchanged and are
   * decoded exactly once there. The quote has to stay escaped because inside a placeholder it
   * belongs to a quoted argument, as in {@code {0:default="Say \"hi\""}}; in literal text the
   * compiler turns it into a plain quote.
   */
  private String unescapePostCommand(String input) {
    var escape = config.escape();
    var opening = config.opening();
    var closing = config.closing();
    var result = new StringBuilder(input.length());
    int i = 0;
    while (i < input.length()) {
      if (input.startsWith(escape, i)) {
        int next = i + escape.length();
        if (input.startsWith(escape, next)) {
          result.append(escape).append(escape);
          i = next + escape.length();
          continue;
        } else if (input.startsWith(opening, next)) {
          result.append(opening);
          i = next + opening.length();
          continue;
        } else if (input.startsWith(closing, next)) {
          result.append(closing);
          i = next + closing.length();
          continue;
        } else if (next < input.length() && input.charAt(next) == '@') {
          result.append('@');
          i = next + 1;
          continue;
        } else if (next < input.length() && input.charAt(next) == '"') {
          result.append(escape).append('"');
          i = next + 1;
          continue;
        }
      } else if (backslashEscapeLength(input, i, false) > 0) {
        result.append('"');
        i += 2;
        continue;
      }
      result.append(input.charAt(i));
      i++;
    }
    return result.toString();
  }

  /**
   * The preset id of a reference body that starts with {@code @}: the text after the {@code @} up
   * to the first whitespace. A preset alone defines its prompt or action, so the caller rejects
   * anything but whitespace after the id.
   */
  private static String presetId(String body) {
    int end = 1;
    while (end < body.length() && !Character.isWhitespace(body.charAt(end))) {
      end++;
    }
    return body.substring(1, end);
  }

  private void parsePromptTag(String rawContent, String fullTag, List<PromptTag> promptTags) {
    // Parse preset prompt reference: <@id>
    if (rawContent.startsWith("@")) {
      var id = presetId(rawContent);
      if (!id.isEmpty()) {
        if (!rawContent.substring(id.length() + 1).isBlank()) {
          throw new IllegalArgumentException(
              "Text after the preset id in "
                  + fullTag
                  + ": options belong in the preset's behavior block (for example"
                  + " \"flags\": {\"allowargs\": \"true\"} or \"timeout\")");
        }
        LOG.fine("Preset prompt tag: id=" + id);
        promptTags.add(
            new PromptTag(
                fullTag,
                "",
                null,
                id,
                true,
                null,
                PromptTag.AnswerType.NONE,
                List.of(),
                true,
                null,
                null,
                Map.of(),
                null));
        return;
      }
      throw new IllegalArgumentException("Blank preset prompt id: ''");
    }

    // Parse compound dialog block containing one or more &&-separated sub-tags.
    if (containsCompoundDelimiter(rawContent)) {
      parseCompoundPromptTag(rawContent, fullTag, promptTags);
      return;
    }

    var tagContent = splitTagContent(rawContent, false);
    var key = tagContent.key().toLowerCase(Locale.ROOT);
    var filter = tagContent.filter();
    var remainder = tagContent.remainder();
    var promptType = resolvePromptType(key).orElse(null);
    var builtIn = promptType != null;

    Condition breakIf = null;
    if (builtIn) {
      var breakIfResult = extractBreakIf(remainder, config);
      remainder = breakIfResult.remainingContent();
      breakIf = breakIfResult.condition();
    }

    var flagSet = promptType == BuiltInPromptType.CONFIRMATION ? confirmationFlags : standardFlags;
    var newRemainder = stripFlags(flagSet.ds(), remainder, false);
    // A picked server is always one that was offered, and its name must arrive unchanged.
    var sanitize =
        remainder.length() == newRemainder.length() && promptType != BuiltInPromptType.SERVER;
    remainder = newRemainder;
    Map<String, String> flags = Map.of();
    if (builtIn) {
      var extracted = extractInputFlags(remainder, flagSet, promptType);
      flags = extracted.flags();
      remainder = extracted.remainingContent();
    }
    var timeout = extractTimeout(remainder, flagSet);
    if (timeout != null) {
      remainder = stripFlags(flagSet.timeout(), remainder, true);
    }
    var validatorAlias = extractValidator(remainder, flagSet);
    remainder = stripFlags(flagSet.validator(), remainder, false);
    var type = extractType(remainder, flagSet);
    remainder = stripFlags(flagSet.intFlag(), remainder, false);
    remainder = stripFlags(flagSet.strFlag(), remainder, false);
    var title = extractTitle(remainder, flagSet);
    remainder = stripTitleFlag(remainder, title, flagSet);

    if (promptType == BuiltInPromptType.DIALOG
        && !flagMatches(FIELD_VALIDATOR, remainder).isEmpty()) {
      throw new IllegalArgumentException(
          "Use -iv for a single input. -field-iv requires a compound dialog.");
    }

    // Log a one-shot migration hint if using the deprecated trailing-kind form.
    if (filter == null) warnIfTrailingKind(key, remainder);

    if (!builtIn) {
      var flagResult = extractTrailingCustomFlags(remainder);
      remainder = flagResult.remainingContent();
      var unescapedFlags = new LinkedHashMap<String, String>();
      flagResult.flags().forEach((name, value) -> unescapedFlags.put(name, unescapeValue(value)));
      flags = Collections.unmodifiableMap(unescapedFlags);
    }

    var displayText = unescapeDisplay(remainder);
    // Confirmation and item parse backslash escapes themselves.
    var grammarSource = config.escape().equals("\\") ? remainder : displayText;
    if (promptType == BuiltInPromptType.CONFIRMATION) {
      ConfirmationGrammar.parse(grammarSource);
    } else if (promptType == BuiltInPromptType.ITEM) {
      ItemGrammar.parse(grammarSource);
    }

    LOG.fine("Tag: key=" + key + " type=" + type + " sanitize=" + sanitize + " timeout=" + timeout);

    promptTags.add(
        new PromptTag(
            fullTag,
            key,
            filter,
            displayText.trim(),
            sanitize,
            validatorAlias,
            type,
            List.of(),
            false,
            title,
            timeout,
            flags,
            breakIf,
            grammarSource));
  }

  private record TagContent(String key, String filter, String remainder) {}

  private TagContent splitTagContent(String content, boolean compoundRow) {
    var firstColon = content.indexOf(':');
    if (firstColon < 0) return new TagContent("", null, content);

    var prefix = content.substring(0, firstColon);
    if (compoundRow) prefix = prefix.trim();
    if (prefix.contains(" ") || prefix.contains("-") || prefix.contains("\"")) {
      return new TagContent("", null, content);
    }

    var key = prefix.trim();
    var rest = content.substring(firstColon + 1);
    var type = resolvePromptType(key);
    if (isGrammarType(type)) {
      return new TagContent(key, null, rest);
    }
    // A compound row is a dialog field whatever its key, so it never has a player filter.
    var playerPrompt = !compoundRow && type.orElse(null) == BuiltInPromptType.PLAYER;
    var filterEnd = findFilterSeparator(rest, playerPrompt ? namedFilterEnd(rest) : 0);
    if (filterEnd < 0) return new TagContent(key, null, rest);
    return new TagContent(key, rest.substring(0, filterEnd).trim(), rest.substring(filterEnd + 1));
  }

  /**
   * The end of the {@link #NAMED_PLAYER_FILTER} that {@code content} starts with, or 0 without one.
   * An escape that starts in it also gives 0, which leaves every dash its usual meaning.
   */
  private int namedFilterEnd(String content) {
    var filter = NAMED_PLAYER_FILTER.matcher(content);
    return filter.lookingAt() && content.lastIndexOf(config.escape(), filter.end() - 1) < 0
        ? filter.end()
        : 0;
  }

  /**
   * The index of the {@code :} after the filter that {@code content} starts with, or -1 without
   * one. A dash outside brackets means that the content is text or a flag, except before {@code
   * namesEnd}, where it is part of a name.
   */
  private int findFilterSeparator(String content, int namesEnd) {
    int depth = 0;
    boolean inQuotes = false;
    for (int i = 0; i < content.length(); i++) {
      int escapeLength = escapeLength(content, i, config.escape(), inQuotes);
      if (escapeLength > 0) {
        i += escapeLength - 1;
        continue;
      }
      char c = content.charAt(i);
      if (depth == 0) {
        if (c == ':') return i;
        if (c == '"' || (c == '-' && i >= namesEnd) || Character.isWhitespace(c)) return -1;
      }
      if (c == '"') inQuotes = !inQuotes;
      if (inQuotes) continue;
      if (c == '[') depth++;
      else if (c == ']' && depth > 0) depth--;
    }
    return -1;
  }

  /**
   * Whether {@code content} contains a top-level {@code &&} delimiter (bracket, paren, quote, and
   * flag depth aware) that is followed by a row, so {@code <a:Rock && roll?>} stays one prompt.
   *
   * <p>A literal {@code &&} inside a filter's constraint block (e.g. <code>num[0,24,&&step]</code>
   * ), inside parentheses/quotes, or inside a {@code -breakIf:} condition is ignored.
   */
  private boolean containsCompoundDelimiter(String content) {
    if (content == null) return false;
    var depth = 0;
    var inQuotes = false;
    for (var i = 0; i < content.length() - 1; i++) {
      var c = content.charAt(i);
      var escapeLength = escapeLength(content, i, config.escape(), inQuotes);
      if (escapeLength > 0) {
        i += escapeLength - 1;
        continue;
      }
      if (c == '"') {
        inQuotes = !inQuotes;
        continue;
      }
      if (!inQuotes) {
        if (c == '[' || c == '(') {
          depth++;
        } else if (c == ']' || c == ')') {
          if (depth > 0) depth--;
        } else if (depth == 0) {
          if (isBreakIfStart(content, i) && content.regionMatches(true, i, "-breakif:", 0, 9)) {
            i = findBreakIfExpressionEnd(content, i + 9, config.escape()) - 1;
            continue;
          }
          if (c == '&' && content.charAt(i + 1) == '&' && isRowSeparator(content, i, false)) {
            return true;
          }
        }
      }
    }
    return false;
  }

  private List<String> splitCompound(String s) {
    var parts = new ArrayList<String>();
    var depth = 0;
    var inQuotes = false;
    var start = 0;
    for (var i = 0; i < s.length() - 1; i++) {
      var c = s.charAt(i);
      var escapeLength = escapeLength(s, i, config.escape(), inQuotes);
      if (escapeLength > 0) {
        i += escapeLength - 1;
        continue;
      }
      if (c == '"') {
        inQuotes = !inQuotes;
        continue;
      }
      if (!inQuotes) {
        if (c == '[' || c == '(') {
          depth++;
        } else if (c == ']' || c == ')') {
          if (depth > 0) depth--;
        } else if (depth == 0) {
          if (isBreakIfStart(s, i) && s.regionMatches(true, i, "-breakif:", 0, 9)) {
            i = findBreakIfExpressionEnd(s, i + 9, config.escape()) - 1;
            continue;
          }
          if (c == '&' && s.charAt(i + 1) == '&') {
            if (isRowSeparator(s, i, true)) {
              parts.add(s.substring(start, i));
              start = i + 2;
            }
            i++;
          }
        }
      }
    }
    parts.add(s.substring(start));
    return parts;
  }

  /**
   * Whether the {@code &&} at {@code i} separates compound rows rather than being literal prompt
   * text: what follows it (skipping whitespace and further {@code &&}) must start a row or a flag,
   * per {@link #isValidFollowingSubTag}. A separator at the very end only counts when {@code
   * trailingCounts} is set, which the splitter uses after block flags have been stripped.
   */
  private static boolean isRowSeparator(String s, int i, boolean trailingCounts) {
    int k = i + 2;
    while (true) {
      while (k < s.length() && Character.isWhitespace(s.charAt(k))) {
        k++;
      }
      if (!s.startsWith("&&", k)) break;
      k += 2;
    }
    if (k >= s.length()) return trailingCounts;
    return isValidFollowingSubTag(s, k);
  }

  /**
   * Whether a {@code -breakIf} flag can begin at {@code i}: at the start, after whitespace,
   * directly after a {@code &&} row separator, or directly after the colon that ends a key or
   * filter. The compound scanners and {@link #extractBreakIf(String, ParserConfig)} share this test
   * so that a flag one of them skips is always extracted by the other.
   */
  private static boolean isBreakIfStart(String content, int i) {
    if (i == 0) return true;
    char previous = content.charAt(i - 1);
    return Character.isWhitespace(previous)
        || previous == ':'
        || (previous == '&' && i >= 2 && content.charAt(i - 2) == '&');
  }

  /**
   * Helper that scans forward from {@code exprStart} across a {@code -breakIf:} condition
   * expression until the end of the expression (next flag boundary, compound sub-tag delimiter, or
   * end of string).
   */
  private static int findBreakIfExpressionEnd(String content, int exprStart, String escape) {
    int j = exprStart;
    boolean exprInQuotes = false;
    int exprParenDepth = 0;
    while (j < content.length()) {
      char ec = content.charAt(j);
      int escapeLength = escapeLength(content, j, escape, exprInQuotes);
      if (escapeLength > 0) {
        j += escapeLength;
        continue;
      }
      if (ec == '"') {
        exprInQuotes = !exprInQuotes;
        j++;
        continue;
      }
      if (!exprInQuotes) {
        if (ec == '(') {
          exprParenDepth++;
          j++;
          continue;
        }
        if (ec == ')') {
          if (exprParenDepth > 0) exprParenDepth--;
          j++;
          continue;
        }
        if (exprParenDepth == 0) {
          if (Character.isWhitespace(ec)) {
            int k = j;
            while (k < content.length() && Character.isWhitespace(content.charAt(k))) {
              k++;
            }
            if (k < content.length() && content.charAt(k) == '-') {
              if (k + 1 < content.length() && Character.isLetter(content.charAt(k + 1))) {
                // Following flag detected (e.g. -ds, -iv:, -t, -timeout, -breakif)
                break;
              }
            }
            if (k + 1 < content.length()
                && content.charAt(k) == '&'
                && content.charAt(k + 1) == '&') {
              if (isValidFollowingSubTag(content, k + 2)) {
                // Compound delimiter detected
                break;
              }
            }
          } else if (ec == '&' && j + 1 < content.length() && content.charAt(j + 1) == '&') {
            if (isValidFollowingSubTag(content, j + 2)) {
              // Compound delimiter detected (no whitespace before &&)
              break;
            }
          }
        }
      }
      j++;
    }
    return j;
  }

  /**
   * Lookahead check to determine if the content following {@code &&} matches a valid compound
   * sub-tag prefix/key grammar or a following block-level flag.
   *
   * @param s the full content string
   * @param index index immediately following the {@code &&}
   * @return {@code true} if the following content is a valid compound sub-tag or flag
   */
  static boolean isValidFollowingSubTag(String s, int index) {
    if (s == null || index >= s.length()) return false;
    int k = index;
    while (k < s.length() && Character.isWhitespace(s.charAt(k))) {
      k++;
    }
    if (k >= s.length()) return false;

    // Case 1: Sub-segment starts with a flag (e.g. -ds, -timeout:30, -breakIf:...)
    if (s.charAt(k) == '-') {
      return k + 1 < s.length() && Character.isLetter(s.charAt(k + 1));
    }

    // Case 2: Sub-tag starts with a prompt key followed by a colon (e.g. d:text:..., dialog:...,
    // custom:..., or a padded d :body:...)
    if (Character.isLetter(s.charAt(k))) {
      int idStart = k;
      while (k < s.length() && (Character.isLetterOrDigit(s.charAt(k)) || s.charAt(k) == '_')) {
        k++;
      }
      int idEnd = k;
      while (k < s.length() && (s.charAt(k) == ' ' || s.charAt(k) == '\t')) {
        k++;
      }
      if (idEnd > idStart && k < s.length() && s.charAt(k) == ':') {
        return true;
      }
    }

    return false;
  }

  /**
   * Parse a compound dialog tag ({@code <d:filter1:disp1 && d:filter2:disp2>}). Block-level flags
   * are extracted first and stripped before splitting on {@code &&}.
   */
  private void parseCompoundPromptTag(
      String rawContent, String fullTag, List<PromptTag> promptTags) {
    var breakIfResult = extractBreakIf(rawContent, config);
    var contentWithoutBreakIf = breakIfResult.remainingContent();
    var breakIf = breakIfResult.condition();

    var flagSet = standardFlags;
    var contentWithoutDs = stripFlags(flagSet.ds(), contentWithoutBreakIf, false);
    var sanitize = contentWithoutBreakIf.length() == contentWithoutDs.length();
    var inputFlags = extractInputFlags(contentWithoutDs, flagSet, BuiltInPromptType.DIALOG);
    contentWithoutDs = inputFlags.remainingContent();
    var timeout = extractTimeout(contentWithoutDs, flagSet);
    if (timeout != null) {
      contentWithoutDs = stripFlags(flagSet.timeout(), contentWithoutDs, true);
    }
    var validatorAlias = extractValidator(contentWithoutDs, flagSet);
    var type = extractType(contentWithoutDs, flagSet);
    var title = extractTitle(contentWithoutDs, flagSet);

    // Strip flags from the compound tag content.
    var stripped = stripTitleFlag(contentWithoutDs, title, flagSet);
    stripped = stripFlags(flagSet.validator(), stripped, false);
    stripped = stripFlags(flagSet.intFlag(), stripped, false);
    stripped = stripFlags(flagSet.strFlag(), stripped, false).trim();

    var subContents = splitCompound(stripped);
    var subTags = new ArrayList<PromptTag>();
    for (var sub : subContents) {
      var trimmed = sub.trim();
      if (trimmed.isEmpty()) continue;
      subTags.add(buildSubTag(trimmed, fullTag, sanitize, validatorAlias, type));
    }

    if (subTags.isEmpty()) {
      // Ignore degenerate input if all sub-tags are empty.
      LOG.fine("Compound tag produced zero sub-tags after trimming");
      return;
    }

    // Disallow d:tab inside compound tags.
    for (var sub : subTags) {
      if (isTabFilter(sub.filter())) {
        throw new IllegalArgumentException(
            "d:tab is not allowed in compound prompt tags: <" + rawContent + ">");
      }
    }

    // Only a dialog renders rows: a compound led by another built-in screen would open that screen
    // with no text and the wrong answer count. Confirmation and item rows carry a grammar that a
    // dialog row cannot honour. Mirrors the "Compound presets must use a dialog prompt type" check.
    var compoundKey = subTags.get(0).key();
    var compoundType = resolvePromptType(compoundKey);
    if (compoundType.isPresent() && compoundType.get() != BuiltInPromptType.DIALOG) {
      throw new IllegalArgumentException(
          "Compound prompt tags must use dialog rows (d:...): <" + rawContent + ">");
    }
    for (var sub : subTags) {
      if (isGrammarType(resolvePromptType(sub.key()))) {
        throw new IllegalArgumentException(
            "Confirmation and item prompts cannot be compound rows: <" + rawContent + ">");
      }
    }
    LOG.fine(
        "Compound tag: key="
            + compoundKey
            + " rows="
            + subTags.size()
            + " sanitize="
            + sanitize
            + " validator="
            + validatorAlias
            + " type="
            + type
            + " timeout="
            + timeout
            + " breakIf="
            + breakIf);
    promptTags.add(
        new PromptTag(
            fullTag,
            compoundKey,
            null,
            "",
            sanitize,
            validatorAlias,
            type,
            subTags,
            false,
            title,
            timeout,
            inputFlags.flags(),
            breakIf));
  }

  /**
   * Parse one sub-content of a compound block. Reuses the standard key/filter/display extraction
   * after the block flags have been extracted. A field check supplements the block validator.
   */
  private PromptTag buildSubTag(
      String subContent,
      String fullTag,
      boolean sanitize,
      String validatorAlias,
      PromptTag.AnswerType type) {
    var content = splitTagContent(subContent, true);
    var text = content.remainder();
    var matches = flagMatches(FIELD_VALIDATOR, text);
    if (!matches.isEmpty()) {
      if (matches.size() > 1) throw new IllegalArgumentException("Duplicate -field-iv flag in row");
      var value = matches.getFirst().group(1);
      if (!value.startsWith(":") || value.length() == 1) {
        throw new IllegalArgumentException("Expected -field-iv:alias on a dialog input");
      }
      var kind = filterKind(content.filter());
      if (kind.equals("title") || kind.equals("body")) {
        throw new IllegalArgumentException("Layout rows cannot have a field validator");
      }
      validatorAlias = value.substring(1);
      text = stripFlags(FIELD_VALIDATOR, text, true);
    }
    var displayText = unescapeDisplay(text);
    return new PromptTag(
        fullTag,
        content.key(),
        content.filter(),
        displayText.trim(),
        sanitize,
        validatorAlias,
        type,
        List.of(),
        false,
        null,
        null,
        Map.of(),
        null,
        config.escape().equals("\\") ? text : displayText);
  }

  /**
   * Extracts a {@link TitleConfig} from the {@code -t} flag in the given content, or returns {@code
   * null} if no title flag is present.
   *
   * <p>Syntax variants:
   *
   * <ul>
   *   <li>{@code -t} — standalone flag; {@code main} is empty (defaults to display text later),
   *       {@code sub} and {@code ticks} are {@code null}
   *   <li>{@code -t:Main} — main title only
   *   <li>{@code -t:"Main Title"|Sub|70} — main, subtitle, and ticks
   *   <li>{@code -t:"Main"||70} — main and ticks; subtitle skipped via {@code ||}
   * </ul>
   *
   * <p>Parameters after {@code -t:} are split by {@code |} (quote-aware). Surrounding double quotes
   * are removed from each part. An empty part (from {@code ||}) is treated as "skip" (null) for
   * {@code sub} and {@code ticks}; an empty {@code main} is preserved as an empty string.
   */
  TitleConfig extractTitle(String content, FlagSet flagSet) {
    var matches = flagMatches(flagSet.title(), content);
    if (matches.isEmpty()) return null;
    if (matches.size() > 1) {
      throw new IllegalArgumentException("Duplicate -t flag in tag");
    }
    var matched = matches.getFirst().group();
    if (matched.equals("-t")) {
      return new TitleConfig("", null, null);
    }
    var params = matched.substring(3);
    var parts = splitTitleParams(params);
    // main title
    var main = unescapeValue(unquote(parts.get(0)));
    // sub title
    String sub = null;
    if (parts.size() > 1 && !parts.get(1).isEmpty()) {
      sub = unescapeValue(unquote(parts.get(1)));
    }
    // ticks
    Integer ticks = null;
    if (parts.size() > 2 && !parts.get(2).isEmpty()) {
      try {
        ticks = Integer.parseInt(parts.get(2).trim());
      } catch (NumberFormatException e) {
        LOG.fine("Title ticks not a valid integer");
      }
      // The prompt opens through a delayed task, and the scheduler rejects delays below one tick.
      if (ticks != null && ticks < 1) {
        throw new IllegalArgumentException("Title duration must be at least 1 tick: " + ticks);
      }
    }
    return new TitleConfig(main, sub, ticks);
  }

  /**
   * Strips the first {@code -t…} match from {@code content}. If {@code title} is {@code null} (no
   * title flag was found), the content is returned unchanged.
   */
  String stripTitleFlag(String content, TitleConfig title, FlagSet flagSet) {
    if (title == null) return content;
    return stripFlags(flagSet.title(), content, true);
  }

  /**
   * Splits the title parameter string by {@code |}, respecting double-quoted segments and escapes
   * so that a quoted or escaped pipe is not treated as a delimiter.
   */
  private List<String> splitTitleParams(String s) {
    var parts = new ArrayList<String>();
    var current = new StringBuilder();
    var inQuotes = false;
    for (var i = 0; i < s.length(); i++) {
      var escapeLength = escapeLength(s, i, config.escape(), inQuotes);
      if (escapeLength > 0) {
        current.append(s, i, i + escapeLength);
        i += escapeLength - 1;
        continue;
      }
      var c = s.charAt(i);
      if (c == '"') {
        inQuotes = !inQuotes;
        current.append(c);
      } else if (c == '|' && !inQuotes) {
        parts.add(current.toString());
        current = new StringBuilder();
      } else {
        current.append(c);
      }
    }
    parts.add(current.toString());
    return parts;
  }

  /** Removes surrounding double quotes from {@code s} if present. */
  private static String unquote(String s) {
    if (s == null) return null;
    s = s.trim();
    if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
      return s.substring(1, s.length() - 1);
    }
    return s;
  }

  Integer extractTimeout(String content, FlagSet flagSet) {
    var matches = flagMatches(flagSet.timeout(), content);
    if (matches.isEmpty()) return null;
    var matched = matches.getFirst().group();
    if (!matched.startsWith("-timeout:") || matched.length() <= "-timeout:".length()) {
      throw new IllegalArgumentException("Malformed -timeout flag in tag: " + matched);
    }
    var valStr = matched.substring("-timeout:".length());
    int val;
    try {
      val = Integer.parseInt(valStr);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Non-numeric -timeout value in tag: " + valStr);
    }
    if (val < 1 || val > 3600) {
      throw new IllegalArgumentException("Timeout value out of range [1, 3600]: " + val);
    }
    if (matches.size() > 1) {
      throw new IllegalArgumentException("Duplicate -timeout flag in tag");
    }
    return val;
  }

  private CustomFlagsResult extractInputFlags(
      String content, FlagSet flagSet, BuiltInPromptType type) {
    var flags = new LinkedHashMap<String, String>();
    var rest = takeFlag(flagSet.allowArgs(), PromptTag.ALLOW_ARGS_FLAG, content, flags);
    rest = takeFlag(flagSet.sensitive(), PromptTag.SENSITIVE_FLAG, rest, flags);
    rest = takeFlag(flagSet.follow(), PromptTag.FOLLOW_FLAG, rest, flags);
    if (type != BuiltInPromptType.PLAYER && flags.containsKey(PromptTag.FOLLOW_FLAG)) {
      throw new IllegalArgumentException("-follow only works in a player prompt, such as <p:Who?>");
    }
    return new CustomFlagsResult(rest, Map.copyOf(flags));
  }

  /** Notes a flag that has no value if the content has it, and returns the content without it. */
  private String takeFlag(Pattern flag, String name, String content, Map<String, String> flags) {
    var stripped = stripFlags(flag, content, false);
    if (stripped.length() != content.length()) flags.put(name, "true");
    return stripped;
  }

  private String extractValidator(String content, FlagSet flagSet) {
    var matches = flagMatches(flagSet.validator(), content);
    if (matches.isEmpty()) return null;
    if (matches.size() > 1) {
      throw new IllegalArgumentException("Duplicate -iv flag in tag");
    }
    var alias = matches.getFirst().group(1);
    if (alias.isBlank()) {
      throw new IllegalArgumentException("Blank input-validator alias: ''");
    }
    return alias;
  }

  private List<MatchResult> flagMatches(Pattern pattern, String content) {
    var matches = new ArrayList<MatchResult>();
    var matcher = pattern.matcher(content);
    int cursor = 0;
    int searchFrom = 0;
    int escapedUpTo = -1;
    boolean inQuotes = false;
    while (matcher.find(searchFrom)) {
      while (cursor < matcher.start()) {
        int escapeLength = escapeLength(content, cursor, config.escape(), inQuotes);
        if (escapeLength > 0) {
          cursor += escapeLength;
          escapedUpTo = cursor;
        } else {
          if (content.charAt(cursor) == '"') inQuotes = !inQuotes;
          cursor++;
        }
      }
      // An escaped pipe is literal text, so it cannot be the boundary a confirmation flag needs.
      boolean afterEscapedPipe =
          escapedUpTo == matcher.start() && content.charAt(matcher.start() - 1) == '|';
      if (!inQuotes && cursor == matcher.start() && !afterEscapedPipe) {
        matches.add(matcher.toMatchResult());
        searchFrom = matcher.end();
      } else {
        searchFrom = Math.max(cursor, matcher.start() + 1);
      }
    }
    return matches;
  }

  private String stripFlags(Pattern pattern, String content, boolean firstOnly) {
    var output = new StringBuilder(content.length());
    int cursor = 0;
    for (var match : flagMatches(pattern, content)) {
      output.append(content, cursor, match.start());
      cursor = match.end();
      if (firstOnly) break;
    }
    return output.append(content, cursor, content.length()).toString();
  }

  private PromptTag.AnswerType extractType(String content, FlagSet flagSet) {
    if (!flagMatches(flagSet.intFlag(), content).isEmpty()) return PromptTag.AnswerType.INTEGER;
    if (!flagMatches(flagSet.strFlag(), content).isEmpty()) return PromptTag.AnswerType.STRING;
    return PromptTag.AnswerType.NONE;
  }

  /**
   * Log a one-shot deprecation warning for the legacy trailing-kind dialog form ({@code <d:Title
   * bool>}). Only fires when the key is {@code d} to avoid noise from sign prompts ending in
   * "text". It inspects the label after the flags have been stripped, so a flag value such as
   * {@code -t:text} does not trigger it and trailing flags do not hide a legacy label.
   *
   * @param key the lower-cased tag key
   * @param label the tag text with its key, filter and built-in flags removed
   */
  private void warnIfTrailingKind(String key, String label) {
    if (!"d".equals(key)) return; // only warn for the default dialog key
    if (!TRAILING_KIND_DETECT.matcher(label).find()) return;
    if (!trailingKindWarningLogged.compareAndSet(false, true)) return;
    LOG.warning(
        "Deprecated trailing-kind dialog syntax detected. Use the unified form '<d:kind[constraints]:display>'. "
            + "The trailing form is no longer parsed; the prompt will be a text field.");
  }

  private String unescape(String input) {
    return unescape(input, config, false, "");
  }

  /**
   * Unescapes prompt display text. Besides the delimiters and the escape itself, the escape also
   * protects the characters the tag grammar would otherwise treat as structure: {@code &} (the
   * compound row separator {@code &&}) and {@code :} (the key and filter separator).
   */
  private String unescapeDisplay(String input) {
    return unescape(input, config, false, DISPLAY_ESCAPABLE);
  }

  /**
   * Unescapes a flag value: the delimiters and the escape itself, plus an escaped quote or pipe. A
   * backslash before a quote is an escaped quote whatever the configured escape is.
   */
  private String unescapeValue(String input) {
    var unescaped = unescape(input, config, false, VALUE_ESCAPABLE);
    return config.escape().equals("\\") ? unescaped : unescaped.replace("\\\"", "\"");
  }

  private static String unescape(
      String input, ParserConfig config, boolean preserveQuotedLiterals, String literals) {
    if (input == null || input.isEmpty()) return input;
    String escape = config.escape();
    String opening = config.opening();
    String closing = config.closing();
    var result = new StringBuilder(input.length());
    int i = 0;
    boolean inQuotes = false;
    while (i < input.length()) {
      if (preserveQuotedLiterals) {
        if (input.charAt(i) == '"') inQuotes = !inQuotes;
        if (inQuotes) {
          if (input.charAt(i) == '\\' && i + 1 < input.length()) {
            result.append(input.charAt(i++));
          }
          result.append(input.charAt(i++));
          continue;
        }
      }
      if (input.startsWith(escape, i)) {
        int nextIdx = i + escape.length();
        if (input.startsWith(opening, nextIdx)) {
          result.append(opening);
          i = nextIdx + opening.length();
          continue;
        } else if (input.startsWith(closing, nextIdx)) {
          result.append(closing);
          i = nextIdx + closing.length();
          continue;
        } else if (input.startsWith(escape, nextIdx)) {
          result.append(escape);
          i = nextIdx + escape.length();
          continue;
        } else if (nextIdx < input.length() && literals.indexOf(input.charAt(nextIdx)) >= 0) {
          result.append(input.charAt(nextIdx));
          i = nextIdx + 1;
          continue;
        }
      }
      result.append(input.charAt(i));
      i++;
    }
    return result.toString();
  }

  /**
   * Whether a raw filter string is the {@code tab} kind with optional {@code [N]} constraint. Null
   * or empty filter returns {@code false}.
   */
  static boolean isTabFilter(String filter) {
    return filterKind(filter).equals("tab");
  }

  private static String filterKind(String filter) {
    if (filter == null) return "";
    int bracket = filter.indexOf('[');
    return (bracket >= 0 ? filter.substring(0, bracket) : filter).trim().toLowerCase(Locale.ROOT);
  }

  /**
   * Checks whether the specified key is a built-in or reserved prompt type key (case-insensitive).
   * It does not know a parser's key aliases; {@link #resolvePromptType(String)} does.
   *
   * @param key the key to check
   * @return {@code true} if built-in or empty, {@code false} for custom third-party keys
   */
  public static boolean isBuiltInKey(String key) {
    return key == null || BuiltInPromptType.resolve(key).isPresent();
  }

  /**
   * Extracts the {@code -breakIf:<condition>} flag from tag content, compiling the condition with
   * inline compile options (disallowing PAPI placeholders).
   *
   * @param content the raw content string
   * @return a {@link BreakIfResult} with remaining content and compiled {@link Condition} (or
   *     {@code null})
   * @throws IllegalArgumentException if the flag is malformed, duplicated, blank, or contains
   *     invalid syntax
   */
  public static BreakIfResult extractBreakIf(String content) {
    return extractBreakIf(content, ParserConfig.ANGLE_BRACKETS);
  }

  private static BreakIfResult extractBreakIf(String content, ParserConfig config) {
    if (content == null || content.isEmpty()) {
      return new BreakIfResult(content == null ? "" : content, null);
    }

    int flagCount = 0;
    int firstFlagStart = -1;
    int firstExprEnd = -1;
    String conditionSource = null;

    int i = 0;
    boolean inQuotes = false;
    while (i < content.length()) {
      char c = content.charAt(i);
      int escapeLength = escapeLength(content, i, config.escape(), inQuotes);
      if (escapeLength > 0) {
        i += escapeLength;
        continue;
      }
      if (c == '"') {
        inQuotes = !inQuotes;
        i++;
        continue;
      }
      if (!inQuotes) {
        if (isBreakIfStart(content, i) && content.regionMatches(true, i, "-breakif", 0, 8)) {
          int candidateStart = i;
          if (i + 8 >= content.length() || content.charAt(i + 8) != ':') {
            int tokenEnd = i + 8;
            while (tokenEnd < content.length()
                && !Character.isWhitespace(content.charAt(tokenEnd))) {
              tokenEnd++;
            }
            throw new IllegalArgumentException(
                "Malformed -breakIf flag in tag: " + content.substring(candidateStart, tokenEnd));
          }
          int exprStart = i + 9;
          if (exprStart >= content.length()) {
            throw new IllegalArgumentException("Empty condition in -breakIf flag");
          }

          // Scan expression
          int exprEnd = findBreakIfExpressionEnd(content, exprStart, config.escape());
          String rawExpr = content.substring(exprStart, exprEnd).trim();
          if (rawExpr.isEmpty()) {
            throw new IllegalArgumentException("Empty condition in -breakIf flag");
          }

          flagCount++;
          if (flagCount > 1) {
            throw new IllegalArgumentException("Duplicate -breakIf flag in tag");
          }

          firstFlagStart = candidateStart;
          firstExprEnd = exprEnd;
          conditionSource = rawExpr;

          i = exprEnd;
          continue;
        }
      }
      i++;
    }

    if (flagCount == 0) {
      return new BreakIfResult(content, null);
    }

    Condition condition;
    try {
      condition =
          ConditionCompiler.compile(
              unescape(conditionSource, config, true, ""), ConditionCompileOptions.forInline());
    } catch (ConditionException e) {
      throw new IllegalArgumentException("Invalid -breakIf condition: " + e.getMessage(), e);
    }

    String remaining = content.substring(0, firstFlagStart) + content.substring(firstExprEnd);
    return new BreakIfResult(remaining, condition);
  }

  /**
   * Extracts unambiguously trailing custom flags (e.g. {@code -glow}, {@code -rarity:epic}, {@code
   * -desc:"Super sword"}) from the tail of the given tag remainder content.
   *
   * <p>Flags are parsed from right to left at token boundaries outside quotes. Prose preceding the
   * trailing flags is preserved intact as remaining display text.
   *
   * @param content the raw remainder content
   * @return the result containing remaining display text and parsed immutable flags map
   * @throws IllegalArgumentException if flags are duplicate, malformed, contain unbalanced quotes,
   *     or exceed count/size limits
   */
  public static CustomFlagsResult extractTrailingCustomFlags(String content) {
    if (content == null || content.isEmpty()) {
      return new CustomFlagsResult(content == null ? "" : content, Map.of());
    }

    var flags = new LinkedHashMap<String, String>();
    var remaining = content;

    while (true) {
      remaining = remaining.stripTrailing();
      if (remaining.isEmpty()) {
        break;
      }

      if (remaining.endsWith("\"")) {
        int quoteEnd = remaining.length() - 1;
        int trailingBackslashes = 0;
        for (int j = quoteEnd - 1; j >= 0 && remaining.charAt(j) == '\\'; j--) {
          trailingBackslashes++;
        }
        if (trailingBackslashes % 2 != 0) {
          // An escaped quote is display text, not the end of a -flag:"value".
          break;
        }
        int quoteStart = -1;
        for (int i = quoteEnd - 1; i >= 0; i--) {
          if (remaining.charAt(i) == '"') {
            int backslashCount = 0;
            for (int j = i - 1; j >= 0 && remaining.charAt(j) == '\\'; j--) {
              backslashCount++;
            }
            if (backslashCount % 2 == 0) {
              quoteStart = i;
              break;
            }
          }
        }

        if (quoteStart == -1) {
          throw new IllegalArgumentException(
              "Unbalanced or unclosed quotes in custom flag: " + remaining);
        }

        if (quoteStart <= 0 || remaining.charAt(quoteStart - 1) != ':') {
          // Not preceded by ':', so this is quoted text like "hello", not a -flag:"value".
          break;
        }

        int colonIdx = quoteStart - 1;
        int dashIdx = -1;
        for (int i = colonIdx - 1; i >= 0; i--) {
          char c = remaining.charAt(i);
          if (c == '-') {
            if (i == 0 || Character.isWhitespace(remaining.charAt(i - 1))) {
              dashIdx = i;
              break;
            }
          } else if (Character.isWhitespace(c)) {
            break;
          }
        }

        if (dashIdx == -1) {
          break;
        }

        String rawName = remaining.substring(dashIdx + 1, colonIdx);
        if (!CUSTOM_FLAG_NAME_PATTERN.matcher(rawName).matches()) {
          throw new IllegalArgumentException(
              "Malformed custom flag name '-" + rawName + "' in: " + remaining);
        }

        String value = remaining.substring(quoteStart + 1, quoteEnd);
        addCustomFlag(flags, rawName, value);
        remaining = remaining.substring(0, dashIdx);
      } else {
        int lastSpace = -1;
        for (int i = remaining.length() - 1; i >= 0; i--) {
          if (Character.isWhitespace(remaining.charAt(i))) {
            lastSpace = i;
            break;
          }
        }

        int tokenStart = lastSpace == -1 ? 0 : lastSpace + 1;
        String token = remaining.substring(tokenStart);

        if (!token.startsWith("-")) {
          break;
        }

        int colonIdx = token.indexOf(':');
        if (colonIdx >= 0) {
          String rawName = token.substring(1, colonIdx);
          String value = token.substring(colonIdx + 1);

          if (value.isEmpty()) {
            throw new IllegalArgumentException("Malformed custom flag with empty value: " + token);
          }
          if (value.indexOf('"') >= 0) {
            throw new IllegalArgumentException("Malformed custom flag syntax: " + token);
          }
          if (!CUSTOM_FLAG_NAME_PATTERN.matcher(rawName).matches()) {
            throw new IllegalArgumentException(
                "Malformed custom flag name '-" + rawName + "' in: " + token);
          }
          addCustomFlag(flags, rawName, value);
          remaining = remaining.substring(0, tokenStart);
        } else {
          String rawName = token.substring(1);
          if (rawName.isEmpty()) {
            break;
          }
          if (!CUSTOM_FLAG_NAME_PATTERN.matcher(rawName).matches()) {
            break;
          }
          addCustomFlag(flags, rawName, "true");
          remaining = remaining.substring(0, tokenStart);
        }
      }
    }

    if (flags.size() > MAX_CUSTOM_FLAGS) {
      throw new IllegalArgumentException(
          "Exceeded maximum allowed custom flags ("
              + MAX_CUSTOM_FLAGS
              + "): found "
              + flags.size());
    }

    int aggregateLength = 0;
    for (String val : flags.values()) {
      aggregateLength += val.length();
    }
    if (aggregateLength > MAX_CUSTOM_FLAGS_AGGREGATE_LENGTH) {
      throw new IllegalArgumentException(
          "Custom flags aggregate value length ("
              + aggregateLength
              + ") exceeds limit of "
              + MAX_CUSTOM_FLAGS_AGGREGATE_LENGTH);
    }

    return new CustomFlagsResult(remaining, Collections.unmodifiableMap(flags));
  }

  private static void addCustomFlag(Map<String, String> flags, String rawName, String value) {
    if (rawName.length() > MAX_CUSTOM_FLAG_NAME_LENGTH) {
      throw new IllegalArgumentException(
          "Custom flag name '-"
              + rawName
              + "' exceeds maximum length ("
              + MAX_CUSTOM_FLAG_NAME_LENGTH
              + ")");
    }
    if (value.length() > MAX_CUSTOM_FLAG_VALUE_LENGTH) {
      throw new IllegalArgumentException(
          "Custom flag value for '-"
              + rawName
              + "' exceeds maximum length ("
              + MAX_CUSTOM_FLAG_VALUE_LENGTH
              + ")");
    }

    var canonicalName = rawName.toLowerCase(Locale.ROOT);
    if (flags.putIfAbsent(canonicalName, value) != null) {
      throw new IllegalArgumentException("Duplicate custom flag: -" + rawName);
    }
  }
}

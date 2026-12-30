package dev.cyr1en.promptcore;

import dev.cyr1en.promptcore.logic.condition.Condition;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A single parsed prompt tag extracted from a command string.
 *
 * <p>A tag like {@code <a:Why? -ds -iv:req>} produces a PromptTag with:
 *
 * <ul>
 *   <li>{@code rawTag = "<a:Why? -ds -iv:req>"} — the original tag text for replacement
 *   <li>{@code key = "a"} — the prompt type key (empty for chat, "a" for anvil, etc.)
 *   <li>{@code displayText = "Why?"} — the text shown to the user
 *   <li>{@code sanitize = false} — answer sanitization disabled
 *   <li>{@code validatorAlias = "req"} — input validator to apply
 *   <li>{@code type = NONE} — no type constraint on the answer
 *   <li>{@code subTags = []} — empty for a single-row tag
 *   <li>{@code preset = false} — not a JSON preset reference
 *   <li>{@code flags = {}} — arbitrary custom key-value flags for extensible screens
 *   <li>{@code breakIf = null} — optional compiled condition evaluated after answer submission
 * </ul>
 *
 * <h2>Preset tags</h2>
 *
 * <p>A tag of the form {@code <@id>} is a <b>preset reference</b>: the id is the key into the
 * plugin's {@code PresetRegistry}. For preset tags, {@code displayText} holds the id and {@link
 * #isPreset()} returns {@code true}. {@code key} is the empty string because the screen type comes
 * from the JSON definition, not the inline tag.
 *
 * <h2>Compound tags</h2>
 *
 * <p>Dialog tags support a compound form: {@code <d:choice[set,add]:Sub && d:num[0,24]:Value>}
 * produces a {@code PromptTag} with two {@code subTags} — one per {@code &&}-separated row. The
 * outer tag's {@code key}, {@code filter}, {@code displayText}, {@code sanitize}, {@code
 * validatorAlias}, and {@code type} are the <b>block-level</b> values; the individual input rows
 * live in {@code subTags()}. A row inherits the block validator unless it specifies an additional
 * {@code -field-iv:alias}, in which case its own {@code validatorAlias} identifies that check.
 * Block-level flags are extracted from whichever sub-segment of the original tag contains them, but
 * typically the user writes them at the end of the compound block. The block-level {@code filter}
 * and {@code displayText} are empty for compound tags — they have no row-level meaning.
 *
 * @param rawTag the complete original tag including delimiters (e.g. {@code <a:text>})
 * @param key the prompt type key (empty string for chat prompts); for compound tags, the first
 *     sub-tag's key
 * @param filter the filter slot (second colon segment); null/empty for compound tags
 * @param displayText the text content after stripping flags; empty for compound tags. For preset
 *     tags this holds the preset id
 * @param sanitize whether to strip color codes and symbols from the answer (block-level)
 * @param validatorAlias the input validator alias (nullable, block-level)
 * @param type the expected answer type constraint (block-level)
 * @param subTags individual input rows for compound tags; empty list for single-row tags
 * @param preset whether this tag is a JSON preset reference (e.g. {@code <@my_prompt>})
 * @param title optional title-wrapper configuration extracted from the {@code -t} flag; {@code
 *     null} when no title wrapper is requested
 * @param timeout optional timeout in seconds extracted from the {@code -timeout} flag; {@code null}
 *     when no timeout override is requested
 * @param flags immutable map of custom trailing flag names to string values (e.g. {@code
 *     -rarity:rare})
 * @param breakIf optional compiled condition to evaluate for early flow termination
 * @param grammarSource tag content with parser flags removed and grammar escapes intact
 */
public record PromptTag(
    String rawTag,
    String key,
    String filter,
    String displayText,
    boolean sanitize,
    String validatorAlias,
    AnswerType type,
    List<PromptTag> subTags,
    boolean preset,
    TitleConfig title,
    Integer timeout,
    Map<String, String> flags,
    Condition breakIf,
    String grammarSource) {

  /**
   * Flag name ({@code -allowargs}) stored in {@link #flags()} when a prompt may be answered with
   * several command arguments or a leading {@code @} in a delegated (console-run) session.
   */
  public static final String ALLOW_ARGS_FLAG = "allowargs";

  /** Opt out of echoing the completed command when this prompt contributes an answer. */
  public static final String SENSITIVE_FLAG = "sensitive";

  /**
   * Flag name ({@code -follow}) stored in {@link #flags()} when the player goes to the server of
   * the player they pick, and the command runs there. Only for a player prompt.
   */
  public static final String FOLLOW_FLAG = "follow";

  /** Describes an optional type constraint on the answer value. */
  public enum AnswerType {
    /** No type constraint — accept any string. */
    NONE,
    /** Answer must parse as an integer. */
    INTEGER,
    /** Answer must be a non-empty string. */
    STRING
  }

  /** Compact constructor that validates non-null components, bounds, and makes defensive copies. */
  public PromptTag {
    Objects.requireNonNull(rawTag);
    Objects.requireNonNull(key);
    Objects.requireNonNull(displayText);
    Objects.requireNonNull(type);
    Objects.requireNonNull(grammarSource);
    if (timeout != null && (timeout < 1 || timeout > 3600)) {
      throw new IllegalArgumentException(
          "Timeout must be between 1 and 3600 seconds, got: " + timeout);
    }
    subTags = subTags == null ? List.of() : List.copyOf(subTags);
    flags = flags == null ? Map.of() : Map.copyOf(flags);
  }

  /** Constructor for callers that supply their own display text as grammar source. */
  public PromptTag(
      String rawTag,
      String key,
      String filter,
      String displayText,
      boolean sanitize,
      String validatorAlias,
      AnswerType type,
      List<PromptTag> subTags,
      boolean preset,
      TitleConfig title,
      Integer timeout,
      Map<String, String> flags,
      Condition breakIf) {
    this(
        rawTag,
        key,
        filter,
        displayText,
        sanitize,
        validatorAlias,
        type,
        subTags,
        preset,
        title,
        timeout,
        flags,
        breakIf,
        displayText);
  }

  /**
   * Convenience shortcut for a single-row tag (no sub-tags) with default sanitize=true, no
   * validator, no type constraint, no title wrapper, no timeout, {@code preset = false}, and empty
   * flags.
   */
  public PromptTag(String rawTag, String key, String filter, String displayText) {
    this(
        rawTag,
        key,
        filter,
        displayText,
        true,
        null,
        AnswerType.NONE,
        List.of(),
        false,
        null,
        null,
        Map.of(),
        null);
  }

  /**
   * Convenience shortcut with sanitize and validator but no type constraint, no sub-tags, no title
   * wrapper, no timeout, {@code preset = false}, and empty flags.
   */
  public PromptTag(
      String rawTag,
      String key,
      String filter,
      String displayText,
      boolean sanitize,
      String validatorAlias) {
    this(
        rawTag,
        key,
        filter,
        displayText,
        sanitize,
        validatorAlias,
        AnswerType.NONE,
        List.of(),
        false,
        null,
        null,
        Map.of(),
        null);
  }

  /**
   * Convenience shortcut carrying all block-level fields but no title wrapper, no timeout, and
   * empty flags. Preserves backward compatibility for callers that construct a {@code PromptTag}
   * before those features.
   */
  public PromptTag(
      String rawTag,
      String key,
      String filter,
      String displayText,
      boolean sanitize,
      String validatorAlias,
      AnswerType type,
      List<PromptTag> subTags,
      boolean preset) {
    this(
        rawTag,
        key,
        filter,
        displayText,
        sanitize,
        validatorAlias,
        type,
        subTags,
        preset,
        null,
        null,
        Map.of(),
        null);
  }

  /**
   * Convenience shortcut carrying all block-level fields including title wrapper, but no timeout
   * and empty flags. Preserves backward compatibility for callers that construct a {@code
   * PromptTag} before timeout/flags.
   */
  public PromptTag(
      String rawTag,
      String key,
      String filter,
      String displayText,
      boolean sanitize,
      String validatorAlias,
      AnswerType type,
      List<PromptTag> subTags,
      boolean preset,
      TitleConfig title) {
    this(
        rawTag,
        key,
        filter,
        displayText,
        sanitize,
        validatorAlias,
        type,
        subTags,
        preset,
        title,
        null,
        Map.of(),
        null);
  }

  /**
   * Convenience shortcut carrying all fields except custom flags (empty flags map) and no breakIf
   * condition. Preserves backward compatibility for 11-argument callers prior to custom flag
   * support.
   */
  public PromptTag(
      String rawTag,
      String key,
      String filter,
      String displayText,
      boolean sanitize,
      String validatorAlias,
      AnswerType type,
      List<PromptTag> subTags,
      boolean preset,
      TitleConfig title,
      Integer timeout) {
    this(
        rawTag,
        key,
        filter,
        displayText,
        sanitize,
        validatorAlias,
        type,
        subTags,
        preset,
        title,
        timeout,
        Map.of(),
        null);
  }

  /**
   * Convenience shortcut carrying all fields except breakIf condition (null breakIf). Preserves
   * backward compatibility for 12-argument callers prior to breakIf support.
   */
  public PromptTag(
      String rawTag,
      String key,
      String filter,
      String displayText,
      boolean sanitize,
      String validatorAlias,
      AnswerType type,
      List<PromptTag> subTags,
      boolean preset,
      TitleConfig title,
      Integer timeout,
      Map<String, String> flags) {
    this(
        rawTag,
        key,
        filter,
        displayText,
        sanitize,
        validatorAlias,
        type,
        subTags,
        preset,
        title,
        timeout,
        flags,
        null);
  }

  /**
   * Whether this tag carries one or more {@code &&}-delimited sub-tags. Compound tags render as one
   * dialog with multiple input rows.
   */
  public boolean isCompound() {
    return !subTags.isEmpty();
  }

  /**
   * Whether this tag is a JSON preset reference of the form {@code <@id>}. Preset tags do not carry
   * inline display text or screen-type routing; their content comes from the {@code
   * PresetRegistry}.
   */
  public boolean isPreset() {
    return preset;
  }

  /** Whether this tag opts in to multi-argument answers in delegated sessions. */
  public boolean allowsArgs() {
    var value = flags.get(ALLOW_ARGS_FLAG);
    return value != null && "true".equalsIgnoreCase(value.trim());
  }

  /** Whether the completed command could disclose sensitive input. */
  public boolean sensitive() {
    return "true".equalsIgnoreCase(flags.get(SENSITIVE_FLAG));
  }

  /**
   * Whether the player goes to the server of the player they pick here. A tag of a custom screen
   * may have a flag of its own with this name.
   */
  public boolean follows() {
    return "true".equalsIgnoreCase(flags.get(FOLLOW_FLAG));
  }

  /** Whether this tag has an attached breakIf condition. */
  public boolean hasBreakIf() {
    return breakIf != null;
  }
}

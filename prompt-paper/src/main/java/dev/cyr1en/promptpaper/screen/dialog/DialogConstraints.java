package dev.cyr1en.promptpaper.screen.dialog;

import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Per-tag input constraints parsed from a {@code PromptTag} filter slot, merged with {@link
 * DialogConfig} defaults. Each kind (TEXT, NUMBER, CHOICE, TAB) has its own subset of fields;
 * unused fields are zeroed.
 */
public record DialogConstraints(
    DialogInputKind kind,
    String rawFilter,
    /* text-only */ int maxLength,
    boolean multiline,
    int multilineMaxLines,
    int width,
    /* choice-only */ List<String> options,
    /* number-only */ float min,
    float max,
    float step,
    float initial,
    /* tab-only */ Integer maxButtons,
    /* body[item]-only */ String bodyItemModel,
    /* parse diagnostics */ List<String> warnings) {
  /** Widest text input Paper's {@code TextDialogInput} builder accepts. */
  public static final int MAX_TEXT_WIDTH = 1024;

  public DialogConstraints {
    warnings = warnings == null ? List.of() : List.copyOf(warnings);
  }

  public DialogConstraints(
      DialogInputKind kind,
      String rawFilter,
      int maxLength,
      boolean multiline,
      int multilineMaxLines,
      int width,
      List<String> options,
      float min,
      float max,
      float step,
      float initial,
      Integer maxButtons) {
    this(
        kind,
        rawFilter,
        maxLength,
        multiline,
        multilineMaxLines,
        width,
        options,
        min,
        max,
        step,
        initial,
        maxButtons,
        null,
        List.of());
  }

  public DialogConstraints(
      DialogInputKind kind,
      String rawFilter,
      int maxLength,
      boolean multiline,
      int multilineMaxLines,
      int width,
      List<String> options,
      float min,
      float max,
      float step,
      float initial,
      Integer maxButtons,
      String bodyItemModel) {
    this(
        kind,
        rawFilter,
        maxLength,
        multiline,
        multilineMaxLines,
        width,
        options,
        min,
        max,
        step,
        initial,
        maxButtons,
        bodyItemModel,
        List.of());
  }

  List<String> choiceIds() {
    var ids = options.stream().map(String::trim).filter(id -> !id.isEmpty()).toList();
    return ids.isEmpty() ? List.of("") : ids;
  }

  public boolean acceptsChoice(String value) {
    return value != null && choiceIds().contains(value);
  }

  public boolean acceptsText(String value) {
    return value != null
        && value.length() <= maxLength
        && value.chars().filter(ch -> ch == '\n').count() < multilineMaxLines;
  }

  public boolean acceptsNumber(Float value) {
    if (value == null || !Float.isFinite(value)) {
      return false;
    }
    // Minecraft checks the slider position in float arithmetic, which can round at the endpoints.
    var position = (value - min) / (max - min);
    var steps = Math.round((value - initial) / step);
    return position >= 0f && position <= 1f && value == initial + steps * step;
  }

  /**
   * Parses a raw filter string into constraints, falling back to the given {@link DialogConfig}
   * defaults for any unspecified values.
   */
  public static DialogConstraints from(String filter, DialogConfig defaults) {
    var kind = DialogInputKind.parse(filter);
    var bracketIdx = filter == null ? -1 : filter.indexOf('[');
    var bracketContent = bracketIdx >= 0 ? extractBracket(filter.substring(bracketIdx)) : "";

    return switch (kind) {
      // Unknown filters fall through to a text field.
      case TEXT -> parseText(bracketContent, defaults);
      case CHOICE -> parseChoice(bracketContent, defaults);
      case NUMBER -> parseNumber(bracketContent, defaults);
      case TAB -> parseTab(bracketContent, defaults);
      // The proxy knows the options.
      case SERVER ->
          new DialogConstraints(
              kind, bracketContent, 0, false, 0, 200, List.of(), 0f, 0f, 0f, 0f, null);
      // TITLE rows are handled by DialogPromptScreen's constructor.
      case TITLE -> parseTitle(bracketContent, defaults);
      case BODY -> parseBody(bracketContent, defaults);
    };
  }

  private static DialogConstraints parseTitle(String bracket, DialogConfig d) {
    return new DialogConstraints(
        DialogInputKind.TITLE, bracket, 0, false, 0, 200, List.of(), 0f, 0f, 0f, 0f, null);
  }

  private static DialogConstraints parseBody(String bracket, DialogConfig d) {
    String explicitType = null;
    int width = 0; // 0 = no explicit width; let the client auto-wrap.
    String itemModel = null;
    boolean hasItemModelOption = false;
    var warnings = new ArrayList<String>();

    if (!bracket.isBlank()) {
      for (var rawPart : bracket.split(",")) {
        var part = rawPart.trim();
        if (part.isEmpty()) continue;
        int eq = part.indexOf('=');
        if (eq >= 0) {
          var key = part.substring(0, eq).trim();
          var val = part.substring(eq + 1).trim();
          if (key.equals("width")) {
            try {
              width = clampInt(Integer.parseInt(val), 1, 1024);
            } catch (NumberFormatException e) {
              warnings.add("Invalid body[...] width '" + val + "', ignoring");
            }
          } else if (key.equals("item_model")) {
            hasItemModelOption = true;
            if (!val.isEmpty()) {
              itemModel = val;
            } else {
              warnings.add("Empty item_model in body[...], ignoring");
            }
          } else {
            warnings.add(
                "Unknown body[...] option '" + key + "' (supported: width, item_model), ignoring");
          }
        } else if (part.equalsIgnoreCase("item")
            || part.equalsIgnoreCase("plain")
            || part.equalsIgnoreCase("text")) {
          var normalized = part.toLowerCase(Locale.ROOT);
          if (explicitType == null) {
            explicitType = normalized;
          } else if (!explicitType.equals(normalized)) {
            warnings.add(
                "Conflicting body[...] type '"
                    + part
                    + "' (already '"
                    + explicitType
                    + "'), ignoring");
          }
        } else {
          try {
            width = clampInt(Integer.parseInt(part), 1, 1024);
          } catch (NumberFormatException e) {
            warnings.add("Unknown body[...] option '" + part + "', ignoring");
          }
        }
      }
    }

    String type;
    if (explicitType != null) {
      type = explicitType;
      if (hasItemModelOption && !"item".equals(type)) {
        warnings.add("item_model is only supported on body[item], ignoring");
        itemModel = null;
      }
    } else if (hasItemModelOption) {
      type = "item";
    } else {
      type = "";
    }

    return new DialogConstraints(
        DialogInputKind.BODY,
        type,
        0,
        false,
        0,
        width,
        List.of(),
        0f,
        0f,
        0f,
        0f,
        null,
        itemModel,
        warnings);
  }

  private static DialogConstraints parseText(String bracket, DialogConfig d) {
    var dText = d.text();
    var maxLength = dText.maxLength();
    var maxLines = dText.multiline() ? dText.multilineMaxLines() : 1;
    var width = dText.width();

    if (!bracket.isEmpty()) {
      if (bracket.contains("=")) {
        // Key-value parsing.
        var parts = bracket.split(",");
        for (var part : parts) {
          var p = part.trim();
          if (p.startsWith("max_length=")) {
            try {
              maxLength = clampInt(Integer.parseInt(p.substring(11)), 1, 8192);
            } catch (NumberFormatException ignored) {
            }
          } else if (p.startsWith("max_lines=")) {
            try {
              maxLines = clampInt(Integer.parseInt(p.substring(10)), 1, 8192);
            } catch (NumberFormatException ignored) {
            }
          } else if (p.startsWith("width=")) {
            try {
              width = Integer.parseInt(p.substring(6));
            } catch (NumberFormatException ignored) {
            }
          }
        }
      } else {
        // Positional parsing.
        var parts = bracket.split(",");
        if (parts.length >= 1) {
          try {
            maxLength = clampInt(Integer.parseInt(parts[0].trim()), 1, 8192);
          } catch (NumberFormatException ignored) {
          }
        }
        if (parts.length >= 2) {
          try {
            maxLines = clampInt(Integer.parseInt(parts[1].trim()), 1, 8192);
          } catch (NumberFormatException ignored) {
          }
        }
        if (parts.length >= 3) {
          try {
            width = Integer.parseInt(parts[2].trim());
          } catch (NumberFormatException ignored) {
          }
        }
      }
    }
    // Paper's text input rejects widths outside [1, 1024]; the configured default is not capped.
    width = clampInt(width, 1, MAX_TEXT_WIDTH);
    return new DialogConstraints(
        DialogInputKind.TEXT,
        bracket,
        maxLength,
        maxLines > 1,
        maxLines,
        width,
        List.of(),
        0f,
        0f,
        0f,
        0f,
        null);
  }

  private static DialogConstraints parseChoice(String bracket, DialogConfig d) {
    var options = d.choice().defaultOptions();
    if (!bracket.isBlank()) {
      options = List.of(bracket.split(","));
    }
    return new DialogConstraints(
        DialogInputKind.CHOICE, bracket, 0, false, 0, 200, options, 0f, 0f, 0f, 0f, null);
  }

  private static DialogConstraints parseNumber(String bracket, DialogConfig d) {
    return number(bracket.isEmpty() ? List.of() : List.of(bracket.split(",")), bracket, d);
  }

  /**
   * Builds number constraints from positional {@code [min, max, step, initial]} values, falling
   * back to the given {@link DialogConfig} defaults for blank, missing or malformed entries. Shared
   * by inline {@code <d:num[...]>} tags and preset {@code number} rows.
   */
  public static DialogConstraints number(List<String> parts, String rawFilter, DialogConfig d) {
    var dNum = d.number();
    var min = dNum.min();
    var max = dNum.max();
    var step = dNum.step();
    var initial = dNum.effectiveInitial();
    // Resolve initial value based on per-tag range to avoid out-of-bounds exceptions.
    var rangeOverridden = false;
    var perTagInitialSupplied = false;
    try {
      if (parts.size() >= 1 && !parts.get(0).isBlank()) {
        min = Float.parseFloat(parts.get(0).trim());
        rangeOverridden = true;
      }
      if (parts.size() >= 2 && !parts.get(1).isBlank()) {
        max = Float.parseFloat(parts.get(1).trim());
        rangeOverridden = true;
      }
      if (parts.size() >= 3 && !parts.get(2).isBlank())
        step = Float.parseFloat(parts.get(2).trim());
      if (parts.size() >= 4 && !parts.get(3).isBlank()) {
        initial = Float.parseFloat(parts.get(3).trim());
        perTagInitialSupplied = true;
      }
    } catch (NumberFormatException ignored) {
    }
    // Clamp min, max, and step defensively.
    if (min >= max) max = min + 1f;
    if (step <= 0f) step = 1f;
    // The midpoint default is only a starting position: put it on the step grid anchored at min.
    if (!perTagInitialSupplied && (rangeOverridden || dNum.initial() == null)) {
      initial = midpointOnGrid(min, max, step);
    }
    // Clamp initial value to the valid range.
    initial = Math.max(min, Math.min(max, initial));
    return new DialogConstraints(
        DialogInputKind.NUMBER,
        rawFilter,
        0,
        false,
        0,
        200,
        List.of(),
        min,
        max,
        step,
        initial,
        null);
  }

  /**
   * The slider position closest to the middle of {@code [min, max]} on the grid {@code min + k *
   * step}. The client and {@link #acceptsNumber} anchor the steps on the initial value, so an
   * initial value off that grid (such as 32.5 for {@code [1, 64]}) would make every reachable value
   * fractional and the endpoints unreachable.
   */
  static float midpointOnGrid(float min, float max, float step) {
    if (!Float.isFinite(min) || !Float.isFinite(max) || !Float.isFinite(step)) {
      return (min + max) / 2.0f;
    }
    var minValue = new BigDecimal(Float.toString(min));
    var stepValue = new BigDecimal(Float.toString(step));
    var steps = Math.round(((max - min) / 2f) / step);
    var snapped = minValue.add(stepValue.multiply(BigDecimal.valueOf(steps))).floatValue();
    if (snapped > max) snapped -= step;
    return Math.max(min, Math.min(max, snapped));
  }

  /**
   * Formats a submitted number answer: whole values as integers, other values in plain notation
   * rounded to the decimals of the slider's grid, so float noise ({@code 4.999996E-4}) and
   * scientific notation ({@code 2.5E7}) never reach the command.
   */
  public String formatNumber(float value) {
    var decimals =
        Math.max(
            Math.max(decimals(step), decimals(initial)), Math.max(decimals(min), decimals(max)));
    return new BigDecimal(Float.toString(value))
        .setScale(decimals, RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .toPlainString();
  }

  private static int decimals(float value) {
    if (!Float.isFinite(value)) return 0;
    return Math.max(0, new BigDecimal(Float.toString(value)).stripTrailingZeros().scale());
  }

  private static DialogConstraints parseTab(String bracket, DialogConfig d) {
    // Parse optional threshold N from bracket, clamping to a minimum of 1.
    Integer maxButtons = d.tab().maxButtons();
    if (!bracket.isEmpty()) {
      try {
        maxButtons = Integer.parseInt(bracket.trim());
        if (maxButtons < 1) maxButtons = 1;
      } catch (NumberFormatException ignored) {
      }
    }
    return new DialogConstraints(
        DialogInputKind.TAB, bracket, 0, false, 0, 200, List.of(), 0f, 0f, 0f, 0f, maxButtons);
  }

  private static String extractBracket(String s) {
    var end = s.indexOf(']');
    if (end < 0) return s.substring(1);
    return s.substring(1, end).trim();
  }

  private static int clampInt(int v, int lo, int hi) {
    return Math.max(lo, Math.min(hi, v));
  }
}

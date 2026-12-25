package dev.cyr1en.promptpaper.screen.dialog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import java.util.List;
import org.junit.jupiter.api.Test;

class DialogConstraintsTest {

  private final DialogConfig defaults =
      DialogConfig.legacy("Title", "Confirm", "Tooltip", "Cancel", "Tooltip");

  @Test
  void submittedValuesMustMatchTheRenderedInputConstraints() {
    var text = DialogConstraints.from("text[5,2]", defaults);
    assertTrue(text.acceptsText("ab\ncd"));
    assertFalse(text.acceptsText("abcdef"));
    assertFalse(text.acceptsText("a\nb\nc"));
    assertFalse(text.acceptsText(null));

    var choice = DialogConstraints.from("choice[red, blue]", defaults);
    assertTrue(choice.acceptsChoice("blue"));
    assertFalse(choice.acceptsChoice(" blue"));
    assertFalse(choice.acceptsChoice("green"));
    assertFalse(choice.acceptsChoice(null));

    var number = DialogConstraints.from("num[0,1,0.2,0.3]", defaults);
    assertTrue(number.acceptsNumber(0.3f + 2 * 0.2f));
    assertFalse(number.acceptsNumber(0.6f));
    assertFalse(number.acceptsNumber(1.1f));
    assertFalse(number.acceptsNumber(Float.NaN));
    assertFalse(number.acceptsNumber(Float.POSITIVE_INFINITY));
    assertFalse(number.acceptsNumber(null));
  }

  @Test
  void acceptsRoundedMinecraftSliderEndpoint() {
    var number = DialogConstraints.from("num[-1,0,0.1,-0.9]", defaults);

    assertTrue(number.acceptsNumber(5.9604645e-8f));
    assertFalse(number.acceptsNumber(0.1f));
    assertFalse(number.acceptsNumber(1e-8f));
  }

  @Test
  void emptyFilterUsesTextDefaults() {
    var c = DialogConstraints.from(null, defaults);
    assertEquals(DialogInputKind.TEXT, c.kind());
    assertEquals(32, c.maxLength());
    assertEquals(200, c.width());
  }

  @Test
  void emptyFilterBoolFallsBackToText() {
    // `bool` is no longer a valid kind. The parser drops it back to TEXT.
    var c = DialogConstraints.from("bool", defaults);
    assertEquals(DialogInputKind.TEXT, c.kind());
    assertEquals(200, c.width());
  }

  @Test
  void choiceNoDefaults() {
    var c = DialogConstraints.from("choice", defaults);
    assertEquals(DialogInputKind.CHOICE, c.kind());
    assertTrue(c.options().isEmpty());
  }

  @Test
  void choiceOverride() {
    var c = DialogConstraints.from("choice[set,add,query]", defaults);
    assertEquals(DialogInputKind.CHOICE, c.kind());
    assertEquals(List.of("set", "add", "query"), c.options());
  }

  @Test
  void numMinMax() {
    var c = DialogConstraints.from("num[0,100]", defaults);
    assertEquals(DialogInputKind.NUMBER, c.kind());
    assertEquals(0.0f, c.min(), 0.0001f);
    assertEquals(100.0f, c.max(), 0.0001f);
    assertEquals(1.0f, c.step(), 0.0001f); // default
    assertEquals(50.0f, c.initial(), 0.0001f); // midpoint
  }

  @Test
  void numMinMaxStep() {
    var c = DialogConstraints.from("num[0,100,5]", defaults);
    assertEquals(5.0f, c.step(), 0.0001f);
    assertEquals(50.0f, c.initial(), 0.0001f); // midpoint
  }

  @Test
  void numFullSpec() {
    var c = DialogConstraints.from("num[0,100,1,5]", defaults);
    assertEquals(0.0f, c.min(), 0.0001f);
    assertEquals(100.0f, c.max(), 0.0001f);
    assertEquals(1.0f, c.step(), 0.0001f);
    assertEquals(5.0f, c.initial(), 0.0001f);
  }

  @Test
  void numFloatStep() {
    var c = DialogConstraints.from("num[0,1,0.1,0.5]", defaults);
    assertEquals(0.1f, c.step(), 0.0001f);
    assertEquals(0.5f, c.initial(), 0.0001f);
  }

  @Test
  void numMalformedFallsBackToDefaults() {
    var c = DialogConstraints.from("num[abc,def]", defaults);
    assertEquals(0.0f, c.min(), 0.0001f);
    assertEquals(100.0f, c.max(), 0.0001f);
  }

  @Test
  void numMinGteMaxClampsMax() {
    var c = DialogConstraints.from("num[100,50]", defaults);
    assertEquals(100.0f, c.min(), 0.0001f);
    assertEquals(101.0f, c.max(), 0.0001f); // clamped
  }

  @Test
  void numZeroStepClampsToOne() {
    var c = DialogConstraints.from("num[0,100,0]", defaults);
    assertEquals(1.0f, c.step(), 0.0001f);
  }

  @Test
  void numPerTagRangeOverridesConfigDefaultInitial() {
    // Regression test: config defaults resolve `effectiveInitial()`
    // against the config range (0..100 → 50). When the per-tag supplies
    // a narrower range like num[0,24], the parser must re-resolve the
    // initial against the per-tag range, not carry the config default.
    // Paper's NumberRangeDialogInput rejects initial < min or > max,
    // so passing through 50 throws IllegalArgumentException at dialog
    // build time.
    var c = DialogConstraints.from("num[0,24]", defaults);
    assertEquals(0.0f, c.min(), 0.0001f);
    assertEquals(24.0f, c.max(), 0.0001f);
    assertEquals(
        12.0f, c.initial(), 0.0001f, "Initial must be per-tag midpoint, not config midpoint");
  }

  @Test
  void numPerTagRangeWithCustomConfigInitialStillUsesPerTagMidpoint() {
    // Even when the config pins a custom initial (e.g. 75), a per-tag
    // range override resets the default to the per-tag midpoint. The
    // config initial only applies when the per-tag does not override
    // the range at all.
    var cfg =
        new DialogConfig(
            "T",
            new DialogConfig.ConfirmButton("OK", ""),
            new DialogConfig.CancelButton("Cancel", ""),
            DialogConfig.TextDefaults.DEFAULTS,
            DialogConfig.ChoiceDefaults.DEFAULTS,
            new DialogConfig.NumberDefaults(0f, 100f, 1f, 75f),
            DialogConfig.TabDefaults.DEFAULTS);
    var c = DialogConstraints.from("num[0,24]", cfg);
    assertEquals(12.0f, c.initial(), 0.0001f, "Per-tag range win: re-resolve to per-tag midpoint");
  }

  @Test
  void numPerTagInitialAboveOwnRangeIsClamped() {
    // The 4-arg per-tag form can pin an initial that lies above the
    // per-tag range. The clamp is the last line of defense so Paper's
    // builder does not throw at dialog open.
    var c = DialogConstraints.from("num[0,24,1,99]", defaults);
    assertEquals(24.0f, c.initial(), 0.0001f, "Initial above max must clamp to max");
  }

  @Test
  void numPerTagInitialBelowMinIsClamped() {
    var c = DialogConstraints.from("num[10,24,1,0]", defaults);
    assertEquals(10.0f, c.initial(), 0.0001f, "Initial below min must clamp to min");
  }

  @Test
  void numPerTagRangeWithFullSpecUsesPerTagInitial() {
    // The 4-arg per-tag form MUST use the per-tag initial, not the
    // per-tag midpoint and not the config default. This guards the
    // precedence rule when both per-tag range AND per-tag initial
    // are present.
    var c = DialogConstraints.from("num[0,24,1,5]", defaults);
    assertEquals(0.0f, c.min(), 0.0001f);
    assertEquals(24.0f, c.max(), 0.0001f);
    assertEquals(5.0f, c.initial(), 0.0001f, "Per-tag initial wins over midpoint re-resolution");
  }

  /**
   * Values a vanilla client can send for a number-range input: it anchors the steps on the initial
   * value ({@code initial + round((v - initial) / step) * step}) and moves an out-of-range result
   * one step back inside.
   */
  private static java.util.SortedSet<Float> clientReachableValues(DialogConstraints c) {
    var values = new java.util.TreeSet<Float>();
    for (int i = 0; i <= 20_000; i++) {
      float raw = c.min() + (i / 20_000f) * (c.max() - c.min());
      int steps = Math.round((raw - c.initial()) / c.step());
      float value = c.initial() + steps * c.step();
      if (value < c.min()) value = c.initial() + (steps + 1) * c.step();
      if (value > c.max()) value = c.initial() + (steps - 1) * c.step();
      values.add(value);
    }
    return values;
  }

  private static void assertWholeSliderReachesBothEnds(DialogConstraints c) {
    var values = clientReachableValues(c);
    assertEquals(c.min(), values.first(), 0f, "the minimum must be reachable");
    assertEquals(c.max(), values.last(), 0f, "the maximum must be reachable");
    for (var value : values) {
      assertEquals(Math.floor(value), value, 0f, "every value must be whole: " + values);
      assertTrue(c.acceptsNumber(value), "the server must accept " + value);
    }
  }

  @Test
  void numOddRangeMidpointIsOnTheStepGrid() {
    var c = DialogConstraints.from("num[1,64]", defaults);
    assertEquals(32f, Math.floor(c.initial()), 1f);
    assertEquals(Math.floor(c.initial()), c.initial(), 0f, "initial must not be 32.5");
    assertWholeSliderReachesBothEnds(c);
    assertWholeSliderReachesBothEnds(DialogConstraints.from("num[1,10]", defaults));
    // Max defaults to 100, so the plain midpoint would be 50.5.
    assertWholeSliderReachesBothEnds(DialogConstraints.from("num[1]", defaults));
  }

  @Test
  void numPresetRowOddRangeMidpointIsOnTheStepGrid() {
    var c = DialogConstraints.number(List.of("1", "64"), "", defaults);
    assertWholeSliderReachesBothEnds(c);
  }

  @Test
  void numConfigRangeWithoutInitialUsesMidpointOnTheStepGrid() {
    var cfg =
        new DialogConfig(
            "T",
            new DialogConfig.ConfirmButton("OK", ""),
            new DialogConfig.CancelButton("Cancel", ""),
            DialogConfig.TextDefaults.DEFAULTS,
            DialogConfig.ChoiceDefaults.DEFAULTS,
            new DialogConfig.NumberDefaults(1f, 64f, 1f, null),
            DialogConfig.TabDefaults.DEFAULTS);
    assertWholeSliderReachesBothEnds(DialogConstraints.from("num", cfg));
  }

  @Test
  void numMidpointSnapsToCoarseAndFractionalSteps() {
    // Grid 0, 3, 6, 9: the plain midpoint 5 is off the grid.
    assertEquals(6f, DialogConstraints.from("num[0,10,3]", defaults).initial(), 0f);
    assertEquals(0.5f, DialogConstraints.from("num[0,1,0.1]", defaults).initial(), 0f);
    assertEquals(32f, DialogConstraints.from("num[0,64,8]", defaults).initial(), 0f);
  }

  @Test
  void numExplicitInitialIsKeptAsWritten() {
    var cfg =
        new DialogConfig(
            "T",
            new DialogConfig.ConfirmButton("OK", ""),
            new DialogConfig.CancelButton("Cancel", ""),
            DialogConfig.TextDefaults.DEFAULTS,
            DialogConfig.ChoiceDefaults.DEFAULTS,
            new DialogConfig.NumberDefaults(0f, 100f, 1f, 75.5f),
            DialogConfig.TabDefaults.DEFAULTS);
    assertEquals(75.5f, DialogConstraints.from("num", cfg).initial(), 0f);
    assertEquals(2.5f, DialogConstraints.from("num[1,64,1,2.5]", defaults).initial(), 0f);
  }

  @Test
  void numberAnswersAreWholeWhenTheValueIsWhole() {
    var coarse = DialogConstraints.from("num[0,64,8]", defaults);
    assertEquals("32", coarse.formatNumber(32f));
    var wide = DialogConstraints.from("num[0,100000000,1000000]", defaults);
    assertEquals("25000000", wide.formatNumber(25_000_000f));
    assertEquals("32", DialogConstraints.from("num[0,64]", defaults).formatNumber(32f));
    assertEquals("0", DialogConstraints.from("num[-1,1]", defaults).formatNumber(-0f));
  }

  @Test
  void fractionalNumberAnswersUsePlainNotationOnTheStepGrid() {
    var tiny = DialogConstraints.number(List.of("0", "0.01", "0.0005"), "", defaults);
    // What the client's float arithmetic sends for the lowest notch above zero.
    assertEquals("0.0005", tiny.formatNumber(4.999996E-4f));
    var tenths = DialogConstraints.from("num[0,1,0.1]", defaults);
    assertEquals("0.7", tenths.formatNumber(0.70000005f));
    var offset = DialogConstraints.from("num[0,10,1,0.25]", defaults);
    assertEquals("3.25", offset.formatNumber(3.25f));
  }

  @Test
  void textOverrideMaxLength() {
    var c = DialogConstraints.from("text[64]", defaults);
    assertEquals(64, c.maxLength());
  }

  @Test
  void textOverrideMaxLengthAndLines() {
    var c = DialogConstraints.from("text[64,3]", defaults);
    assertEquals(64, c.maxLength());
    assertTrue(c.multiline());
    assertEquals(3, c.multilineMaxLines());
    assertEquals(200, c.width());
  }

  @Test
  void textOverrideMaxLengthLinesAndWidth() {
    var c = DialogConstraints.from("text[64,3,150]", defaults);
    assertEquals(64, c.maxLength());
    assertTrue(c.multiline());
    assertEquals(3, c.multilineMaxLines());
    assertEquals(150, c.width());
  }

  @Test
  void textOverrideKeyValues() {
    var c = DialogConstraints.from("text[max_length=128,max_lines=5,width=300]", defaults);
    assertEquals(128, c.maxLength());
    assertTrue(c.multiline());
    assertEquals(5, c.multilineMaxLines());
    assertEquals(300, c.width());
  }

  @Test
  void textOverrideMaxLengthClamped() {
    var c = DialogConstraints.from("text[99999]", defaults);
    assertEquals(8192, c.maxLength()); // clamped to upper bound
  }

  @Test
  void textWidthIsCappedAtPaperLimit() {
    assertEquals(1024, DialogConstraints.from("text[width=2000]", defaults).width());
    assertEquals(1024, DialogConstraints.from("text[64,1,1500]", defaults).width());
    assertEquals(1, DialogConstraints.from("text[width=0]", defaults).width());
    var cfg =
        new DialogConfig(
            "T",
            new DialogConfig.ConfirmButton("OK", ""),
            new DialogConfig.CancelButton("Cancel", ""),
            new DialogConfig.TextDefaults(32, false, 1, 1500),
            DialogConfig.ChoiceDefaults.DEFAULTS,
            DialogConfig.NumberDefaults.DEFAULTS,
            DialogConfig.TabDefaults.DEFAULTS);
    // The configured default reaches plain <d:Name> rows and the tab-completion fallback input.
    assertEquals(1024, DialogConstraints.from(null, cfg).width());
    assertEquals(1024, DialogConstraints.from("text", cfg).width());
  }

  @Test
  void unknownKindFallsBackToText() {
    var c = DialogConstraints.from("bogus", defaults);
    assertEquals(DialogInputKind.TEXT, c.kind());
  }

  // ============================== Tab-completion prompt ==============================

  @Test
  void tabNoBracketUsesConfigDefault() {
    var c = DialogConstraints.from("tab", defaults);
    assertEquals(DialogInputKind.TAB, c.kind());
    assertEquals(defaults.tab().maxButtons(), c.maxButtons());
  }

  @Test
  void tabExplicitMaxOverridesConfig() {
    var c = DialogConstraints.from("tab[7]", defaults);
    assertEquals(DialogInputKind.TAB, c.kind());
    assertEquals(7, c.maxButtons());
  }

  @Test
  void tabZeroClampsToOne() {
    var c = DialogConstraints.from("tab[0]", defaults);
    assertEquals(1, c.maxButtons());
  }

  @Test
  void tabNegativeClampsToOne() {
    var c = DialogConstraints.from("tab[-5]", defaults);
    assertEquals(1, c.maxButtons());
  }

  @Test
  void tabMalformedBracketFallsBackToConfigDefault() {
    var c = DialogConstraints.from("tab[abc]", defaults);
    assertEquals(DialogInputKind.TAB, c.kind());
    assertEquals(defaults.tab().maxButtons(), c.maxButtons());
  }

  @Test
  void tabCaseInsensitive() {
    assertEquals(DialogInputKind.TAB, DialogInputKind.parse("Tab"));
    assertEquals(DialogInputKind.TAB, DialogInputKind.parse("TAB"));
    assertEquals(7, DialogConstraints.from("TAB[7]", defaults).maxButtons());
  }

  @Test
  void tabCustomConfigDefaultIsRespected() {
    // Override the config default; verify it flows through.
    var cfg =
        new DialogConfig(
            "T",
            new DialogConfig.ConfirmButton("OK", ""),
            new DialogConfig.CancelButton("Cancel", ""),
            DialogConfig.TextDefaults.DEFAULTS,
            DialogConfig.ChoiceDefaults.DEFAULTS,
            DialogConfig.NumberDefaults.DEFAULTS,
            new DialogConfig.TabDefaults(20));
    var c = DialogConstraints.from("tab", cfg);
    assertEquals(20, c.maxButtons());
    // And the per-tag override still wins.
    assertEquals(3, DialogConstraints.from("tab[3]", cfg).maxButtons());
  }

  // ============================== Body prompt (width) ==============================

  @Test
  void bodyNoBracketDefaultsToZeroWidth() {
    var c = DialogConstraints.from("body", defaults);
    assertEquals(DialogInputKind.BODY, c.kind());
    assertEquals(0, c.width());
    assertEquals("", c.rawFilter());
  }

  @Test
  void bodyTextBracketNoWidthDefaultsToZeroWidth() {
    var c = DialogConstraints.from("body[text]", defaults);
    assertEquals(DialogInputKind.BODY, c.kind());
    assertEquals(0, c.width());
    assertEquals("text", c.rawFilter());
  }

  @Test
  void bodyItemBracketNoWidthDefaultsToZeroWidth() {
    var c = DialogConstraints.from("body[item]", defaults);
    assertEquals(DialogInputKind.BODY, c.kind());
    assertEquals(0, c.width());
    assertEquals("item", c.rawFilter());
  }

  @Test
  void bodyTextPositionalWidth() {
    var c = DialogConstraints.from("body[text, 250]", defaults);
    assertEquals(DialogInputKind.BODY, c.kind());
    assertEquals("text", c.rawFilter());
    assertEquals(250, c.width());
  }

  @Test
  void bodyTextKeyValueWidth() {
    var c = DialogConstraints.from("body[text, width=300]", defaults);
    assertEquals(DialogInputKind.BODY, c.kind());
    assertEquals("text", c.rawFilter());
    assertEquals(300, c.width());
  }

  @Test
  void bodySoleNamedWidth() {
    var c = DialogConstraints.from("body[width=300]", defaults);
    assertEquals(DialogInputKind.BODY, c.kind());
    assertEquals("", c.rawFilter());
    assertEquals(300, c.width());
  }

  @Test
  void bodySoleNumericWidth() {
    var c = DialogConstraints.from("body[300]", defaults);
    assertEquals(DialogInputKind.BODY, c.kind());
    assertEquals("", c.rawFilter());
    assertEquals(300, c.width());
  }

  @Test
  void bodyPlainWithNamedWidth() {
    var c = DialogConstraints.from("body[plain, width=300]", defaults);
    assertEquals(DialogInputKind.BODY, c.kind());
    assertEquals("plain", c.rawFilter());
    assertEquals(300, c.width());
  }

  @Test
  void bodyWidthClampedToUpperBound() {
    var c = DialogConstraints.from("body[text, 9999]", defaults);
    assertEquals(1024, c.width());
  }

  @Test
  void bodyWidthClampedToLowerBound() {
    var c = DialogConstraints.from("body[text, 0]", defaults);
    assertEquals(1, c.width());
  }

  @Test
  void bodyItemWithWidthIgnoredDownstream() {
    // Width is parsed but the item rendering path ignores it.
    var c = DialogConstraints.from("body[item, 250]", defaults);
    assertEquals(DialogInputKind.BODY, c.kind());
    assertEquals("item", c.rawFilter());
    assertEquals(250, c.width());
    org.junit.jupiter.api.Assertions.assertNull(c.bodyItemModel());
  }

  @Test
  void bodyItemParsesOptionalItemModelInAnyOrderAndWarnsOnUnknownOptions() {
    var withType = DialogConstraints.from("body[item, item_model=mypack:ui/badge]", defaults);
    assertEquals(DialogInputKind.BODY, withType.kind());
    assertEquals("item", withType.rawFilter());
    assertEquals("mypack:ui/badge", withType.bodyItemModel());
    assertTrue(withType.warnings().isEmpty());

    var withWidthAndModel =
        DialogConstraints.from("body[item, width=250, item_model=mypack:ui/icon]", defaults);
    assertEquals("item", withWidthAndModel.rawFilter());
    assertEquals(250, withWidthAndModel.width());
    assertEquals("mypack:ui/icon", withWidthAndModel.bodyItemModel());
    assertTrue(withWidthAndModel.warnings().isEmpty());

    // Order-independent: item_model first followed by width still infers item body type.
    var modelFirstWithWidth =
        DialogConstraints.from("body[item_model=mypack:ui/badge, width=200]", defaults);
    assertEquals("item", modelFirstWithWidth.rawFilter());
    assertEquals(200, modelFirstWithWidth.width());
    assertEquals("mypack:ui/badge", modelFirstWithWidth.bodyItemModel());
    assertTrue(modelFirstWithWidth.warnings().isEmpty());

    // Whitespace around '=' is tolerated.
    var spacedEq = DialogConstraints.from("body[item_model = diamond_sword]", defaults);
    assertEquals("item", spacedEq.rawFilter());
    assertEquals("diamond_sword", spacedEq.bodyItemModel());
    assertTrue(spacedEq.warnings().isEmpty());

    // Cleared value in body[item_model=] keeps item body type with no override and warns.
    var clearedModel = DialogConstraints.from("body[item_model=]", defaults);
    assertEquals("item", clearedModel.rawFilter());
    org.junit.jupiter.api.Assertions.assertNull(clearedModel.bodyItemModel());
    assertFalse(clearedModel.warnings().isEmpty());

    var clearedWithWidth = DialogConstraints.from("body[item_model=, width=200]", defaults);
    assertEquals("item", clearedWithWidth.rawFilter());
    assertEquals(200, clearedWithWidth.width());
    org.junit.jupiter.api.Assertions.assertNull(clearedWithWidth.bodyItemModel());
    assertFalse(clearedWithWidth.warnings().isEmpty());

    // Misspelled keys and plain+item_model emit warnings instead of failing silently.
    var hyphenated = DialogConstraints.from("body[item, item-model=mypack:ui/badge]", defaults);
    assertEquals("item", hyphenated.rawFilter());
    org.junit.jupiter.api.Assertions.assertNull(hyphenated.bodyItemModel());
    assertFalse(hyphenated.warnings().isEmpty());

    var upperKey = DialogConstraints.from("body[item, ITEM_MODEL=mypack:ui/badge]", defaults);
    org.junit.jupiter.api.Assertions.assertNull(upperKey.bodyItemModel());
    assertFalse(upperKey.warnings().isEmpty());

    var plainWithModel =
        DialogConstraints.from("body[plain, item_model=mypack:ui/badge]", defaults);
    assertEquals("plain", plainWithModel.rawFilter());
    org.junit.jupiter.api.Assertions.assertNull(plainWithModel.bodyItemModel());
    assertFalse(plainWithModel.warnings().isEmpty());
  }

  @Test
  void fallbackInputKeyDoesNotCollideWithDefaultKey() {
    assertEquals("answer", DialogInputBuilder.DEFAULT_INPUT_KEY);
    assertEquals("tab_fallback_answer", DialogInputBuilder.FALLBACK_INPUT_KEY);
    org.junit.jupiter.api.Assertions.assertNotEquals(
        DialogInputBuilder.DEFAULT_INPUT_KEY, DialogInputBuilder.FALLBACK_INPUT_KEY);
  }
}

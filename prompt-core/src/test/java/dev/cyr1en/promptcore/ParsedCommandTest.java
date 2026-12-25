package dev.cyr1en.promptcore;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptcore.parser.CommandLineParser;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Direct unit coverage for {@link ParsedCommand#buildPartialCommand}.
 *
 * <p>{@code buildPartialCommand} is the bridge from session answers to Brigadier input. The {@code
 * d:tab} dialog relies on it to reconstruct a parseable command so the NMS dispatcher can produce
 * completions. The other tests ({@code CommandLineParserTest}, {@code PromptSessionTest}) exercise
 * the method only indirectly.
 */
class ParsedCommandTest {

  private final CommandLineParser parser = new CommandLineParser();

  @Test
  void legacyConstructorStopsAtFirstUnansweredPrompt() {
    var parsed = parser.parse("/give <a:Player> diamond");
    var legacy =
        new ParsedCommand(
            parsed.templateCommand(),
            parsed.promptTags(),
            parsed.postCmds(),
            parsed.parserConfig());
    assertEquals("/give ", ParsedCommand.buildPartialCommand(legacy, List.of()));
  }

  @Test
  void legacyConstructorRejectsEscapedLookalikeInUnescapedTemplate() {
    var parsed = parser.parse("/say \\<a:Value\\> <a:Value>");
    assertEquals(
        "/say <a:Value> chosen ", ParsedCommand.buildPartialCommand(parsed, List.of("chosen")));
    var legacy =
        new ParsedCommand(
            parsed.templateCommand(),
            parsed.promptTags(),
            parsed.postCmds(),
            parsed.parserConfig());
    assertThrows(
        IllegalArgumentException.class,
        () -> ParsedCommand.buildPartialCommand(legacy, List.of("chosen")));
  }

  @Test
  void legacyConstructorSkipsEscapedLookalikeInRawTemplate() {
    var raw = "/say \\<a:Value> <a:Value>";
    var parsed = parser.parse(raw);
    var legacy =
        new ParsedCommand(raw, parsed.promptTags(), parsed.postCmds(), parsed.parserConfig());
    assertEquals(
        ParsedCommand.buildPartialCommand(parsed, List.of("chosen")),
        ParsedCommand.buildPartialCommand(legacy, List.of("chosen")));
    assertEquals(
        "/say <a:Value> chosen ", ParsedCommand.buildPartialCommand(legacy, List.of("chosen")));
  }

  @Test
  void emptyCommandAndNoAnswers() {
    var parsed = parser.parse("");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of());
    assertEquals(" ", partial);
  }

  @Test
  void noPromptsCommandReturnedWithTrailingSpace() {
    var parsed = parser.parse("/kick Steve");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of());
    assertEquals("/kick Steve ", partial);
  }

  @Test
  void singleTagReplacedByAnswer() {
    var parsed = parser.parse("/ban <a:Why?>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("spamming"));
    assertEquals("/ban spamming ", partial);
  }

  @Test
  void multipleTagsReplacedByAnswers() {
    var parsed = parser.parse("/give <a:Player> <a:Amount>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("Steve", "64"));
    assertEquals("/give Steve 64 ", partial);
  }

  @Test
  void fewerAnswersRemovesUnansweredTags() {
    // First tag answered, second tag discarded from partial command.
    var parsed = parser.parse("/give <a:Player> <a:Amount>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("Steve"));
    assertEquals("/give Steve ", partial);
    assertFalse(partial.contains("<"));
    assertFalse(partial.contains(">"));
  }

  @Test
  void moreAnswersThanTagsKeepsAllReplacements() {
    // Extra answers are ignored.
    var parsed = parser.parse("/give <a:Player> <a:Amount>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("Steve", "64", "extra"));
    assertEquals("/give Steve 64 ", partial);
    assertFalse(partial.contains("extra"));
  }

  @Test
  void compoundTagReplacedSubtagBySubtag() {
    // Compound tag answers slot into corresponding spaces.
    var parsed = parser.parse("/set <d:choice[set,add]:Op && d:num[0,24]:Value>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("set", "5"));
    assertEquals("/set set 5 ", partial);
  }

  @Test
  void compoundTagWithPartialAnswers() {
    var parsed = parser.parse("/set <d:choice[set,add]:Op && d:num[0,24]:Value>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("set"));
    assertEquals("/set set ", partial);
  }

  @Test
  void postCommandMetaIsStripped() {
    var parsed = parser.parse("/ban <a:Why?> <!log to console>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("spamming"));
    assertEquals("/ban spamming ", partial);
    assertFalse(partial.contains("<!"));
    assertFalse(partial.contains("log to console"));
  }

  @Test
  void cancelPcmStripped() {
    var parsed = parser.parse("/ban <a:Why?> <!!notify mods>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("spamming"));
    assertEquals("/ban spamming ", partial);
  }

  @Test
  void pcmAndAnswerLeaveTrailingSpace() {
    // PCM adjacent to trailing space does not affect trailing space.
    var parsed = parser.parse("/ban <a:Why?><!log>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("spamming"));
    assertEquals("/ban spamming ", partial);
  }

  @Test
  void emptyAnswerProducesEmptySlot() {
    // Empty answers leave the surrounding template spaces intact.
    var parsed = parser.parse("/give <a:Player> <a:Amount>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("", "64"));
    assertEquals("/give  64 ", partial);
  }

  @Test
  void sanitizationIsNotApplied() {
    // Partial command builder preserves color codes.
    var parsed = parser.parse("/say <a:Msg>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("&#aa00ffhello"));
    assertEquals("/say &#aa00ffhello ", partial);
  }

  @Test
  void firstUnansweredSingleTagTruncatesTokensAfter() {
    // Discard tokens after unanswered tag to position cursor for completion.
    var parsed = parser.parse("gamemode <d:tab:select> CyR1en");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of());
    assertEquals("gamemode ", partial);
    assertFalse(partial.contains("CyR1en"));
  }

  @Test
  void firstUnansweredSingleTagTruncatesAfterPriorAnswer() {
    // Discard trailing tokens after first unanswered tag.
    var parsed = parser.parse("gamemode <a:Mode> <a:Target> extra");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("survival"));
    assertEquals("gamemode survival ", partial);
    assertFalse(partial.contains("extra"));
  }

  @Test
  void firstUnansweredSingleTagTruncatesAtPositionBeforeReplacement() {
    // Truncation uses modified command with replacements.
    var parsed = parser.parse("/give <a:Player> <a:Amount>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("Steve"));
    assertEquals("/give Steve ", partial);
  }

  @Test
  void nullTemplateReturnsEmpty() {
    // Ensure command without tags remains unmodified.
    var parsed = parser.parse("/no_prompts no_tags_here");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of());
    assertEquals("/no_prompts no_tags_here ", partial);
    assertTrue(partial.length() > 0);
  }

  @Test
  void duplicateRawTagsUseDistinctAnswers() {
    var parsed = parser.parse("/say <a:value> <a:value>");

    assertEquals(
        "/say first second ",
        ParsedCommand.buildPartialCommand(parsed, List.of("first", "second")));
  }

  @Test
  void answerTextIsNotSearchedForAnotherPrompt() {
    var parsed = parser.parse("/say <a:first> <a:second>");

    assertEquals(
        "/say <a:second> literal ",
        ParsedCommand.buildPartialCommand(parsed, List.of("<a:second>", "literal")));
  }

  @Test
  void parsedModelRetainsRawTemplateAndExactSpans() {
    var parsed = parser.parse("/say <a:Why? \\>> <!log>");

    assertEquals("/say <a:Why? \\>> <!log>", parsed.rawTemplateCommand());
    assertEquals(2, parsed.templateSpans().size());
    assertEquals("<a:Why? \\>>", parsed.templateSpans().get(0).rawText());
    assertEquals("<!log>", parsed.templateSpans().get(1).rawText());
  }

  @Test
  void postCommandArraysAreDefensivelyCopiedAndComparedByContent() {
    var source = new int[] {1, 2};
    var first = new PostCommandMeta("log", source, 0, false, DispatchTarget.PASSTHROUGH, false);
    source[0] = 99;
    var returned = first.answerIndices();
    returned[1] = 99;

    var second =
        new PostCommandMeta("log", new int[] {1, 2}, 0, false, DispatchTarget.PASSTHROUGH, false);
    assertArrayEquals(new int[] {1, 2}, first.answerIndices());
    assertEquals(first, second);
    assertEquals(first.hashCode(), second.hashCode());
  }

  // ====================================================================
  // Arity-aware assembly (Issue #78 / #92)
  // ====================================================================

  @Test
  void zeroCountDropsTagWithoutConsumingAnswer() {
    var parsed = parser.parse("/cmd <@p><a:next>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("c"), List.of(0, 1));
    assertEquals("/cmd c ", partial);
  }

  @Test
  void zeroCountAllowsFollowingPromptToConsumeFirstAnswer() {
    // The preset consumed zero answers, so the flat list index 0 belongs to
    // the next prompt — the preset must not shift it.
    var parsed = parser.parse("/cmd <@p><a:next>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("only"), List.of(0, 1));
    assertEquals("/cmd only ", partial);
  }

  @Test
  void multiCountJoinsAnswersUsingCompoundBehavior() {
    var parsed = parser.parse("/cmd <@p> <a:next>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("a", "b", "c"), List.of(2, 1));
    assertEquals("/cmd a b c ", partial);
  }

  @Test
  void multiCountPreservesEmptyValuesWhenJoining() {
    var parsed = parser.parse("/cmd <@p> <a:next>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("a", "", "c"), List.of(2, 1));
    assertEquals("/cmd a  c ", partial);
  }

  @Test
  void arityAwareAssemblyStopsAtFirstPromptWithoutCount() {
    var parsed = parser.parse("/cmd <@p> <a:next> tail");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of(), List.of(0));
    assertEquals("/cmd ", partial);
    assertFalse(partial.contains("tail"));
  }

  @Test
  void arityAwareAssemblyTruncatesTrailingTokensAtUnansweredPrompt() {
    var parsed = parser.parse("/cmd <@p><a:next> tail");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("x"), List.of(0, 1));
    // The preset is dropped, the next prompt answered, and the rest retained.
    assertEquals("/cmd x tail ", partial);
  }

  @Test
  void partialCommandLeavesTextGluedToTheUnansweredPromptAsTheLastToken() {
    // The prompt completes the argument that "minecraft:" begins, not the next one.
    var glued = parser.parse("give @p minecraft:<d:tab> 1");
    assertEquals(
        "give @p minecraft:", ParsedCommand.buildPartialCommand(glued, List.of(), List.of()));
    var separate = parser.parse("give @p <d:tab> 1");
    assertEquals("give @p ", ParsedCommand.buildPartialCommand(separate, List.of(), List.of()));
    var afterAnswer = parser.parse("give <a:Who> minecraft:<d:tab>");
    assertEquals(
        "give Steve minecraft:",
        ParsedCommand.buildPartialCommand(afterAnswer, List.of("Steve"), List.of(1)));
  }

  @Test
  void arityAwareAssemblyRejectsNegativeCount() {
    var parsed = parser.parse("/cmd <@p>");
    assertThrows(
        IllegalArgumentException.class,
        () -> ParsedCommand.buildPartialCommand(parsed, List.of(), List.of(-1)));
  }

  @Test
  void arityAwareAssemblyRejectsAnswerOverrun() {
    var parsed = parser.parse("/cmd <@p>");
    assertThrows(
        IllegalArgumentException.class,
        () -> ParsedCommand.buildPartialCommand(parsed, List.of("a"), List.of(2)));
  }

  @Test
  void twoArgumentOverloadStillInfersCompoundArity() {
    // Legacy inference: compound tags consume one answer per sub-tag.
    var parsed = parser.parse("/set <d:choice[set,add]:Op && d:num[0,24]:Value>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("set", "5"));
    assertEquals("/set set 5 ", partial);
  }

  // ====================================================================
  // Verbatim answer insertion
  // ====================================================================

  @Test
  void answerWithSpacesIsInsertedVerbatim() {
    var parsed = parser.parse("/kick <a:Reason>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("griefing and spamming"));
    assertEquals("/kick griefing and spamming ", partial);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void answerQuotesBackslashesAndInteriorWhitespaceRemainVerbatim(boolean legacy) {
    var parsed = parseForAssembly("/say <a:Text>", legacy);
    var answer = "he  said \"hello\" in C:\\test\\dir";
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of(answer));
    assertEquals("/say he  said \"hello\" in C:\\test\\dir ", partial);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void explicitTemplateQuotesAndLiteralAffixesArePreserved(boolean legacy) {
    var parsed = parseForAssembly("/cmd \"<a:Text>\" prefix-<a:Number>-suffix", legacy);
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("hello world", "64"));
    assertEquals("/cmd \"hello world\" prefix-64-suffix ", partial);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void answerMarkupIsNotReparsedOrExpanded(boolean legacy) {
    var parsed = parseForAssembly("/say <a:first> <a:second>", legacy);
    var answer = "<a:second> <!log {0}> %player_name%; /stop";
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of(answer, "literal"));
    assertEquals("/say <a:second> <!log {0}> %player_name%; /stop literal ", partial);
    assertTrue(parsed.postCmds().isEmpty());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void nullAndEmptyCompoundAnswersPreserveJoinSpacing(boolean legacy) {
    var parsed = parseForAssembly("/cmd <@p> <a:next>", legacy);
    var answers = java.util.Arrays.asList("a", null, "", "c");
    var partial = ParsedCommand.buildPartialCommand(parsed, answers, List.of(3, 1));
    assertEquals("/cmd a   c ", partial);
  }

  @Test
  void answerWithClosingBraceAndCommandLikeTextIsInsertedVerbatim() {
    var parsed = parser.parse("/say <a:Msg>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("} ; /stop"));
    assertEquals("/say } ; /stop ", partial);
  }

  @Test
  void templateUnescapingDoesNotAffectInsertedAnswers() {
    var parsed = parser.parse("/say \\<admin\\> <a:Msg>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("\\<not_unescaped\\>"));
    assertEquals("/say <admin> \\<not_unescaped\\> ", partial);
  }

  @Test
  void parsedCommandConstructorRejectsMoreThan16Tags() {
    var tags = new java.util.ArrayList<PromptTag>();
    for (int i = 0; i < 17; i++) {
      tags.add(new PromptTag("<a:t" + i + ">", "a", null, "t" + i));
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> new ParsedCommand("/cmd", tags, List.of(), ParserConfig.ANGLE_BRACKETS));
  }

  @Test
  void parsedCommandConstructorRejectsMoreThan16Gates() {
    var gates = new java.util.ArrayList<dev.cyr1en.promptcore.plan.PreDispatchGateSpec>();
    for (int i = 0; i < 17; i++) {
      gates.add(new dev.cyr1en.promptcore.plan.PreDispatchGateSpec.Approval("gate_" + i));
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> new ParsedCommand("/cmd", List.of(), List.of(), gates, ParserConfig.ANGLE_BRACKETS));
  }

  @Test
  void preDispatchGateSpansAreStrippedInBuildPartialCommand() {
    var parsed = parser.parse("/give <a:Player> diamond 1 <!gate:@admin_approval>");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("Steve"));
    assertEquals("/give Steve diamond 1 ", partial);
    assertFalse(partial.contains("<!gate"));
    assertFalse(partial.contains("admin_approval"));
  }

  @Test
  void buildPartialCommand_customSyntaxBraces() {
    var customParser = new CommandLineParser(new ParserConfig("{", "}", "\\"));
    var parsed = customParser.parse("/ban {a:Why?} {! log to console}");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("spamming"));
    assertEquals("/ban spamming ", partial);
  }

  @Test
  void buildPartialCommand_customMultiCharDelimitersAndEscapes() {
    var customParser = new CommandLineParser(new ParserConfig("{{", "}}", "%%"));
    var parsed = customParser.parse("/give %%{{literal%%}} {{a:Player}} {{a:Amount}}");
    var partial = ParsedCommand.buildPartialCommand(parsed, List.of("Steve", "64"));
    assertEquals("/give {{literal}} Steve 64 ", partial);
  }

  private ParsedCommand parseForAssembly(String template, boolean legacy) {
    var parsed = parser.parse(template);
    return legacy
        ? new ParsedCommand(
            parsed.templateCommand(), parsed.promptTags(), parsed.postCmds(), parsed.parserConfig())
        : parsed;
  }
}

package dev.cyr1en.promptcore.parser;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.BuiltInPromptType;
import dev.cyr1en.promptcore.ConfirmationGrammar;
import dev.cyr1en.promptcore.ItemGrammar;
import dev.cyr1en.promptcore.ParserConfig;
import dev.cyr1en.promptcore.PromptTag;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A key that the parser's key resolver maps to a built-in prompt type (a {@code screen-mappings}
 * alias) must parse exactly like the built-in key, apart from the key as written.
 */
class KeyAliasParserTest {

  private static final Map<String, BuiltInPromptType> ALIASES =
      Map.of(
          "alias_chat", BuiltInPromptType.CHAT,
          "alias_anvil", BuiltInPromptType.ANVIL,
          "alias_sign", BuiltInPromptType.SIGN,
          "alias_player", BuiltInPromptType.PLAYER,
          "alias_dialog", BuiltInPromptType.DIALOG,
          "alias_confirm", BuiltInPromptType.CONFIRMATION,
          "alias_item", BuiltInPromptType.ITEM,
          // Built-in keys cannot be redirected.
          "a", BuiltInPromptType.ITEM);

  private final CommandLineParser parser =
      new CommandLineParser(
          ParserConfig.ANGLE_BRACKETS, null, key -> Optional.ofNullable(ALIASES.get(key)));

  private final CommandLineParser plainParser = new CommandLineParser();

  /** Pairs of a command with a built-in key and the same command written with an alias. */
  static Stream<Arguments> equivalentCommands() {
    return Stream.of(
        // CHAT has no key of its own, so its tags are written without one.
        pair(
            "/x <Age? -breakIf:{0} == \"skip\" -allowargs -ds -timeout:30 -iv:num -int -glow>",
            "/x <alias_chat:Age? -breakIf:{0} == \"skip\" -allowargs -ds -timeout:30 -iv:num -int"
                + " -glow>"),
        pair(
            "/x <:num:Age? -str -t:Hello|Sub|20>", "/x <alias_chat:num:Age? -str -t:Hello|Sub|20>"),
        pair(
            "/x <a:Name? -breakIf:{0} equals \"none\" -allowargs -timeout:10 -t -rarity:epic>",
            "/x <alias_anvil:Name? -breakIf:{0} equals \"none\" -allowargs -timeout:10 -t"
                + " -rarity:epic>"),
        pair(
            "/x <anvil:Name? -breakIf:{0} equals \"none\">",
            "/x <ALIAS_ANVIL:Name? -breakIf:{0} equals \"none\">"),
        pair(
            "/x <s:Line? -ds -iv:word -allowargs>",
            "/x <alias_sign:Line? -ds -iv:word -allowargs>"),
        pair(
            "/x <p:Who? -breakIf:{0} == \"Steve\" -allowargs>",
            "/x <alias_player:Who? -breakIf:{0} == \"Steve\" -allowargs>"),
        pair("/x <p:lpgsenior-mod;s:Who?>", "/x <alias_player:lpgsenior-mod;s:Who?>"),
        pair(
            "/x <d:num[0,10]:Amount? -int -breakIf:{0} == 5 -allowargs>",
            "/x <alias_dialog:num[0,10]:Amount? -int -breakIf:{0} == 5 -allowargs>"),
        // Compound dialogs, with every row and with only the first row aliased.
        pair(
            "/x <d:text:Name && d:num[0,5]:Age -breakIf:{0} == \"x\" -timeout:20 -allowargs>",
            "/x <alias_dialog:text:Name && alias_dialog:num[0,5]:Age -breakIf:{0} == \"x\""
                + " -timeout:20 -allowargs>"),
        pair(
            "/x <d:text:Name && d:bool:Sure? -ds>",
            "/x <alias_dialog:text:Name && d:bool:Sure? -ds>"),
        // Confirmation: pipes bound the flags and the grammar flags stay in the grammar source.
        pair(
            "/pvp <c:Enable PvP? | Yes | No -value -mode:gui -sound:ui.button.click -timeout:15>",
            "/pvp <alias_confirm:Enable PvP? | Yes | No -value -mode:gui -sound:ui.button.click"
                + " -timeout:15>"),
        pair(
            "/x <c:Proceed? | Yes -ds | No -breakIf:{0} == \"true\">",
            "/x <alias_confirm:Proceed? | Yes -ds | No -breakIf:{0} == \"true\">"),
        pair("/x <c:Wait: really?>", "/x <alias_confirm:Wait: really?>"),
        // Item: the grammar flags stay in the grammar source instead of becoming custom flags.
        pair(
            "/give Steve <i:Choose a block -source:catalog -cat:blocks -allowargs> 1",
            "/give Steve <alias_item:Choose a block -source:catalog -cat:blocks -allowargs> 1"),
        pair(
            "/x <i:Pick: one -breakIf:{0} == \"stone\">",
            "/x <alias_item:Pick: one -breakIf:{0} == \"stone\">"));
  }

  /** Pairs whose built-in form is rejected; the alias form must be rejected the same way. */
  static Stream<Arguments> equivalentErrors() {
    return Stream.of(
        pair("/x <a:Name? -breakIf:>", "/x <alias_anvil:Name? -breakIf:>"),
        pair("/x <a:Name? -breakIf>", "/x <alias_anvil:Name? -breakIf>"),
        pair(
            "/x <a:Name? -breakIf:{0} == 1 -breakIf:{0} == 2>",
            "/x <alias_anvil:Name? -breakIf:{0} == 1 -breakIf:{0} == 2>"),
        pair("/x <s:Line? -timeout:0>", "/x <alias_sign:Line? -timeout:0>"),
        pair("/x <c:Proceed? -mode:bogus>", "/x <alias_confirm:Proceed? -mode:bogus>"),
        pair("/x <c:Proceed? | A | B | C>", "/x <alias_confirm:Proceed? | A | B | C>"),
        pair("/x <c:Proceed? -value:yes>", "/x <alias_confirm:Proceed? -value:yes>"),
        pair("/x <i:Choose -source:bogus>", "/x <alias_item:Choose -source:bogus>"),
        // Unclosed confirmation and item tags are rejected rather than read as text.
        pair("/x <c:Proceed? | Yes", "/x <alias_confirm:Proceed? | Yes"),
        pair("/x <i:Choose a block", "/x <alias_item:Choose a block"),
        // Compound rules.
        pair("/x <a:Name && d:Age>", "/x <alias_anvil:Name && d:Age>"),
        pair("/x <Name && d:Age>", "/x <alias_chat:Name && d:Age>"),
        pair("/x <c:Sure? && d:Age>", "/x <alias_confirm:Sure? && d:Age>"),
        pair("/x <d:Name && c:Sure?>", "/x <d:Name && alias_confirm:Sure?>"),
        pair("/x <d:Name && i:Pick>", "/x <d:Name && alias_item:Pick>"),
        pair("/x <d:tab:Name && d:Age>", "/x <alias_dialog:tab:Name && d:Age>"));
  }

  private static Arguments pair(String builtIn, String alias) {
    return Arguments.of(builtIn, alias);
  }

  @ParameterizedTest
  @MethodSource("equivalentCommands")
  void aliasParsesLikeBuiltInKey(String builtInCommand, String aliasCommand) {
    var expected = plainParser.parse(builtInCommand);
    var actual = parser.parse(aliasCommand);

    assertEquals(expected.promptTags().size(), actual.promptTags().size());
    for (int i = 0; i < expected.promptTags().size(); i++) {
      var expectedTag = expected.promptTags().get(i);
      var actualTag = actual.promptTags().get(i);
      assertEquals(expectedTag, asWrittenWith(actualTag, expectedTag));
      assertTrue(actualTag.key().startsWith("alias_"), "key stays the alias: " + actualTag.key());
    }
    assertEquals(expected.postCmds(), actual.postCmds());
    assertTrue(parser.hasTagForm(aliasCommand));
  }

  @ParameterizedTest
  @MethodSource("equivalentErrors")
  void aliasIsRejectedLikeBuiltInKey(String builtInCommand, String aliasCommand) {
    var expected =
        assertThrows(IllegalArgumentException.class, () -> plainParser.parse(builtInCommand));
    var actual = assertThrows(IllegalArgumentException.class, () -> parser.parse(aliasCommand));
    assertEquals(expected.getMessage(), withBuiltInKeys(actual.getMessage()));
  }

  @Test
  void confirmationAliasKeepsGrammarFlagsForTheMapper() {
    var tag = parser.parse("/pvp <alias_confirm:Enable PvP? -value -mode:gui>").promptTags().get(0);
    assertEquals("alias_confirm", tag.key());
    assertEquals(Map.of(), tag.flags());
    var syntax = ConfirmationGrammar.parse(tag.grammarSource());
    assertTrue(syntax.valueMode());
  }

  @Test
  void itemAliasKeepsGrammarFlagsForTheMapper() {
    var tag =
        parser.parse("/x <alias_item:Choose -source:catalog -cat:blocks>").promptTags().get(0);
    assertEquals(Map.of(), tag.flags());
    var syntax = ItemGrammar.parse(tag.grammarSource());
    assertEquals("blocks", syntax.category());
  }

  @Test
  void unmappedCustomKeyKeepsCustomFlags() {
    var tag = parser.parse("/x <glowy:Name? -glow -rarity:epic -breakIf:x>").promptTags().get(0);
    assertEquals("glowy", tag.key());
    assertEquals(Map.of("glow", "true", "rarity", "epic", "breakif", "x"), tag.flags());
    assertNull(tag.breakIf());
  }

  @Test
  void resolverReturningNullMeansCustomKey() {
    var nullParser = new CommandLineParser(ParserConfig.ANGLE_BRACKETS, null, key -> null);
    var tag = nullParser.parse("/x <approve:Sure? -value>").promptTags().get(0);
    assertEquals(Map.of("value", "true"), tag.flags());
    assertEquals(Optional.empty(), nullParser.resolvePromptType("approve"));
  }

  @Test
  void builtInKeysCannotBeRedirected() {
    var tag = parser.parse("/x <a:Choose -source:bogus>").promptTags().get(0);
    assertEquals("a", tag.key());
    assertEquals("Choose -source:bogus", tag.displayText());
    assertEquals(Optional.of(BuiltInPromptType.ANVIL), parser.resolvePromptType("a"));
  }

  @Test
  void resolvePromptTypeNormalisesTheKey() {
    assertEquals(
        Optional.of(BuiltInPromptType.CONFIRMATION), parser.resolvePromptType(" Alias_Confirm "));
    assertEquals(Optional.of(BuiltInPromptType.CHAT), parser.resolvePromptType(""));
    assertEquals(Optional.of(BuiltInPromptType.DIALOG), parser.resolvePromptType("d"));
    assertEquals(Optional.empty(), parser.resolvePromptType("glowy"));
    assertEquals(Optional.empty(), parser.resolvePromptType(null));
    assertEquals(Optional.empty(), plainParser.resolvePromptType("alias_confirm"));
  }

  @Test
  void existingConstructorsKeepTreatingAliasesAsCustomKeys() {
    var tag = plainParser.parse("/pvp <alias_confirm:Enable PvP? -value>").promptTags().get(0);
    assertEquals(Map.of("value", "true"), tag.flags());
    assertEquals("Enable PvP?", tag.displayText());
    // An unclosed alias tag is still left as text by a parser without a resolver.
    assertTrue(plainParser.parse("/x <alias_confirm:Proceed? | Yes").promptTags().isEmpty());
  }

  @Test
  void unclosedPresetOrPostCommandIsNotAnAliasOpener() {
    var atParser =
        new CommandLineParser(
            ParserConfig.ANGLE_BRACKETS, null, key -> Optional.of(BuiltInPromptType.CONFIRMATION));
    assertTrue(atParser.parse("/x <@id:x").promptTags().isEmpty());
    assertTrue(atParser.parse("/x <!say:x").postCmds().isEmpty());
  }

  /**
   * {@code actual} with the raw tags and keys of {@code builtIn}, recursively for compound rows.
   */
  private static PromptTag asWrittenWith(PromptTag actual, PromptTag builtIn) {
    List<PromptTag> subTags = actual.subTags();
    if (subTags.size() == builtIn.subTags().size()) {
      subTags =
          java.util.stream.IntStream.range(0, subTags.size())
              .mapToObj(i -> asWrittenWith(actual.subTags().get(i), builtIn.subTags().get(i)))
              .toList();
    }
    return new PromptTag(
        builtIn.rawTag(),
        builtIn.key(),
        actual.filter(),
        actual.displayText(),
        actual.sanitize(),
        actual.validatorAlias(),
        actual.type(),
        subTags,
        actual.preset(),
        actual.title(),
        actual.timeout(),
        actual.flags(),
        actual.breakIf(),
        actual.grammarSource());
  }

  @Test
  void withKeyResolverSwapsOnlyTheResolver() {
    var copy = parser.withKeyResolver(key -> Optional.empty());

    assertTrue(parser.hasKeyResolver());
    assertTrue(copy.hasKeyResolver());
    assertFalse(plainParser.hasKeyResolver());
    assertSame(parser.getConfig(), copy.getConfig());
    assertSame(parser.getTagFilter(), copy.getTagFilter());

    // The copy no longer knows the alias; the original still does.
    assertEquals(
        Optional.of(BuiltInPromptType.CONFIRMATION), parser.resolvePromptType("alias_confirm"));
    assertEquals(Optional.empty(), copy.resolvePromptType("alias_confirm"));
    assertThrows(IllegalArgumentException.class, () -> parser.parse("/x <alias_confirm:Sure?"));
    assertTrue(copy.parse("/x <alias_confirm:Sure?").promptTags().isEmpty());

    // Built-in keys still resolve, and a copy given the aliases parses like the original.
    assertEquals(Optional.of(BuiltInPromptType.ANVIL), copy.resolvePromptType("a"));
    var aliased = plainParser.withKeyResolver(key -> Optional.ofNullable(ALIASES.get(key)));
    assertEquals(
        parser.parse("/x <alias_anvil:Name?>").promptTags(),
        aliased.parse("/x <alias_anvil:Name?>").promptTags());
  }

  /** Rewrites the aliases in an error message to the built-in keys used by the paired command. */
  private static String withBuiltInKeys(String message) {
    return message
        .replace("alias_chat:", "")
        .replace("alias_anvil", "a")
        .replace("alias_sign", "s")
        .replace("alias_player", "p")
        .replace("alias_dialog", "d")
        .replace("alias_confirm", "c")
        .replace("alias_item", "i");
  }
}

package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A tag whose key is a configured {@code screen-mappings} alias behaves like the same tag written
 * with the built-in key when the engine intercepts the command.
 */
class ScreenMappingAliasInterceptTest extends MockBukkitTest {

  private static final Map<String, ScreenType> ALIASES =
      Map.of(
          "ask", ScreenType.CHAT,
          "rename", ScreenType.ANVIL,
          "write", ScreenType.SIGN,
          "who", ScreenType.PLAYER,
          "form", ScreenType.DIALOG,
          "approve", ScreenType.CONFIRMATION,
          "pick", ScreenType.ITEM);

  private PromptEngine engine;

  @BeforeEach
  void setUpEngine() {
    var mappings = new HashMap<String, ScreenType>();
    mappings.put("", ScreenType.CHAT);
    for (var type : dev.cyr1en.promptcore.BuiltInPromptType.values()) {
      for (var key : type.aliases()) mappings.put(key, ScreenType.valueOf(type.name()));
    }
    mappings.putAll(ALIASES);
    when(promptConfig.getScreenMappings()).thenReturn(Map.copyOf(mappings));
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    when(i18n.get(eq("prompt.error.malformed_tag"), any(Player.class)))
        .thenReturn(Component.text("Malformed prompt tag."));
    engine = new PromptEngine(plugin, scheduler);
  }

  static Stream<Arguments> equivalentCommands() {
    return Stream.of(
        Arguments.of(
            "x <Age? -breakIf:{0} == \"skip\" -int -timeout:30>",
            "x <ask:Age? -breakIf:{0} == \"skip\" -int -timeout:30>"),
        Arguments.of(
            "x <a:Name? -breakIf:{0} equals \"none\" -t>",
            "x <rename:Name? -breakIf:{0} equals \"none\" -t>"),
        Arguments.of(
            "x <s:Line? -ds -breakIf:{0} == \"x\">", "x <write:Line? -ds -breakIf:{0} == \"x\">"),
        Arguments.of(
            "x <p:Who? -breakIf:{0} == \"Steve\">", "x <who:Who? -breakIf:{0} == \"Steve\">"),
        Arguments.of(
            "x <d:num[0,10]:Amount? -int -breakIf:{0} == 5>",
            "x <form:num[0,10]:Amount? -int -breakIf:{0} == 5>"),
        Arguments.of(
            "pvp <c:Enable PvP? | Yes | No -value -mode:gui -breakIf:{0} == \"false\">",
            "pvp <approve:Enable PvP? | Yes | No -value -mode:gui -breakIf:{0} == \"false\">"),
        Arguments.of(
            "give <i:Choose a block -source:catalog -cat:blocks -breakIf:{0} == \"stone\">",
            "give <pick:Choose a block -source:catalog -cat:blocks -breakIf:{0} == \"stone\">"));
  }

  /** The tag with the key and raw text it was written with replaced, so the rest can compare. */
  private static PromptTag writtenAs(PromptTag tag, PromptTag reference) {
    return new PromptTag(
        reference.rawTag(),
        reference.key(),
        tag.filter(),
        tag.displayText(),
        tag.sanitize(),
        tag.validatorAlias(),
        tag.type(),
        tag.subTags(),
        tag.preset(),
        tag.title(),
        tag.timeout(),
        tag.flags(),
        tag.breakIf(),
        tag.grammarSource());
  }

  @ParameterizedTest
  @MethodSource("equivalentCommands")
  void anAliasTagIsInterceptedLikeTheBuiltInTag(String builtIn, String alias) {
    var expected = engine.interceptResult(createPlayer(), builtIn);
    var actual = engine.interceptResult(createPlayer(), alias);

    var expectedTag =
        assertInstanceOf(InterceptResult.Started.class, expected)
            .parsedCommand()
            .promptTags()
            .getFirst();
    var actualTag =
        assertInstanceOf(InterceptResult.Started.class, actual, alias)
            .parsedCommand()
            .promptTags()
            .getFirst();
    assertNotNull(actualTag.breakIf(), "-breakIf must be extracted on " + alias);
    assertEquals(expectedTag, writtenAs(actualTag, expectedTag));
    assertTrue(ALIASES.containsKey(actualTag.key()), "the key stays the alias as written");
  }

  static Stream<Arguments> equivalentErrors() {
    return Stream.of(
        Arguments.of("x <Age? -breakIf:>", "x <ask:Age? -breakIf:>"),
        Arguments.of("x <a:Name? -breakIf>", "x <rename:Name? -breakIf>"),
        Arguments.of("x <s:Line? -timeout:0>", "x <write:Line? -timeout:0>"),
        Arguments.of("x <c:Proceed? -mode:bogus>", "x <approve:Proceed? -mode:bogus>"),
        Arguments.of("x <c:Proceed? | A | B | C>", "x <approve:Proceed? | A | B | C>"),
        Arguments.of("x <i:Choose -source:bogus>", "x <pick:Choose -source:bogus>"),
        Arguments.of("x <d:Name && c:Sure?>", "x <form:Name && approve:Sure?>"));
  }

  @ParameterizedTest
  @MethodSource("equivalentErrors")
  void aGrammarErrorOnAnAliasIsReportedWhenIntercepted(String builtIn, String alias) {
    var builtInPlayer = createPlayer();
    var aliasPlayer = createPlayer();

    assertInstanceOf(
        InterceptResult.RejectedFailClosed.class, engine.interceptResult(builtInPlayer, builtIn));
    var result = engine.interceptResult(aliasPlayer, alias);

    assertInstanceOf(InterceptResult.RejectedFailClosed.class, result, alias);
    assertFalse(engine.hasActiveSession(aliasPlayer));
    verify(i18n).get(eq("prompt.error.malformed_tag"), same(aliasPlayer));
  }

  @Test
  void breakIfOnAnAliasEndsTheSessionLikeOnTheBuiltInKey() {
    var screenManager = new ScreenManager(plugin, engine, new PromptFactory(plugin), scheduler);
    for (var command :
        List.of(
            "x <Age? -breakIf:{0} == \"skip\"> <Next?>",
            "x <ask:Age? -breakIf:{0} == \"skip\"> <Next?>")) {
      var player = createPlayer();
      screenManager.startSession(player, command);
      assertTrue(screenManager.hasChatScreen(player), command);

      screenManager.handleChatInput(player, "skip");

      assertFalse(engine.hasActiveSession(player), command);
    }
  }

  @Test
  void theAliasesFollowTheCurrentMappings() {
    assertEquals(
        java.util.Optional.of(dev.cyr1en.promptcore.BuiltInPromptType.CONFIRMATION),
        engine.getParser().resolvePromptType("approve"));

    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));

    assertTrue(engine.getParser().resolvePromptType("approve").isEmpty());
  }
}

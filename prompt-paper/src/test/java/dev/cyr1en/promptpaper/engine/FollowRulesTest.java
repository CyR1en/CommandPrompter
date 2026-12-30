package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.custom.CustomScreenRegistry;
import dev.cyr1en.promptpaper.custom.ScreenKeyResolver;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.SharedFile;
import java.nio.file.Path;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** What {@code -follow} refuses before the first prompt opens. */
class FollowRulesTest extends MockBukkitTest {
  private static final String PRESETS =
      """
      {
        "prompts": [
          {"type": "player_ui", "id": "who", "prompt_text": "Who?", "follow": true},
          {"type": "player_ui", "id": "stay", "prompt_text": "Who?", "follow": false,
           "behavior": {"timeout": 20}},
          {"type": "player_ui", "id": "slow", "prompt_text": "Who?", "follow": true,
           "behavior": {"timeout": 20, "flags": {"allowargs": "true"}}},
          {"type": "item", "id": "by_slot", "prompt_text": "Which?", "output": "slot"},
          {"type": "item", "id": "by_key", "prompt_text": "Which?", "output": "key"}
        ],
        "post_commands": [
          {"id": "here", "command": "a", "execution_policy": "on_complete",
           "execute_as": "console"},
          {"id": "there", "command": "a", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "{0.server}"},
          {"id": "cancelled", "command": "a", "execution_policy": "on_cancel",
           "execute_as": "console"}
        ],
        "conditional_post_commands": [
          {"id": "both_there", "condition": "{0} equals \\"Bob\\"",
           "execution_policy": "on_complete",
           "if_true": {"command": "a", "execute_as": "console", "run_on": "proxy"},
           "if_false": {"command": "b", "execute_as": "console", "run_on": "proxy"}},
          {"id": "one_there", "condition": "{0} equals \\"Bob\\"",
           "execution_policy": "on_complete",
           "if_true": {"command": "a", "execute_as": "console", "run_on": "proxy"},
           "if_false": {"command": "b", "execute_as": "console"}},
          {"id": "only_there", "condition": "{0} equals \\"Bob\\"",
           "execution_policy": "on_complete",
           "if_true": {"command": "a", "execute_as": "console", "run_on": "proxy"}},
          {"id": "branch_cancelled", "condition": "{0} equals \\"Bob\\"",
           "execution_policy": "on_cancel",
           "if_true": {"command": "a", "execute_as": "console"}}
        ]
      }
      """;

  @TempDir Path folder;
  private PromptEngine engine;
  private PlayerMock player;

  @BeforeEach
  void startServer() {
    var mappings = Map.of("", ScreenType.CHAT, "who", ScreenType.PLAYER, "which", ScreenType.ITEM);
    when(promptConfig.getScreenMappings()).thenReturn(mappings);
    when(i18n.get(startsWith("network.follow."), any(Player.class)))
        .thenAnswer(call -> Component.text(call.<String>getArgument(0)));
    var presets = new PresetRegistry(folder.resolve("presets.json").toFile(), null);
    SharedFile.use(presets, PRESETS);
    when(plugin.getPresetRegistry()).thenReturn(presets);
    var custom = new CustomScreenRegistry();
    custom.registerScreen(plugin, "map", (p, tag) -> null);
    engine = new PromptEngine(plugin, scheduler, new ScreenKeyResolver(custom, mappings));
    player = createPlayer("Ann");
  }

  private void refused(String line, CommandOrigin origin, String key, String reason) {
    var result = engine.interceptResult(player, line, origin);
    var rejected = assertInstanceOf(InterceptResult.RejectedFailClosed.class, result);
    assertTrue(rejected.reason().contains(reason), rejected.reason());
    assertEquals("network.follow." + key, player.nextMessage());
    assertNull(player.nextMessage());
    assertFalse(engine.hasActiveSession(player));
  }

  private void starts(String line, CommandOrigin origin) {
    assertInstanceOf(
        InterceptResult.Started.class, engine.interceptResult(player, line, origin), line);
    assertNull(player.nextMessage());
    engine.discard(player.getUniqueId());
  }

  @ParameterizedTest
  @ValueSource(strings = {"<p:Who? -follow>", "<who:Who? -follow>", "<@who>", "<@slow>"})
  void aCommandOfTheProxyOrOneThatWasDelegatedCannotFollow(String who) {
    refused("msg " + who, CommandOrigin.PROXY, "proxy_command", "command of the proxy");
    refused("msg " + who, CommandOrigin.DELEGATE, "delegated", "delegated command");
    starts("msg " + who, CommandOrigin.SERVER);
  }

  @Test
  void withoutFollowNothingIsRefused() {
    for (var origin : CommandOrigin.values()) {
      starts("msg <p:Who?> <@stay> <!note {0}> <!@here>", origin);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<p:Who? -follow> <p:Whom? -follow>",
        "<p:Who? -follow> <@who>",
        "<@who> <Why?> <@slow>"
      })
  void onlyOnePlayerCanBeFollowed(String tags) {
    refused("tpa " + tags, CommandOrigin.SERVER, "twice", "only have one -follow");
  }

  @ParameterizedTest
  @ValueSource(strings = {"<i:Which? -out:slot>", "<which:Which? -out:slot>", "<@by_slot>"})
  void anItemPickedByItsSlotIsRefused(String item) {
    for (var who : new String[] {"<p:Who? -follow>", "<@who>"}) {
      refused("trade " + who + " " + item, CommandOrigin.SERVER, "item_slot", "slot holds");
      refused("trade " + item + " " + who, CommandOrigin.SERVER, "item_slot", "slot holds");
    }
    starts("trade <p:Who?> " + item, CommandOrigin.SERVER);
  }

  @ParameterizedTest
  @ValueSource(strings = {"<i:Which slot?>", "<i:Which? -out:amount>", "<@by_key>"})
  void anItemWithAnotherAnswerIsFine(String item) {
    starts("trade <p:Who? -follow> " + item, CommandOrigin.SERVER);
  }

  @ParameterizedTest
  @CsvSource({"<!note {0}>", "<!:20 note {0}>", "<!@here>", "<!@one_there>"})
  void whatWouldRunHereAfterwardsIsRefused(String post) {
    for (var who : new String[] {"<p:Who? -follow>", "<@who>"}) {
      refused("tpa " + who + " " + post, CommandOrigin.SERVER, "post_command", "needs a run_on");
      starts("tpa <p:Who?> " + post, CommandOrigin.SERVER);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<!!note {0}>",
        "<!@there>",
        "<!@cancelled>",
        "<!@both_there>",
        "<!@only_there>",
        "<!@branch_cancelled>"
      })
  void whatRunsElsewhereOrOnlyWhenThePlayerStaysIsFine(String post) {
    starts("tpa <p:Who? -follow> " + post, CommandOrigin.SERVER);
  }

  @Test
  void aCustomScreenMayHaveAFlagOfThisName() {
    starts("tpa <map:Where? -follow:true> <map:And? -follow:true> <!note>", CommandOrigin.PROXY);
  }

  @Test
  void aPresetKeepsItsOtherOptions() {
    var parsed =
        engine
            .interceptResult(player, "tpa <@slow>", CommandOrigin.SERVER)
            .toOptional()
            .orElseThrow();
    var tag = parsed.promptTags().getFirst();
    assertTrue(tag.follows());
    assertTrue(tag.allowsArgs());
    assertEquals(20, tag.timeout());
  }
}

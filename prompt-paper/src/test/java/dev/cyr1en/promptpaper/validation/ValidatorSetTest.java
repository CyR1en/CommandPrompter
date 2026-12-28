package dev.cyr1en.promptpaper.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.config.SnakeYamlDocument;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ValidatorSetTest extends MockBukkitTest {

  @TempDir private Path data;

  private ValidatorSet read(String sections, JsRuntime js, Consumer<String> warn)
      throws IOException {
    var file = data.resolve("prompt-config.yml");
    Files.writeString(file, "Input-Validation:\n" + sections.indent(2));
    return ValidatorSet.read(new SnakeYamlDocument(file.toFile()), js, warn);
  }

  private ValidatorSet read(String sections, JsRuntime js) throws IOException {
    return read(sections, js, warning -> {});
  }

  @Test
  void hasIsTrueOnlyForAConfiguredAlias() throws Exception {
    var validators = read("Integer-Sample: {Alias: is, Regex: '^\\d+'}", new JsRuntime());

    assertTrue(validators.has("is"));
    assertFalse(validators.has("unknown"));
    assertFalse(validators.has(null));
    assertFalse(validators.has(""));
  }

  @Test
  void bindThrowsOnAnUnknownAliasAndPassesEverythingForNone() throws Exception {
    var validators = read("", new JsRuntime());

    assertThrows(IllegalArgumentException.class, () -> validators.bind("unknown", null, null));
    assertInstanceOf(NoopValidator.class, validators.bind(null, null, null));
    assertInstanceOf(NoopValidator.class, validators.bind("", null, null));
  }

  @Test
  void eachSectionThatCannotBeUsedIsWarnedAboutOnce() throws Exception {
    var warnings = new ArrayList<String>();
    read(
        """
        Fine: {Alias: fine, Regex: 'a'}
        No rule: {Alias: bare, Err-Message: [two, lines]}
        Message: {Alias: message, Regex: 'a', JS-Expression: 'true', Err-Message: [two, lines]}
        Script: {Alias: script, JS-Expression: [list]}
        Invalid JS: {Alias: invalid, JS-Expression: '%prompt_input% >='}
        Key: {Alias: key, Regex: 'a', [not, text]: x}
        Later: {Alias: later, Regex: [list]}
        """,
        new JsRuntime(), warnings::add);

    assertEquals(3, warnings.size(), warnings::toString);
    assertTrue(warnings.get(0).contains("'message'"), warnings::toString);
    assertTrue(warnings.get(1).contains("'script'"), warnings::toString);
    assertTrue(warnings.get(2).contains("section 'Key'"), warnings::toString);
  }

  @Test
  void jsAliasesNamesOnlyValidatorsThatRunAScript() throws Exception {
    var validators =
        read(
            """
            Script: {Alias: script, JS-Expression: 'true'}
            Both: {Alias: both, JS-Expression: 'true', Regex: 'a'}
            Blank: {Alias: blank, JS-Expression: ' ', Regex: 'a'}
            Regex: {Alias: regex, Regex: 'a'}
            Broken: {Alias: broken, JS-Expression: 'true', Err-Message: [two, lines]}
            """,
            new JsRuntime());

    assertEquals(Set.of("script", "both"), validators.jsAliases());
  }

  @Test
  void compileAllAsksForTheEngineOnlyWhenAnAliasRunsAScript() throws Exception {
    var js = JsRuntime.withoutEngine();
    read("Regex: {Alias: regex, Regex: 'a'}", js).compileAll();
    assertFalse(js.absent());

    read("Script: {Alias: script, JS-Expression: 'true'}", js).compileAll();
    assertTrue(js.absent());
  }

  @Test
  void answersFromSeveralThreadsFollowTheirOwnPlaceholders() throws Exception {
    var placeholders = mockPlaceholders();
    when(placeholders.expand(any(Player.class), anyString()))
        .thenAnswer(
            call -> {
              var name = call.<Player>getArgument(0).getName();
              String token = call.getArgument(1);
              // Only a player named after a limit has one. For the others the token stays text.
              return token.equals("%limit%") && name.startsWith("Limit")
                  ? name.substring("Limit".length())
                  : token;
            });
    var validators =
        read(
            "Limit: {Alias: limit, JS-Expression:"
                + " \"'%limit%' === '%' + 'limit%' || %prompt_input% <= '%limit%'\"}",
            new JsRuntime());
    var accepted =
        Map.of(
            createPlayer("Limit10"), Set.of("0", "10"),
            createPlayer("Limit20"), Set.of("0", "10", "15"),
            createPlayer("Nobody"), Set.of("0", "10", "15", "25"));

    var players = new ArrayList<Callable<Set<String>>>();
    accepted.forEach(
        (player, expected) ->
            players.add(
                () -> {
                  var wrong = new HashSet<String>();
                  for (int i = 0; i < 200; i++) {
                    for (var answer : List.of("0", "10", "15", "25")) {
                      var valid = validators.bind("limit", player, plugin).validate(answer);
                      if (valid != expected.contains(answer))
                        wrong.add(player.getName() + " " + answer);
                    }
                  }
                  return wrong;
                }));
    try (var threads = Executors.newFixedThreadPool(players.size() + 1)) {
      threads.submit(validators::compileAll);
      for (var player : threads.invokeAll(players)) assertEquals(Set.of(), player.get());
    }
  }

  @Test
  void onlinePlayerDecidesWhoseAnswersNeedTheProxy() throws Exception {
    var validators =
        read(
            """
            True: {Alias: follows, Online-Player: true}
            Network: {Alias: network, Online-Player: Network}
            False: {Alias: off, Online-Player: false, Regex: 'a'}
            Unknown: {Alias: typo, Online-Player: netwrok}
            """,
            new JsRuntime());

    for (var origin : CommandOrigin.values()) {
      assertTrue(validators.checksNetwork("network", origin));
      assertEquals(origin == CommandOrigin.PROXY, validators.checksNetwork("follows", origin));
      assertFalse(validators.checksNetwork("off", origin));
      assertFalse(validators.checksNetwork("typo", origin));
      assertFalse(validators.checksNetwork(null, origin));
    }
    // What doctor counts.
    assertEquals(Set.of("follows", "network", "off"), validators.usableAliases());
    assertEquals(1, validators.unusableSections());
  }
}

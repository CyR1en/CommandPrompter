package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Order;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class SharedPresetsTest {
  private static SharedPresets presets(String json) {
    return new SharedPresets(json.getBytes(StandardCharsets.UTF_8));
  }

  private static SharedPresets command(String command, String more) {
    return presets(
        "{\"post_commands\":[{\"id\":\"x\",\"run_on\":\"proxy\",\"execute_as\":\"console\","
            + "\"command\":\""
            + command
            + "\""
            + more
            + "}]}");
  }

  private static String problem(SharedPresets presets, String... values) {
    return problem(presets, null, values);
  }

  private static String problem(SharedPresets presets, UUID picked, String... values) {
    var action = presets.actions.get("post_commands/x");
    var order = new Order("post_commands/x", action.hash(), picked, List.of(values));
    return SharedPresets.problem(action, order);
  }

  private static void refused(String reason, SharedPresets presets, String... values) {
    var problem = problem(presets, values);
    assertTrue(problem != null && problem.contains(reason), () -> reason + " in " + problem);
  }

  @Test
  void findsEveryPlaceThatCanHoldACommandWithRunOn() {
    var presets =
        presets(
            """
            { "prompts": [{ "id": "p" }],
              "post_commands": [
                { "id": "a", "command": "x", "execute_as": "player", "run_on": "proxy" },
                { "id": "b", "command": "x", "execute_as": "console", "run_on": "{0.server}" },
                { "id": "here", "command": "x", "execute_as": "console" }],
              "conditional_post_commands": [
                { "id": "c",
                  "if_true": { "command": "x", "execute_as": "CONSOLE", "run_on": "proxy" },
                  "if_false": { "command": "x", "execute_as": "console", "run_on": "proxy" } },
                { "id": "short", "if_true": "console: say hi", "if_false": null }],
              "approval_gates": [
                { "id": "g",
                  "on_deny": { "command": "x", "execute_as": "console", "run_on": "proxy" } },
                { "id": "none" }] }
            """);
    assertEquals(
        Set.of(
            "post_commands/a",
            "post_commands/b",
            "conditional_post_commands/c/if_true",
            "conditional_post_commands/c/if_false",
            "approval_gates/g/on_deny"),
        presets.actions.keySet());
    assertFalse(presets.actions.get("post_commands/a").console());
    assertTrue(presets.actions.get("conditional_post_commands/c/if_true").console());
    assertFalse(presets.actions.get("post_commands/b").onProxy());
    assertEquals(8, presets.count);
  }

  @Test
  void loadsEverySpellingThatAServerAccepts() {
    var run = "{\"command\":\"a\",\"execute_as\":\"console\",\"run_on\":\"proxy\"";
    var on = run + "}";
    var spelled =
        presets(
            "{\"conditional_post_commands\":["
                + ("{\"id\":\"a\",\"then\":" + on + ",\"else\":" + on + "},")
                + ("{\"id\":\"b\",\"if_true\":null,\"then\":" + on + "},")
                + ("{\"id\":\"c\",\"if_true\":\"player: spawn\",\"then\":" + on + "},")
                + ("{\"id\":\"d\",\"if_false\":" + run + ",\"delay_ticks\":null}}],")
                + ("\"approval_gates\":[{\"id\":\"g\",\"on_deny_action\":" + on + "},")
                + "{\"id\":\"h\",\"on_deny\":\"console:say no\"}],"
                + "\"post_commands\":[{\"id\":\"p\",\"command\":\"a\",\"run_on\":null}]}");
    assertEquals(
        Set.of(
            "conditional_post_commands/a/if_true",
            "conditional_post_commands/a/if_false",
            "conditional_post_commands/b/if_true",
            "conditional_post_commands/d/if_false",
            "approval_gates/g/on_deny"),
        spelled.actions.keySet());
    var action = spelled.actions.get("conditional_post_commands/d/if_false");
    assertEquals(0, action.delayTicks());
    assertTrue(action.guarded());
  }

  @Test
  void aSlashInFrontOfACommandIsDropped() {
    var action = command(" /send {0} ", "").actions.get("post_commands/x");
    assertEquals("send Bob", action.line(List.of("Bob")));
    var wand = command("//wand", "").actions.get("post_commands/x");
    assertEquals("/wand", wand.line(List.of()), "only one, as on a server");
  }

  @Test
  void aFileWithoutPresetsIsFine() {
    assertEquals(Message.NO_PRESETS, SharedPresets.NONE.hash);
    for (var empty : List.of("", "  \n", "null", "{}", "{\"post_commands\":null}")) {
      assertEquals(0, presets(empty).count, empty);
    }
  }

  /** Old editors end a file with one, and a crash leaves others behind. A server skips them too. */
  @Test
  void controlCharactersAroundTheFileAreSkipped() {
    for (var stray : List.of("\u001a", "\0\0\0")) {
      assertEquals(1, presets(stray + one("\"id\":\"x\",\"command\":\"a\"") + stray).count);
      assertEquals(0, presets(stray).count);
    }
  }

  @Test
  void aMistakeIsNamed() {
    var base = "\"id\":\"x\",\"command\":\"a\",\"execute_as\":\"console\",\"run_on\":\"proxy\"";
    var mistakes =
        Map.ofEntries(
            Map.entry("{", "not valid JSON"),
            Map.entry("[]", "one JSON object"),
            Map.entry("{\"post_commands\":{}}", "post_commands has to be a list"),
            Map.entry("{\"post_commands\":[1]}", "post_commands: not an object"),
            Map.entry(one("\"id\":\"x\",\"run_on\":\"proxy\""), "x: execute_as is missing"),
            Map.entry(one(base.replace("console", "admin")), "x: execute_as must be"),
            Map.entry(one(base.replace("\"command\":\"a\",", "")), "x: command is missing"),
            Map.entry(one(base.replace("proxy", "lobby")), "x: run_on must be"),
            Map.entry(one(base.replace("proxy", "{0}")), "x: run_on must be"),
            Map.entry(one(base.replace("proxy", "{1234567890.server}")), "x: run_on must be"),
            Map.entry(
                one(base.replace("proxy", "{0.server}").replace("console", "player")),
                "x: run_on must be"),
            Map.entry(one(base.replace("\"a\"", "\"a {0\"")), "x: unclosed placeholder"),
            Map.entry(one(base + ",\"delay_ticks\":-1"), "x: delay_ticks"),
            Map.entry(one(base + ",\"delay_ticks\":1.5"), "x: delay_ticks"),
            Map.entry(one(base + ",\"delay_ticks\":72001"), "x: delay_ticks"),
            Map.entry(one(base + ",\"allow_args\":\"yes\""), "x: allow_args"),
            Map.entry("{\"post_commands\":[{" + base + "},{" + base + "}]}", "x is there twice"));
    mistakes.forEach(
        (json, reason) -> {
          var e = assertThrows(IllegalArgumentException.class, () -> presets(json), json);
          assertTrue(e.getMessage().contains(reason), json + " says " + e.getMessage());
        });
  }

  @Test
  void aBrokenFileIsExplainedInWords() {
    for (var json : List.of("{", "{\"prompts\": [}", "{\n\"prompts\" []}")) {
      var e = assertThrows(IllegalArgumentException.class, () -> presets(json), json);
      assertTrue(e.getMessage().matches("not valid JSON: .* at line \\d+ column \\d+ .*"), json);
      assertFalse(e.getMessage().contains("Exception"), e.getMessage());
    }
  }

  private static String one(String fields) {
    return "{\"post_commands\":[{" + fields + "}]}";
  }

  @Test
  void theFileTravelsWholeAndNotBeyondWhatAServerAccepts() throws Exception {
    var file = " ".repeat(SharedPresets.LIMIT).getBytes(StandardCharsets.UTF_8);
    file[file.length - 1] = '\n';
    var parts = new SharedPresets(file).parts();
    var whole = new ByteArrayOutputStream();
    for (int i = 0; i < parts.size(); i++) {
      assertEquals(i, parts.get(i).part());
      assertEquals(parts.size(), parts.get(i).parts());
      whole.write(parts.get(i).bytes());
    }
    assertArrayEquals(file, whole.toByteArray());
    assertThrows(
        IllegalArgumentException.class, () -> new SharedPresets(new byte[SharedPresets.LIMIT + 1]));
    assertEquals(1, SharedPresets.NONE.parts().size(), "an empty file is still an answer");
  }

  @Test
  void refusesAnotherNumberOfValues() {
    var presets = command("send {0} {1:upper}", "");
    assertNull(problem(presets, "Bob", "PVP"));
    refused("number of placeholders", presets, "Bob");
    refused("number of placeholders", presets, "Bob", "PVP", "x");
  }

  @Test
  void findsACommandOnlyIfItIsTheSame() {
    var presets = command("send {0}", "");
    var hash = Order.hashOf("proxy", true, true, 0, "send {0}");
    var action = presets.action(new Order("post_commands/x", hash, null, List.of("Bob")));
    assertEquals("send Bob", action.line(List.of("Bob")));
    assertNull(presets.action(new Order("post_commands/x", "00".repeat(32), null, List.of())));
    assertNull(presets.action(new Order("post_commands/y", hash, null, List.of())));
    assertNull(SharedPresets.NONE.action(new Order("post_commands/x", hash, null, List.of())));
  }

  /** What a server makes of each spelling. */
  @Test
  void aCommandIsTheSameHoweverItIsWritten() {
    var base = "\"id\":\"x\",\"command\":\" /a  {0} \",\"execute_as\":";
    var spellings =
        Map.of(
            base + "\"Console\",\"run_on\":\"{007.server}\",\"allow_args\":false",
            Order.hashOf("{7.server}", true, true, 0, " /a  {0} "),
            base + "\"console\",\"run_on\":\"proxy\",\"allow_args\":true,\"delay_ticks\":1e1",
            Order.hashOf("proxy", true, false, 10, " /a  {0} "),
            base + "\"PLAYER\",\"run_on\":\"proxy\",\"delay_ticks\":null",
            Order.hashOf("proxy", false, false, 0, " /a  {0} "));
    spellings.forEach(
        (json, hash) ->
            assertEquals(
                hash, presets(one(json)).actions.get("post_commands/x").hash(), () -> json));
  }

  @Test
  void aConsoleCommandTakesOneArgumentPerGap() {
    var answers = List.of("{0}", "{ 0 }", "{-0}", "{12:upper}", "{input}", "{input:2}");
    var others =
        List.of("{0.server}", "{player}", "{ Player }", "{PLAYER:lower}", "{player :trim}");
    for (var hole : Stream.concat(answers.stream(), others.stream()).toList()) {
      var presets = command("send " + hole, "");
      assertNull(problem(presets, "Bob"), hole);
      for (var value : List.of("Bob lobby", "@a", "", "a\u00a0b", "a\u3000b")) {
        refused("one argument", presets, value);
      }
      assertNull(problem(command("send " + hole, ",\"allow_args\":true"), "Bob lobby"));
    }
    var rank = command("lp user {player} parent add vip", "");
    refused("one argument", rank, "Eve permission set * true --");
    var text = command("log {player} %some_text%", "");
    assertNull(problem(text, "Alice", "two words"), "PlaceholderAPI values may need spaces");
    var asPlayer =
        presets(
            one(
                "\"id\":\"x\",\"command\":\"a {0}\",\"execute_as\":\"player\",\"run_on\":\"proxy\""));
    assertNull(problem(asPlayer, "two words"));
  }

  @Test
  void refusesValuesThatNoServerWouldSend() {
    var presets = command("alert {0}", ",\"allow_args\":true");
    refused("control characters", presets, "hi\nstop");
    refused("too long", presets, "x".repeat(5000));
  }

  @Test
  void aCommandForAnotherServerNeedsThePlayerWhoWasPicked() {
    var presets =
        presets(
            one(
                "\"id\":\"x\",\"command\":\"a\",\"execute_as\":\"console\","
                    + "\"run_on\":\"{3.server}\""));
    refused("picked player", presets);
    assertNull(problem(presets, UUID.randomUUID()));
  }
}

package dev.cyr1en.promptnetwork;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class UnknownFieldsTest {
  /** The fields that the warning names, or an empty text without a warning. */
  private static String unknown(String presets) {
    var warning = UnknownFields.warning(JsonParser.parseString(presets).getAsJsonObject());
    var start = "presets.json has fields that mean nothing: ";
    return warning
        .map(
            text -> {
              assertTrue(text.startsWith(start), text);
              return text.substring(start.length());
            })
        .orElse("");
  }

  @Test
  void namesATypoByWhereItIs() {
    assertEquals(
        "post_commands/alert/runon",
        unknown(
            """
            {"post_commands": [
              {"id": "alert", "command": "alert hi", "execution_policy": "on_complete",
               "execute_as": "console", "runon": "proxy"}]}
            """));
    assertEquals(
        "prompts/who/folow, prompts/who/cancel_button/buton_text",
        unknown(
            """
            {"prompts": [
              {"type": "player_ui", "id": "who", "prompt_text": "Who?", "folow": true,
               "cancel_button": {"slot": 1, "buton_text": "No"}}]}
            """));
    assertEquals(
        "conditional_post_commands/either/if_true/allow_arg, approval_gates/ask/netwrok",
        unknown(
            """
            {"conditional_post_commands": [
              {"id": "either", "condition": "{0} == 1", "execution_policy": "on_complete",
               "if_true": {"command": "say hi", "execute_as": "console", "allow_arg": true}}],
             "approval_gates": [
              {"id": "ask", "target": "Bob", "message": "Yes?", "netwrok": true}]}
            """));
  }

  @Test
  void looksAtEveryPartOfEveryPreset() {
    assertEquals(
        "prompts/form/base/inputss, prompts/form/base/body/[1]/materail,"
            + " prompts/form/dialog_type/actions/[1]/tooltp, prompts/form/dialog_type/exit_acton,"
            + " prompts/sure/dialog_type/cancel_action/labl",
        unknown(
            """
            {"prompts": [
              {"type": "chat", "id": "why", "prompt_text": "Why?"},
              {"type": "dialog", "id": "form", "title": "Form",
               "base": {"inputss": [],
                        "body": [{"type": "plain_message", "content": "Hi"},
                                 {"type": "item", "materail": "STONE"}]},
               "dialog_type": {"type": "multi_action", "columns": 2,
                               "actions": [{"label": "Yes", "return": "yes"},
                                           {"label": "No", "tooltp": "Really?"}],
                               "exit_acton": {"label": "Bye"}}},
              {"type": "dialog", "id": "sure", "title": "Sure?",
               "dialog_type": {"type": "confirmation", "confirm_action": {"label": "Yes"},
                               "cancel_action": {"label": "No", "labl": "Nope"}}}]}
            """));
  }

  @Test
  void looksIntoAPartThatIsUnderItsSecondName() {
    assertEquals(
        "conditional_post_commands/either/then/runon, conditional_post_commands/either/else/delay,"
            + " approval_gates/ask/on_deny_action/runon",
        unknown(
            """
            {"conditional_post_commands": [
              {"id": "either", "condition": "{0} == 1", "execution_policy": "on_complete",
               "then": {"command": "say yes", "execute_as": "console", "runon": "{0.server}"},
               "else": {"command": "say no", "execute_as": "console", "delay": 20}}],
             "approval_gates": [
              {"id": "ask", "target": "Bob", "message": "Yes?",
               "on_deny_action": {"command": "say no", "execute_as": "console", "runon": "proxy"}}]}
            """));
    // It means nothing anywhere else.
    assertEquals(
        "post_commands/hi/then",
        unknown(
            """
            {"post_commands": [
              {"id": "hi", "command": "say hi", "execution_policy": "on_complete",
               "execute_as": "console", "then": "console: say bye"}]}
            """));
  }

  @Test
  void aFieldOfAnotherKindOfPromptMeansNothingEither() {
    assertEquals(
        "prompts/[0]/filter",
        unknown(
            "{\"prompts\": [{\"type\": \"chat\", \"prompt_text\": \"Hi\", \"filter\": \"n;\"}]}"));
  }

  @Test
  void namesASectionThatDoesNotExist() {
    assertEquals("post-commands", unknown("{\"prompts\": [], \"post-commands\": []}"));
    // One preset pasted as the whole file.
    assertEquals(
        "type, id, prompt_text",
        unknown("{\"type\": \"chat\", \"id\": \"why\", \"prompt_text\": \"Why?\"}"));
  }

  @Test
  void saysNothingAboutWhatWorks() {
    assertEquals("", unknown("{}"));
    assertEquals(
        "",
        unknown(
            """
            {"$schema": "https://example.com/presets.schema.json",
             "prompts": [
              {"type": "chat", "id": "why", "prompt_text": "Why?", "sanitize": true,
               "behavior": {"flags": {"any": "name"}}},
              {"type": "item", "id": "what", "prompt_text": "What?", "output_format": "key",
               "sound_key": "minecraft:ui.button.click"},
              {"type": "dialog", "id": "form", "title": "Form",
               "base": {"inputs": [{"label": "Where?", "input_type": "server"}]},
               "dialog_type": {"type": "multi_action", "columns": 2,
                               "actions": [{"label": "Yes", "return": "yes"}]}}],
             "conditional_post_commands": [
              {"id": "either", "condition": "{0} == 1", "execution_policy": "on_complete",
               "then": "console: say hi", "else": {"command": "say no", "execute_as": "player"}}],
             "approval_gates": [
              {"id": "ask", "target": "Bob", "message": "Yes?", "on_deny_action": "console: say no"}]}
            """));
    // JSON has no comments, so people write them like this.
    assertEquals(
        "",
        unknown(
            """
            {"_comment": "a", "//": "b", "post_commands": [
              {"comment": "c", "id": "hi", "command": "say hi", "execution_policy": "on_complete",
               "execute_as": "console"}]}
            """));
    // A server says in better words that this one does nothing here.
    assertEquals(
        "",
        unknown(
            """
            {"prompts": [{"type": "dialog", "id": "sure", "title": "Sure?",
              "dialog_type": {"type": "confirmation",
                              "confirm_action": {"label": "Yes", "return": "yes"}}}]}
            """));
    // Whoever reads the file refuses these, and says why.
    assertEquals("", unknown("{\"prompts\": [7, {\"type\": \"cat\", \"meow\": 1}, null]}"));
    assertEquals("", unknown("{\"prompts\": {\"id\": 1}, \"post_commands\": null}"));
  }

  @Test
  void theWrongFileDoesNotFillTheConsole() {
    var wrong =
        IntStream.range(0, 500).mapToObj(i -> "\"f" + i + "\": 1").collect(Collectors.joining(","));
    assertEquals("f0, f1, f2, f3, f4, f5, f6, f7, f8, f9 and 490 more", unknown("{" + wrong + "}"));
  }
}

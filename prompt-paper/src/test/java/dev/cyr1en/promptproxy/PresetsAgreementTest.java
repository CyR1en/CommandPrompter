package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptnetwork.Holes;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.SharedFile;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The proxy and Paper each read the network's presets.json with code of their own. If they
 * understood a command differently, an order would be refused, or run as somebody else.
 */
class PresetsAgreementTest {
  private static final int FILES = 2_000;

  @TempDir Path folder;
  private final Random random = new Random(20_261_228);

  private record Read(
      boolean onProxy, boolean console, boolean guarded, int delay, String text, String hash) {}

  private static Read read(SharedPresets.Action action) {
    var text = action.parts().stream().map(Holes.Part::text).collect(Collectors.joining());
    return new Read(
        action.onProxy(),
        action.console(),
        action.guarded(),
        action.delayTicks(),
        text,
        action.hash());
  }

  private static Read read(TrustedPresetAction action) {
    var text = action.command().source();
    int delay = action.delayTicks();
    boolean console = action.executeAs() == ExecuteAs.CONSOLE;
    boolean guarded = console && !action.allowArgs();
    var hash = action.runOn().hash(action.executeAs(), guarded, delay, text);
    return new Read(action.runOn().onProxy(), console, guarded, delay, text, hash);
  }

  @SafeVarargs
  private <T> T one(T... of) {
    return of[random.nextInt(of.length)];
  }

  /** Usually the first one, so that enough files have no mistake at all. */
  private String mostly(String usual, String... others) {
    return random.nextInt(20) > 0 ? usual : one(others);
  }

  private String action() {
    if (random.nextInt(20) == 0) return one("null", "\"console: say hi\"", "\"say hi\"", "[]", "7");
    var fields = new StringBuilder("\"command\": ");
    fields.append(
        mostly("\"/say {0} %x%\"", "\"{0.uuid}\"", "\" say \"", "\"\"", "null", "[\"a\"]"));
    fields.append(
        mostly(
            ", \"execute_as\": \"console\"",
            ", \"execute_as\": \"Console\"",
            ", \"execute_as\": \"player\"",
            ", \"execute_as\": [\"console\"]",
            ", \"execute_as\": null",
            ""));
    fields.append(
        one(
            "",
            ", \"run_on\": \"proxy\"",
            ", \"run_on\": \"proxy\"",
            ", \"run_on\": \"{0.server}\"",
            mostly(
                ", \"run_on\": \"{12.server}\"",
                ", \"run_on\": \"{012.server}\"",
                ", \"run_on\": null",
                ", \"run_on\": \"Proxy\"",
                ", \"run_on\": \"\"",
                ", \"run_on\": [\"proxy\"]",
                ", \"run_on\": 1")));
    fields.append(
        mostly(
            "",
            ", \"delay_ticks\": 20",
            ", \"delay_ticks\": 2e1",
            ", \"delay_ticks\": 72001",
            ", \"delay_ticks\": -1",
            ", \"delay_ticks\": 1.5",
            ", \"delay_ticks\": \"5\"",
            ", \"delay_ticks\": null"));
    fields.append(
        mostly(
            "",
            ", \"allow_args\": true",
            ", \"allow_args\": false",
            ", \"allow_args\": \"true\"",
            ", \"allow_args\": null"));
    return "{" + fields + "}";
  }

  private String id(String usual) {
    return mostly(
        "\"" + usual + "\"", "\"with/slash\"", "7", "true", "[\"a\"]", "null", "\"\"", "\" x\"");
  }

  private String file() {
    var post = action();
    if (post.startsWith("{")) {
      post =
          "{\"id\": %s, \"execution_policy\": \"on_complete\", ".formatted(id("post"))
              + post.substring(1);
    }
    var branches =
        "\"id\": %s, \"condition\": \"{0} == 1\", \"execution_policy\": \"on_complete\""
            .formatted(id("branches"));
    for (var name : List.of("if_true", "then", "if_false", "else")) {
      if (random.nextInt(3) == 0) branches += ", \"" + name + "\": " + action();
    }
    var gate = "\"id\": %s, \"target\": \"{0}\", \"message\": \"Ok?\"".formatted(id("gate"));
    for (var name : List.of("on_deny", "on_deny_action")) {
      if (random.nextInt(2) == 0) gate += ", \"" + name + "\": " + action();
    }
    return """
        {"post_commands": [%s], "conditional_post_commands": [{%s}], "approval_gates": [{%s}]}
        """
        .formatted(post, branches, gate);
  }

  @Test
  void whatBothSidesAcceptMeansTheSameToBoth() {
    int accepted = 0;
    int commands = 0;
    for (int i = 0; i < FILES; i++) {
      var file = file();
      Map<String, Read> proxy = new TreeMap<>();
      Map<String, Read> paper = new TreeMap<>();
      try {
        new SharedPresets(file.getBytes(StandardCharsets.UTF_8))
            .actions.forEach((path, action) -> proxy.put(path, read(action)));
        var registry = new PresetRegistry(folder.resolve("presets.json").toFile(), null);
        SharedFile.use(registry, file);
        registry.shared().elsewhere().forEach((path, action) -> paper.put(path, read(action)));
      } catch (RuntimeException refused) {
        continue; // Nothing runs, and /cmdpproxy status or the proxy's log says why.
      }
      accepted++;
      commands += paper.size();
      assertEquals(paper, proxy, file);
    }
    assertTrue(accepted > FILES / 4, "only " + accepted + " files were accepted");
    assertTrue(commands > FILES / 2, "only " + commands + " commands in them");
  }
}

package dev.cyr1en.promptproxy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.cyr1en.promptnetwork.Holes;
import dev.cyr1en.promptnetwork.Message;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The network's presets.json as the proxy sees it: a file to hand out, and the commands in it that
 * run away from the server that prompted. Everything else in the file is for the servers to check.
 */
final class SharedPresets {
  static final int LIMIT = 1024 * 1024;
  private static final Pattern PICKED = Pattern.compile("\\{\\d+\\.server}");

  /** A gap that an answer fills. Names and PlaceholderAPI values may contain spaces, as today. */
  private static final Pattern ANSWER = Pattern.compile("\\{(\\d+|input)\\b");

  record Action(
      boolean onProxy, boolean console, boolean anyArgs, int delayTicks, List<Holes.Part> parts) {}

  final byte[] file;

  /** SHA-256 of the file in hex. Without a file, {@link Message#NO_PRESETS}. */
  final String hash;

  final Map<String, Action> actions = new HashMap<>();

  SharedPresets(byte[] file) {
    if (file.length > LIMIT) throw new IllegalArgumentException("presets.json is over 1 MiB");
    this.file = file;
    this.hash = sha256(file);
    if (file.length == 0) return;
    var root = JsonParser.parseString(new String(file, StandardCharsets.UTF_8)).getAsJsonObject();
    each(root, "post_commands", (p, path) -> add(path, p));
    each(
        root,
        "conditional_post_commands",
        (p, path) -> {
          add(path + "/if_true", p.getAsJsonObject("if_true"));
          add(path + "/if_false", p.getAsJsonObject("if_false"));
        });
    each(root, "approval_gates", (p, path) -> add(path + "/on_deny", p.getAsJsonObject("on_deny")));
  }

  private interface Found {
    void accept(JsonObject preset, String path);
  }

  private static void each(JsonObject root, String kind, Found found) {
    if (!root.has(kind)) return;
    Consumer<JsonObject> visit = p -> found.accept(p, kind + "/" + p.get("id").getAsString());
    root.getAsJsonArray(kind).forEach(p -> visit.accept(p.getAsJsonObject()));
  }

  private void add(String path, JsonObject action) {
    if (action == null || !action.has("run_on")) return;
    var where = action.get("run_on").getAsString();
    boolean onProxy = where.equals("proxy");
    boolean console = action.get("execute_as").getAsString().equals("console");
    if (!onProxy && !(console && PICKED.matcher(where).matches())) {
      throw new IllegalArgumentException(
          path + ": run_on must be \"proxy\", or \"{0.server}\" with execute_as console");
    }
    actions.put(
        path,
        new Action(
            onProxy,
            console,
            action.has("allow_args") && action.get("allow_args").getAsBoolean(),
            action.has("delay_ticks") ? action.get("delay_ticks").getAsInt() : 0,
            Holes.split(action.get("command").getAsString())));
  }

  /** Why this command cannot run with these values, or null when it can. */
  String problem(String path, List<String> values) {
    var action = actions.get(path);
    if (action == null) return path + " has no run_on in the network's presets.json";
    var holes = action.parts().stream().filter(Holes.Part::hole).map(Holes.Part::text).toList();
    if (values.size() != holes.size()) return path + " has a different number of placeholders here";
    if (!action.console() || action.anyArgs()) return null;
    for (int i = 0; i < holes.size(); i++) {
      if (ANSWER.matcher(holes.get(i)).lookingAt() && !single(values.get(i))) {
        return path + " needs one argument for " + holes.get(i);
      }
    }
    return null;
  }

  /** The rule for answers in console commands on Paper: one argument, and no selector. */
  private static boolean single(String value) {
    return !value.isEmpty()
        && !value.startsWith("@")
        && value.chars().noneMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c));
  }

  private static String sha256(byte[] data) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}

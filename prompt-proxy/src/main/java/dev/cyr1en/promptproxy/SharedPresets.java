package dev.cyr1en.promptproxy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.cyr1en.promptnetwork.Holes;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Order;
import dev.cyr1en.promptnetwork.Message.PresetsPart;
import dev.cyr1en.promptnetwork.UnknownFields;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The network's presets.json as the proxy sees it: a file to hand out, and the commands in it that
 * run away from the server that prompted. Everything else in the file is for the servers to check.
 */
final class SharedPresets {
  /** The most a server accepts. */
  static final int LIMIT = 1024 * 1024;

  /** What a server allows for one finished command, and for the ticks it may wait. */
  static final int LONGEST_COMMAND = 4096;

  private static final int LONGEST_DELAY = 72_000;

  private static final Pattern PICKED = Pattern.compile("\\{(\\d{1,9})\\.server}");

  static final SharedPresets NONE = new SharedPresets(new byte[0]);

  /**
   * @param hash the {@link Order#hashOf} of it
   * @param guarded whether each answer has to be a single argument
   */
  record Action(
      String hash,
      boolean onProxy,
      boolean console,
      boolean guarded,
      int delayTicks,
      List<Holes.Part> parts) {

    /** The command with these values. A server ignores a slash in front of it too. */
    String line(List<String> values) {
      var line = Holes.fill(parts, values).strip();
      return line.startsWith("/") ? line.substring(1) : line;
    }
  }

  private final byte[] file;

  /** The {@link Message#presetsHash} of the file. Without one, {@link Message#NO_PRESETS}. */
  final String hash;

  /** How many presets of all kinds are in the file. */
  final int count;

  /** What the owner may have meant to write otherwise, if anything. */
  final Optional<String> warning;

  /** The commands with {@code run_on}, by their path in the file. */
  final Map<String, Action> actions = new HashMap<>();

  /**
   * @throws IllegalArgumentException if it cannot be shared, with the reason for the owner
   */
  SharedPresets(byte[] file) {
    if (file.length > LIMIT) throw new IllegalArgumentException("the file is over 1 MiB");
    this.file = file;
    this.hash = Message.presetsHash(file);
    var root = root(new String(file, StandardCharsets.UTF_8).trim());
    int count = array(root, "prompts").size();
    for (var kind : List.of("post_commands", "conditional_post_commands", "approval_gates")) {
      for (var preset : array(root, kind)) {
        count++;
        if (!preset.isJsonObject()) throw new IllegalArgumentException(kind + ": not an object");
        read(kind, preset.getAsJsonObject());
      }
    }
    this.count = count;
    this.warning = UnknownFields.warning(root);
  }

  private static JsonObject root(String json) {
    // A server takes an empty file for one without presets.
    if (json.isEmpty()) return new JsonObject();
    JsonElement root;
    try {
      root = JsonParser.parseString(json);
    } catch (JsonParseException e) {
      // Gson puts the class of the cause in front of its message, and a link to a manual below.
      var why = e.getCause() instanceof IOException cause ? cause.getMessage() : e.getMessage();
      throw new IllegalArgumentException("not valid JSON: " + why.split("\n", 2)[0], e);
    }
    if (root.isJsonNull()) return new JsonObject();
    if (root.isJsonObject()) return root.getAsJsonObject();
    throw new IllegalArgumentException("the file has to contain one JSON object");
  }

  private static JsonArray array(JsonObject root, String kind) {
    var value = root.get(kind);
    if (missing(value)) return new JsonArray();
    if (value.isJsonArray()) return value.getAsJsonArray();
    throw new IllegalArgumentException(kind + " has to be a list");
  }

  private void read(String kind, JsonObject preset) {
    var path = kind + "/" + text(kind, preset, "id");
    switch (kind) {
      case "post_commands" -> add(path, preset);
      case "approval_gates" -> add(path + "/on_deny", either(preset, "on_deny", "on_deny_action"));
      default -> {
        add(path + "/if_true", either(preset, "if_true", "then"));
        add(path + "/if_false", either(preset, "if_false", "else"));
      }
    }
  }

  /** A server knows some fields by a second name, which counts when the first is not there. */
  private static JsonElement either(JsonObject preset, String name, String other) {
    return missing(preset.get(name)) ? preset.get(other) : preset.get(name);
  }

  private static boolean missing(JsonElement value) {
    return value == null || value.isJsonNull();
  }

  private void add(String path, JsonElement element) {
    // A command may also be written as "console: say hi". That form cannot run elsewhere.
    if (element == null || !element.isJsonObject()) return;
    var action = element.getAsJsonObject();
    if (missing(action.get("run_on"))) return;
    var where = text(path, action, "run_on");
    var as = text(path, action, "execute_as");
    boolean onProxy = where.equals("proxy");
    boolean console = as.equalsIgnoreCase("console");
    if (!console && !as.equalsIgnoreCase("player")) {
      throw new IllegalArgumentException(path + ": execute_as must be console or player");
    }
    var picked = PICKED.matcher(where);
    if (!onProxy && !(console && picked.matches())) {
      throw new IllegalArgumentException(
          path + ": run_on must be \"proxy\", or \"{0.server}\" with execute_as console");
    }
    if (!onProxy) where = "{" + Integer.parseInt(picked.group(1)) + ".server}"; // not {00.server}
    var command = text(path, action, "command");
    List<Holes.Part> parts;
    try {
      parts = Holes.split(command);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(path + ": " + e.getMessage() + " in the command", e);
    }
    boolean guarded = !anyArgs(path, action) && console;
    int delay = delay(path, action);
    var hash = Order.hashOf(where, console, guarded, delay, command);
    if (actions.put(path, new Action(hash, onProxy, console, guarded, delay, parts)) != null) {
      throw new IllegalArgumentException(path + " is there twice");
    }
  }

  private static String text(String path, JsonObject action, String key) {
    var value = action.get(key);
    if (value != null && value.isJsonPrimitive()) return value.getAsString();
    throw new IllegalArgumentException(path + ": " + key + " is missing or not a text");
  }

  private static boolean anyArgs(String path, JsonObject action) {
    var value = action.get("allow_args");
    if (value == null) return false;
    if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()) {
      return value.getAsBoolean();
    }
    throw new IllegalArgumentException(path + ": allow_args must be true or false");
  }

  private static int delay(String path, JsonObject action) {
    var value = action.get("delay_ticks");
    if (missing(value)) return 0;
    try {
      int ticks = value.getAsBigDecimal().intValueExact();
      if (ticks >= 0 && ticks <= LONGEST_DELAY) return ticks;
    } catch (RuntimeException e) {
      // Not a whole number. The reason is the same.
    }
    throw new IllegalArgumentException(
        path + ": delay_ticks must be a whole number from 0 to " + LONGEST_DELAY);
  }

  // ---- Using them ---------------------------------------------------------------------------

  /** Writes the file somewhere else, never half of it. */
  void save(Path copy) throws IOException {
    if (Files.exists(copy) && Arrays.equals(file, Files.readAllBytes(copy))) return;
    var unfinished = copy.resolveSibling(copy.getFileName() + ".tmp");
    Files.write(unfinished, file);
    Files.move(unfinished, copy, StandardCopyOption.ATOMIC_MOVE);
  }

  /** The file in pieces that fit into one message each. */
  List<PresetsPart> parts() {
    int count = Math.max(1, (file.length + PresetsPart.SIZE - 1) / PresetsPart.SIZE);
    var parts = new ArrayList<PresetsPart>();
    for (int i = 0; i < count; i++) {
      int from = i * PresetsPart.SIZE;
      int to = Math.min(from + PresetsPart.SIZE, file.length);
      parts.add(new PresetsPart(i, count, Arrays.copyOfRange(file, from, to)));
    }
    return parts;
  }

  /** The command that a server means, or null if there is none here that says the same. */
  Action action(Order order) {
    var action = actions.get(order.path());
    return action != null && action.hash().equals(order.hash()) ? action : null;
  }

  /** Why a server may not order this command with these values, or null. */
  static String problem(Action action, Order order) {
    var path = order.path();
    var values = order.values();
    if (!action.onProxy() && order.picked() == null) return path + " needs a picked player";
    var holes = action.parts().stream().filter(Holes.Part::hole).map(Holes.Part::text).toList();
    if (values.size() != holes.size()) return path + " has a different number of placeholders here";
    var line = action.line(values);
    if (line.length() > LONGEST_COMMAND) return path + " is too long with these values";
    if (line.chars().anyMatch(Character::isISOControl)) return path + " has control characters";
    if (!action.guarded()) return null;
    for (int i = 0; i < holes.size(); i++) {
      // Answers and player names. All of them, because a server can send any text as the name too,
      // and more spellings mean an answer than one would list. PlaceholderAPI values may need
      // spaces.
      if (holes.get(i).startsWith("{") && !single(values.get(i))) {
        return path + " needs one argument for " + holes.get(i);
      }
    }
    return null;
  }

  /** The rule for what players fill in on Paper: one argument, and no selector. */
  private static boolean single(String value) {
    return !value.isEmpty()
        && !value.startsWith("@")
        && value.chars().noneMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c));
  }
}

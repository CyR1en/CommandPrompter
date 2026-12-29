package dev.cyr1en.promptnetwork;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Finds the fields in a {@code presets.json} that mean nothing. Whoever reads the file skips them,
 * so a typo such as {@code runon} would go unnoticed. The file's own schema says which ones exist.
 */
public final class UnknownFields {
  private static final JsonObject SCHEMA = schema();

  /** Second names that a server knows, and what the schema calls those fields. */
  private static final Map<String, String> SECOND_NAMES =
      Map.of(
          "then", "if_true",
          "else", "if_false",
          "on_deny_action", "on_deny",
          "output_format", "output",
          "sound_key", "sound");

  /**
   * What the schema does not offer, although it is no typo. A server has a warning of its own for
   * {@code return} on the wrong button. The last ones are how people comment.
   */
  private static final Pattern UNOFFICIAL =
      Pattern.compile("[$]schema|return|comment|[_/].*", Pattern.DOTALL);

  /** The wrong file would have very many. */
  private static final int SHOWN = 10;

  private UnknownFields() {}

  /** Names them for the owner, by where they are, such as {@code post_commands/alert/runon}. */
  public static Optional<String> warning(JsonObject presets) {
    var found = new ArrayList<String>();
    look(presets, SCHEMA, "", found);
    if (found.isEmpty()) return Optional.empty();
    int more = found.size() - SHOWN;
    return Optional.of(
        "presets.json has fields that mean nothing: "
            + String.join(", ", found.subList(0, Math.min(found.size(), SHOWN)))
            + (more > 0 ? " and " + more + " more" : ""));
  }

  private static void look(JsonElement value, JsonObject schema, String at, List<String> found) {
    var rule = resolved(schema, value);
    if (value.isJsonArray() && rule.has("items")) {
      var list = value.getAsJsonArray();
      for (int i = 0; i < list.size(); i++) {
        look(list.get(i), rule.getAsJsonObject("items"), at + name(list.get(i), i) + "/", found);
      }
    }
    if (!value.isJsonObject() || !rule.has("properties")) return;
    var known = rule.getAsJsonObject("properties");
    for (var field : value.getAsJsonObject().entrySet()) {
      var name = field.getKey();
      var meant = known.getAsJsonObject(SECOND_NAMES.getOrDefault(name, name));
      if (meant != null) {
        look(field.getValue(), meant, at + name + "/", found);
      } else if (!UNOFFICIAL.matcher(name).matches()) {
        found.add(at + name);
      }
    }
  }

  private static String name(JsonElement value, int index) {
    var id = value.isJsonObject() ? value.getAsJsonObject().get("id") : null;
    return id != null && id.isJsonPrimitive() ? id.getAsString() : "[" + index + "]";
  }

  /** Follows a reference, and finds the rule for a prompt by its type. */
  private static JsonObject resolved(JsonObject schema, JsonElement value) {
    if (schema.has("$ref")) {
      var reference = schema.get("$ref").getAsString();
      var name = reference.substring(reference.lastIndexOf('/') + 1);
      return SCHEMA.getAsJsonObject("$defs").getAsJsonObject(name);
    }
    if (!schema.has("oneOf") || !value.isJsonObject()) return schema;
    var type = value.getAsJsonObject().get("type");
    for (var kind : schema.getAsJsonArray("oneOf")) {
      var rule = resolved(kind.getAsJsonObject(), value);
      if (rule.getAsJsonObject("properties").getAsJsonObject("type").get("const").equals(type)) {
        return rule;
      }
    }
    return schema; // an unknown type, which stops every server from using the file
  }

  private static JsonObject schema() {
    try (var file = UnknownFields.class.getResourceAsStream("/schema/presets.schema.json")) {
      var text = new InputStreamReader(file, StandardCharsets.UTF_8);
      return JsonParser.parseReader(text).getAsJsonObject();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

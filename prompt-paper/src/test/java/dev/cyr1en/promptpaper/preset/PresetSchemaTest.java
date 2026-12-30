package dev.cyr1en.promptpaper.preset;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;
import dev.cyr1en.promptcore.TitleConfig;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Validates the presets JSON schema integrity, keyword syntax ($ref / $defs), reference resolution,
 * and byte-for-byte synchronization between repo copies.
 */
class PresetSchemaTest {

  private static final Path ROOT_SCHEMA_PATH = Path.of("../schema/presets.schema.json").normalize();
  private static final String RESOURCE_PATH = "/schema/presets.schema.json";

  private String readResourceSchema() throws Exception {
    try (InputStream in = getClass().getResourceAsStream(RESOURCE_PATH)) {
      assertNotNull(in, "Schema resource must be found on classpath at " + RESOURCE_PATH);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private String readRootSchema() throws Exception {
    Path p = ROOT_SCHEMA_PATH;
    if (!Files.exists(p)) {
      p = Path.of("schema/presets.schema.json");
    }
    assertTrue(Files.exists(p), "Root schema must exist at " + p.toAbsolutePath());
    return Files.readString(p, StandardCharsets.UTF_8);
  }

  @Test
  void schemaCopiesAreByteForByteSynchronized() throws Exception {
    String rootContent = readRootSchema();
    String resourceContent = readResourceSchema();
    assertEquals(
        rootContent,
        resourceContent,
        "Both presets.schema.json copies must be byte-for-byte identical");
  }

  @Test
  void schemaIsValidJsonWithCorrectDefsKeyword() throws Exception {
    String content = readResourceSchema();
    JsonObject root = JsonParser.parseString(content).getAsJsonObject();

    assertNotNull(root.get("$schema"), "Schema must declare $schema");
    assertTrue(root.has("$defs"), "Schema definitions must use '$defs' keyword");
    assertFalse(root.has("defs"), "Schema definitions must NOT use bare 'defs' keyword");
  }

  /** Whoever uses a field that the schema does not know is told that it means nothing. */
  @Test
  void theSchemaKnowsEveryFieldThatIsRead() throws Exception {
    var defs =
        JsonParser.parseString(readResourceSchema()).getAsJsonObject().getAsJsonObject("$defs");
    var types =
        Map.ofEntries(
            Map.entry("chatPrompt", ChatPrompt.class),
            Map.entry("anvilPrompt", AnvilPrompt.class),
            Map.entry("playerUiPrompt", PlayerUiPrompt.class),
            Map.entry("serverUiPrompt", ServerUiPrompt.class),
            Map.entry("signPrompt", SignPrompt.class),
            Map.entry("dialogPrompt", DialogPrompt.class),
            Map.entry("confirmationPrompt", ConfirmationPrompt.class),
            Map.entry("itemPrompt", ItemPrompt.class),
            Map.entry("titleDisplay", TitleConfig.class),
            Map.entry("promptBehavior", PromptBehavior.class),
            Map.entry("cancelBehavior", CancelBehavior.class),
            Map.entry("anvilButton", AnvilButton.class),
            Map.entry("uiButton", UIButton.class),
            Map.entry("dialogTypeConfig", DialogTypeConfig.class),
            Map.entry("dialogRow", DialogRow.class),
            Map.entry("actionButton", ActionButtonConfig.class),
            Map.entry("postCommand", PostCommand.class),
            Map.entry("trustedPresetAction", TrustedPresetAction.class),
            Map.entry("approvalGate", ApprovalGateDefinition.class),
            Map.entry("conditionalPostCommand", ConditionalPostCommandDefinition.class));
    for (var type : types.entrySet()) {
      assertKnowsEveryField(defs.getAsJsonObject(type.getKey()), type.getValue());
    }
    var dialog = defs.getAsJsonObject("dialogPrompt").getAsJsonObject("properties");
    var base = dialog.getAsJsonObject("base");
    assertKnowsEveryField(base, DialogBaseConfig.class);
    var body = base.getAsJsonObject("properties").getAsJsonObject("body");
    assertKnowsEveryField(body.getAsJsonObject("items"), DialogBodyConfig.class);
  }

  private static void assertKnowsEveryField(JsonObject schema, Class<?> read) throws Exception {
    var known = schema.getAsJsonObject("properties").keySet();
    for (var component : read.getRecordComponents()) {
      if (component.getName().equals("inline")) continue; // never in a file
      var field = read.getDeclaredField(component.getName());
      var name = field.getAnnotation(SerializedName.class);
      assertTrue(
          known.contains(name == null ? field.getName() : name.value()),
          read.getSimpleName() + ": the schema has no " + field.getName());
    }
  }

  /** The schema has to allow nothing else either, or an editor would not mark a typo. */
  @Test
  void theSchemaAllowsNoOtherFields() throws Exception {
    var open = new ArrayList<String>();
    findOpenObjects(JsonParser.parseString(readResourceSchema()), "", open);
    assertEquals(List.of(), open);
  }

  private static void findOpenObjects(JsonElement schema, String path, List<String> open) {
    if (schema.isJsonArray()) {
      schema.getAsJsonArray().forEach(entry -> findOpenObjects(entry, path, open));
    }
    if (!schema.isJsonObject()) return;
    var rule = schema.getAsJsonObject();
    // A "then" only says more about fields that the object around it lists.
    boolean lists = rule.has("properties") && !path.endsWith("/then");
    if (lists && !rule.has("additionalProperties")) open.add(path);
    for (var entry : rule.entrySet()) {
      if (entry.getKey().equals("if")) continue; // only asks which case it is
      findOpenObjects(entry.getValue(), path + "/" + entry.getKey(), open);
    }
  }

  @Test
  void onlyAPlayerPromptAcceptsFollow() throws Exception {
    var defs =
        JsonParser.parseString(readResourceSchema()).getAsJsonObject().getAsJsonObject("$defs");
    var having =
        defs.entrySet().stream()
            .filter(def -> def.getValue().getAsJsonObject().has("properties"))
            .filter(
                def -> def.getValue().getAsJsonObject().getAsJsonObject("properties").has("follow"))
            .map(java.util.Map.Entry::getKey)
            .toList();
    assertEquals(List.of("playerUiPrompt"), having);
  }

  @Test
  void onlyActionEntriesAcceptAReturnValueInBothCopies() throws Exception {
    for (String content : List.of(readRootSchema(), readResourceSchema())) {
      var defs = JsonParser.parseString(content).getAsJsonObject().getAsJsonObject("$defs");
      assertTrue(defs.getAsJsonObject("actionButton").getAsJsonObject("properties").has("return"));
      var dialogButton = defs.getAsJsonObject("dialogButton");
      assertFalse(dialogButton.getAsJsonObject("properties").has("return"));
      assertFalse(dialogButton.get("additionalProperties").getAsBoolean());

      var refs = new java.util.HashMap<String, String>();
      for (var entry :
          defs.getAsJsonObject("dialogTypeConfig").getAsJsonObject("properties").entrySet()) {
        var value = entry.getValue().getAsJsonObject();
        if (value.has("$ref")) refs.put(entry.getKey(), value.get("$ref").getAsString());
        if (value.has("items")) {
          refs.put(entry.getKey(), value.getAsJsonObject("items").get("$ref").getAsString());
        }
      }
      assertEquals("#/$defs/actionButton", refs.get("actions"));
      assertEquals("#/$defs/dialogButton", refs.get("exit_action"));
      assertEquals("#/$defs/dialogButton", refs.get("confirm_action"));
      assertEquals("#/$defs/dialogButton", refs.get("cancel_action"));
    }
  }

  @Test
  void anvilPromptTextIsRequiredStringAllowingEmptyInBothCopies() throws Exception {
    for (String content : List.of(readRootSchema(), readResourceSchema())) {
      var defs = JsonParser.parseString(content).getAsJsonObject().getAsJsonObject("$defs");
      var anvil = defs.getAsJsonObject("anvilPrompt");
      var text = anvil.getAsJsonObject("properties").getAsJsonObject("prompt_text");
      assertEquals("string", text.get("type").getAsString());
      assertFalse(text.has("minLength"));
      assertTrue(
          anvil
              .getAsJsonArray("required")
              .contains(new com.google.gson.JsonPrimitive("prompt_text")));
      assertEquals(
          1,
          defs.getAsJsonObject("chatPrompt")
              .getAsJsonObject("properties")
              .getAsJsonObject("prompt_text")
              .get("minLength")
              .getAsInt());
    }
  }

  @Test
  void noAccidentalBareRefOrDefsInSchema() throws Exception {
    String content = readResourceSchema();
    JsonElement root = JsonParser.parseString(content);

    List<String> violations = new ArrayList<>();
    findBareRefOrDefsViolations(root, "", violations);

    assertTrue(violations.isEmpty(), "Found bare 'ref' or 'defs' in schema: " + violations);
  }

  private void findBareRefOrDefsViolations(
      JsonElement element, String path, List<String> violations) {
    if (element.isJsonObject()) {
      JsonObject obj = element.getAsJsonObject();
      for (var entry : obj.entrySet()) {
        String key = entry.getKey();
        String currentPath = path.isEmpty() ? key : path + "." + key;
        if ("ref".equals(key)) {
          violations.add(currentPath + " (should be '$ref')");
        }
        if ("defs".equals(key)) {
          violations.add(currentPath + " (should be '$defs')");
        }
        findBareRefOrDefsViolations(entry.getValue(), currentPath, violations);
      }
    } else if (element.isJsonArray()) {
      JsonArray arr = element.getAsJsonArray();
      for (int i = 0; i < arr.size(); i++) {
        findBareRefOrDefsViolations(arr.get(i), path + "[" + i + "]", violations);
      }
    }
  }

  @Test
  void allSchemaReferencesResolveToDefs() throws Exception {
    String content = readResourceSchema();
    JsonObject root = JsonParser.parseString(content).getAsJsonObject();
    JsonObject defs = root.getAsJsonObject("$defs");
    assertNotNull(defs, "Must have $defs");

    Set<String> definedKeys = defs.keySet();
    List<String> refs = new ArrayList<>();
    collectRefs(root, refs);

    assertFalse(refs.isEmpty(), "Schema should contain $ref pointers");
    for (String ref : refs) {
      assertTrue(ref.startsWith("#/$defs/"), "Ref should target #/$defs/..., got: " + ref);
      String target = ref.substring("#/$defs/".length());
      assertTrue(
          definedKeys.contains(target),
          "Unresolved reference: " + ref + " (available: " + definedKeys + ")");
    }
  }

  private void collectRefs(JsonElement element, List<String> refs) {
    if (element.isJsonObject()) {
      JsonObject obj = element.getAsJsonObject();
      if (obj.has("$ref")) {
        refs.add(obj.get("$ref").getAsString());
      }
      for (var entry : obj.entrySet()) {
        collectRefs(entry.getValue(), refs);
      }
    } else if (element.isJsonArray()) {
      for (JsonElement item : element.getAsJsonArray()) {
        collectRefs(item, refs);
      }
    }
  }

  @Test
  void rootArraysHaveMaxItemsBounds() throws Exception {
    String content = readResourceSchema();
    JsonObject root = JsonParser.parseString(content).getAsJsonObject();
    JsonObject props = root.getAsJsonObject("properties");

    for (String arrayName :
        List.of("prompts", "post_commands", "approval_gates", "conditional_post_commands")) {
      assertTrue(props.has(arrayName), "Root schema must have property: " + arrayName);
      JsonObject arrProp = props.getAsJsonObject(arrayName);
      assertEquals("array", arrProp.get("type").getAsString());
      assertEquals(256, arrProp.get("maxItems").getAsInt(), arrayName + " must have maxItems: 256");
    }
  }

  @Test
  void approvalGateSchemaDefinitions() throws Exception {
    String content = readResourceSchema();
    JsonObject root = JsonParser.parseString(content).getAsJsonObject();
    JsonObject defs = root.getAsJsonObject("$defs");
    JsonObject gate = defs.getAsJsonObject("approvalGate");
    assertNotNull(gate);

    JsonObject props = gate.getAsJsonObject("properties");
    assertEquals("^[a-z0-9_.-]{1,64}$", props.getAsJsonObject("id").get("pattern").getAsString());
    assertEquals(1, props.getAsJsonObject("target").get("minLength").getAsInt());
    assertEquals(1024, props.getAsJsonObject("target").get("maxLength").getAsInt());
    assertEquals(1, props.getAsJsonObject("message").get("minLength").getAsInt());
    assertEquals(1024, props.getAsJsonObject("message").get("maxLength").getAsInt());
    assertEquals(1, props.getAsJsonObject("timeout").get("minimum").getAsInt());
    assertEquals(3600, props.getAsJsonObject("timeout").get("maximum").getAsInt());
    assertEquals(30, props.getAsJsonObject("timeout").get("default").getAsInt());

    JsonObject onDeny = props.getAsJsonObject("on_deny");
    assertNotNull(onDeny);
    JsonArray delayEnum =
        onDeny.getAsJsonObject("properties").getAsJsonObject("delay_ticks").getAsJsonArray("enum");
    assertEquals(1, delayEnum.size());
    assertEquals(0, delayEnum.get(0).getAsInt());
  }

  @Test
  void conditionalPostCommandSchemaDefinitions() throws Exception {
    String content = readResourceSchema();
    JsonObject root = JsonParser.parseString(content).getAsJsonObject();
    JsonObject defs = root.getAsJsonObject("$defs");
    JsonObject cmd = defs.getAsJsonObject("conditionalPostCommand");
    assertNotNull(cmd);

    JsonObject props = cmd.getAsJsonObject("properties");
    assertEquals("^[a-z0-9_.-]{1,64}$", props.getAsJsonObject("id").get("pattern").getAsString());
    assertEquals(1, props.getAsJsonObject("condition").get("minLength").getAsInt());
    assertEquals(1024, props.getAsJsonObject("condition").get("maxLength").getAsInt());
    assertEquals(
        "#/$defs/trustedPresetAction", props.getAsJsonObject("if_true").get("$ref").getAsString());
    assertEquals(
        "#/$defs/trustedPresetAction", props.getAsJsonObject("if_false").get("$ref").getAsString());

    assertTrue(
        cmd.has("anyOf"),
        "conditionalPostCommand must have anyOf constraint for branch requirement");
  }

  @Test
  void trustedPresetActionSchemaDefinitions() throws Exception {
    String content = readResourceSchema();
    JsonObject root = JsonParser.parseString(content).getAsJsonObject();
    JsonObject defs = root.getAsJsonObject("$defs");
    JsonObject action = defs.getAsJsonObject("trustedPresetAction");
    assertNotNull(action);

    JsonObject props = action.getAsJsonObject("properties");
    assertEquals(1, props.getAsJsonObject("command").get("minLength").getAsInt());
    assertEquals(1024, props.getAsJsonObject("command").get("maxLength").getAsInt());
    assertEquals(0, props.getAsJsonObject("delay_ticks").get("minimum").getAsInt());
    assertEquals(72000, props.getAsJsonObject("delay_ticks").get("maximum").getAsInt());
  }

  @Test
  void everyConsoleCapableActionDeclaresABooleanAllowArgsDefaultingToFalse() throws Exception {
    for (String content : List.of(readResourceSchema(), readRootSchema())) {
      JsonObject defs = JsonParser.parseString(content).getAsJsonObject().getAsJsonObject("$defs");
      var actions =
          List.of(
              defs.getAsJsonObject("postCommand"),
              defs.getAsJsonObject("trustedPresetAction"),
              defs.getAsJsonObject("approvalGate")
                  .getAsJsonObject("properties")
                  .getAsJsonObject("on_deny"));
      for (JsonObject action : actions) {
        JsonObject allowArgs = action.getAsJsonObject("properties").getAsJsonObject("allow_args");
        assertNotNull(allowArgs, action.toString());
        assertEquals("boolean", allowArgs.get("type").getAsString());
        assertFalse(allowArgs.get("default").getAsBoolean());
      }
    }
  }

  @Test
  void legacyPostCommandDelayBoundsInSchema() throws Exception {
    String content = readResourceSchema();
    JsonObject root = JsonParser.parseString(content).getAsJsonObject();
    JsonObject defs = root.getAsJsonObject("$defs");
    JsonObject postCmd = defs.getAsJsonObject("postCommand");
    assertNotNull(postCmd, "Schema must contain postCommand definition in $defs");

    JsonObject props = postCmd.getAsJsonObject("properties");
    JsonObject delay = props.getAsJsonObject("delay_ticks");
    assertNotNull(delay, "Legacy postCommand must define delay_ticks property");
    assertEquals("integer", delay.get("type").getAsString());
    assertEquals(0, delay.get("minimum").getAsInt(), "delay_ticks minimum must be 0");
    assertEquals(72000, delay.get("maximum").getAsInt(), "delay_ticks maximum must be 72000");
    assertEquals(0, delay.get("default").getAsInt(), "delay_ticks default must be 0");
  }

  @Test
  void confirmationModePatternMatchesMixedCaseVariantsAndRejectsInvalid() throws Exception {
    String content = readResourceSchema();
    JsonObject root = JsonParser.parseString(content).getAsJsonObject();
    JsonObject defs = root.getAsJsonObject("$defs");
    JsonObject confPrompt = defs.getAsJsonObject("confirmationPrompt");
    JsonObject modeProp = confPrompt.getAsJsonObject("properties").getAsJsonObject("mode");
    String patternStr = modeProp.get("pattern").getAsString();

    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(patternStr);

    // Accepted case variations
    List<String> validModes =
        List.of(
            "gui", "chat", "dialog", "GUI", "CHAT", "DIALOG", "Gui", "Chat", "Dialog", "gUi",
            "cHaT", "dIaLoG");
    for (String m : validModes) {
      assertTrue(pattern.matcher(m).matches(), "Pattern should match mode: " + m);
    }

    // Rejected invalid modes
    List<String> invalidModes =
        List.of("invalid", "unknown", "telepathy", "", "gui1", "dialogs", "chat_mode");
    for (String m : invalidModes) {
      assertFalse(pattern.matcher(m).matches(), "Pattern should reject mode: " + m);
    }
  }

  @Test
  void confirmationTimeoutPropertyHasValidBoundsInSchema() throws Exception {
    String content = readResourceSchema();
    JsonObject root = JsonParser.parseString(content).getAsJsonObject();
    JsonObject defs = root.getAsJsonObject("$defs");
    JsonObject confPrompt = defs.getAsJsonObject("confirmationPrompt");
    JsonObject timeoutProp = confPrompt.getAsJsonObject("properties").getAsJsonObject("timeout");

    assertNotNull(timeoutProp, "Schema must contain 'timeout' property for confirmationPrompt");
    assertEquals("integer", timeoutProp.get("type").getAsString());
    assertEquals(1, timeoutProp.get("minimum").getAsInt());
    assertEquals(3600, timeoutProp.get("maximum").getAsInt());
  }

  @Test
  void itemModelPropertyIsOptionalWithSharedDefOnButtonsAndDialogBody() throws Exception {
    String content = readResourceSchema();
    JsonObject defs = JsonParser.parseString(content).getAsJsonObject().getAsJsonObject("$defs");

    JsonObject itemModelDef = defs.getAsJsonObject("itemModel");
    assertNotNull(itemModelDef, "$defs must define shared 'itemModel'");
    assertEquals("string", itemModelDef.get("type").getAsString());
    assertEquals(
        dev.cyr1en.promptui.ItemModelUtil.KEY_PATTERN.pattern(),
        itemModelDef.get("pattern").getAsString());
    assertEquals(
        dev.cyr1en.promptui.ItemModelUtil.MAX_KEY_LENGTH, itemModelDef.get("maxLength").getAsInt());

    for (String defName : List.of("uiButton", "anvilButton")) {
      JsonObject def = defs.getAsJsonObject(defName);
      JsonObject prop = def.getAsJsonObject("properties").getAsJsonObject("item_model");
      assertNotNull(prop, defName + " must define optional item_model");
      assertEquals("#/$defs/itemModel", prop.get("$ref").getAsString());
      assertFalse(
          def.getAsJsonArray("required").contains(new com.google.gson.JsonPrimitive("item_model")),
          defName + " must keep item_model optional");
    }

    JsonObject bodyItemProps =
        defs.getAsJsonObject("dialogPrompt")
            .getAsJsonObject("properties")
            .getAsJsonObject("base")
            .getAsJsonObject("properties")
            .getAsJsonObject("body")
            .getAsJsonObject("items")
            .getAsJsonObject("properties");
    JsonObject bodyModel = bodyItemProps.getAsJsonObject("item_model");
    assertNotNull(bodyModel, "dialogPrompt base.body items must define optional item_model");
    assertEquals("#/$defs/itemModel", bodyModel.get("$ref").getAsString());
  }

  @Test
  void theSchemaAcceptsEveryKeyOfAServerPromptAndNoOther() throws Exception {
    var defs =
        JsonParser.parseString(readResourceSchema()).getAsJsonObject().getAsJsonObject("$defs");
    var keys = new java.util.HashSet<String>();
    for (var component : ServerUiPrompt.class.getRecordComponents()) {
      var field = ServerUiPrompt.class.getDeclaredField(component.getName());
      var name = field.getAnnotation(com.google.gson.annotations.SerializedName.class);
      keys.add(name == null ? component.getName() : name.value());
    }
    // Only the code says whether a prompt came from a tag.
    keys.remove("inline");
    assertEquals(
        keys, defs.getAsJsonObject("serverUiPrompt").getAsJsonObject("properties").keySet());

    var types =
        defs.getAsJsonObject("dialogRow")
            .getAsJsonObject("properties")
            .getAsJsonObject("input_type")
            .getAsJsonArray("enum");
    var known = new JsonArray();
    for (var type : InputType.values()) known.add(PresetGson.presetGson().toJsonTree(type));
    assertEquals(known, types);
  }
}

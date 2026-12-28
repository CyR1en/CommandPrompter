package dev.cyr1en.promptpaper.preset;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import dev.cyr1en.promptcore.ConfirmationMode;
import dev.cyr1en.promptcore.ItemOutputFormat;
import dev.cyr1en.promptcore.ItemSource;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import java.util.Locale;

/**
 * Factory methods for the Gson instances used to parse {@code presets.json}.
 *
 * <p>The central piece is {@link #presetGson()}, which knows how to deserialize the {@code
 * type}-discriminated {@link PromptDefinition} hierarchy as well as approval gates, conditional
 * post-commands, and trusted preset actions.
 */
public final class PresetGson {

  private PresetGson() {}

  static int readInteger(JsonElement value, String field) {
    if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
      throw new IllegalArgumentException(field + " must be an integer");
    }
    try {
      return value.getAsBigDecimal().intValueExact();
    } catch (ArithmeticException | NumberFormatException e) {
      throw new IllegalArgumentException(field + " must be a 32-bit integer", e);
    }
  }

  static boolean readBoolean(JsonElement value, String field) {
    if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
      throw new IllegalArgumentException(field + " must be true or false, got: " + value);
    }
    return value.getAsBoolean();
  }

  /**
   * Build a {@link Gson} instance configured with deserializers for all preset definitions using
   * default template syntax.
   */
  public static Gson presetGson() {
    return presetGson(TemplateSyntax.DEFAULT);
  }

  /**
   * Build a {@link Gson} instance configured with deserializers for all preset definitions using
   * the specified template syntax.
   */
  public static Gson presetGson(TemplateSyntax syntax) {
    TemplateSyntax effectiveSyntax = syntax != null ? syntax : TemplateSyntax.DEFAULT;
    return new GsonBuilder()
        .registerTypeAdapter(
            DialogTypeConfig.class,
            (JsonSerializer<DialogTypeConfig>)
                (src, type, context) -> {
                  var obj = new com.google.gson.JsonObject();
                  obj.add("type", context.serialize(src.type()));
                  if (src.columns() != null) obj.addProperty("columns", src.columns());
                  if (src.maxButtons() != null) obj.addProperty("max_buttons", src.maxButtons());
                  if (src.actionsSource() != null)
                    obj.add("actions_source", context.serialize(src.actionsSource()));
                  else if (src.type() == DialogType.MULTI_ACTION)
                    obj.add("actions", context.serialize(src.actions()));
                  if (src.exitAction() != null)
                    obj.add("exit_action", context.serialize(src.exitAction()));
                  if (src.confirmAction() != null)
                    obj.add("confirm_action", context.serialize(src.confirmAction()));
                  if (src.cancelAction() != null)
                    obj.add("cancel_action", context.serialize(src.cancelAction()));
                  return obj;
                })
        .registerTypeAdapter(PromptDefinition.class, new PromptDefinitionDeserializer())
        .registerTypeAdapter(
            ConfirmationMode.class,
            (JsonDeserializer<ConfirmationMode>)
                (json, typeOfT, context) -> {
                  if (json == null || json.isJsonNull()) return ConfirmationMode.GUI;
                  if (!json.isJsonPrimitive() || !json.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("Confirmation mode must be a string");
                  }
                  try {
                    return ConfirmationMode.valueOf(json.getAsString().toUpperCase(Locale.ROOT));
                  } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(
                        "Unknown confirmation mode: " + json.getAsString(), e);
                  }
                })
        .registerTypeAdapter(
            ConfirmationMode.class,
            (JsonSerializer<ConfirmationMode>)
                (src, typeOfSrc, context) -> new JsonPrimitive(src.name().toLowerCase(Locale.ROOT)))
        .registerTypeAdapter(
            ItemSource.class,
            (JsonDeserializer<ItemSource>)
                (json, typeOfT, context) -> {
                  if (json == null || json.isJsonNull()) return ItemSource.INVENTORY;
                  if (!json.isJsonPrimitive() || !json.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("Item source must be a string");
                  }
                  return ItemSource.fromAlias(json.getAsString());
                })
        .registerTypeAdapter(
            ItemSource.class,
            (JsonSerializer<ItemSource>)
                (src, typeOfSrc, context) -> new JsonPrimitive(src.name().toLowerCase(Locale.ROOT)))
        .registerTypeAdapter(
            ItemOutputFormat.class,
            (JsonDeserializer<ItemOutputFormat>)
                (json, typeOfT, context) -> {
                  if (json == null || json.isJsonNull()) return ItemOutputFormat.KEY;
                  if (!json.isJsonPrimitive() || !json.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("Item output format must be a string");
                  }
                  return ItemOutputFormat.fromAlias(json.getAsString());
                })
        .registerTypeAdapter(
            ItemOutputFormat.class,
            (JsonSerializer<ItemOutputFormat>)
                (src, typeOfSrc, context) -> new JsonPrimitive(src.name().toLowerCase(Locale.ROOT)))
        .registerTypeAdapter(
            RunOn.class,
            (JsonDeserializer<RunOn>) (json, typeOfT, context) -> RunOn.parse(json.getAsString()))
        .registerTypeAdapter(
            RunOn.class,
            (JsonSerializer<RunOn>) (src, typeOfSrc, context) -> new JsonPrimitive(src.toString()))
        .registerTypeAdapter(SelfApprovalPolicy.class, new SelfApprovalPolicyDeserializer())
        .registerTypeAdapter(
            TrustedPresetAction.class, new TrustedPresetActionDeserializer(effectiveSyntax))
        .registerTypeAdapter(
            ApprovalGateDefinition.class, new ApprovalGateDefinitionDeserializer(effectiveSyntax))
        .registerTypeAdapter(
            ConditionalPostCommandDefinition.class,
            new ConditionalPostCommandDefinitionDeserializer(effectiveSyntax))
        // Whether a definition came from an inline tag is never read from or written to JSON.
        .setExclusionStrategies(
            new com.google.gson.ExclusionStrategy() {
              @Override
              public boolean shouldSkipField(com.google.gson.FieldAttributes field) {
                return field.getName().equals("inline")
                    && PromptDefinition.class.isAssignableFrom(field.getDeclaringClass());
              }

              @Override
              public boolean shouldSkipClass(Class<?> type) {
                return false;
              }
            })
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create();
  }
}

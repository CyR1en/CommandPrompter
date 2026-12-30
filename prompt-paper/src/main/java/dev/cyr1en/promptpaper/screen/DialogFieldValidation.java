package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.PromptDefinition;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.ComponentUtil;
import java.util.List;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;

/**
 * Additional validators aligned with the answers a dialog actually submits, excluding layout rows.
 */
final class DialogFieldValidation {
  // Placeholder identifiers cannot contain spaces, but parameters after the underscore can.
  private static final Pattern PLACEHOLDER =
      Pattern.compile("%[\\p{L}\\p{N}][^\\s%_]*(?:_[^%]*)?%");

  private record Field(String label, String alias) {}

  private final List<Field> fields;
  private final String blockAlias;

  DialogFieldValidation(PromptTag tag, PromptDefinition preset) {
    blockAlias = tag.validatorAlias();
    if (preset instanceof DialogPrompt dialog) {
      fields =
          dialog.renderedInputs().stream()
              .map(row -> new Field(row.label(), row.validatorAlias()))
              .toList();
    } else if (tag.isCompound()) {
      fields =
          ScreenManager.answerBearingTags(tag).stream()
              .map(row -> new Field(row.displayText(), row.validatorAlias()))
              .toList();
    } else {
      fields = List.of();
    }
  }

  /** Buttons and tab-completion entries have one answer but no input rows. */
  boolean acceptsCount(int count) {
    return fields.isEmpty() || fields.size() == count;
  }

  /** The validator of one field, or null. */
  String alias(int index) {
    return fields.isEmpty() ? null : fields.get(index).alias();
  }

  /** A null answer means the shared check already reported its reason. Identify the row too. */
  boolean validate(
      CommandPrompter plugin, Player player, int index, String answer, NetworkNames names) {
    var snapshot = plugin.getConfigLoader().snapshot();
    if (answer == null) {
      if (fields.size() > 1) player.sendMessage(fieldError(snapshot.i18n(), player, index));
      return false;
    }
    if (fields.isEmpty()) return true;
    var field = fields.get(index);
    if (field.alias() == null || field.alias().equals(blockAlias)) return true;

    var validator = names.bind(snapshot.validators(), field.alias(), player, plugin);
    if (validator.validate(answer)) return true;

    var error = fieldError(snapshot.i18n(), player, index);
    var detail = validator.messageOnFail();
    if (detail != null && !detail.isBlank()) {
      var expanded = PapiTextUtil.expandForPlayer(plugin, player, detail);
      if (!expanded.isBlank()) error = error.appendSpace().append(ComponentUtil.mini(expanded));
    }
    player.sendMessage(error);
    return false;
  }

  private Component fieldError(PaperI18n i18n, Player player, int index) {
    var error =
        i18n.get(
            "validation.dialog_field",
            player,
            Placeholder.of("index", Integer.toString(index + 1)));
    // The session keeps the raw label. Never re-expand player text or show unresolved tokens.
    var rawLabel = fields.get(index).label();
    if (PLACEHOLDER.matcher(rawLabel).find()) return error;
    var label = PlainTextComponentSerializer.plainText().serialize(ComponentUtil.mini(rawLabel));
    return label.isBlank() ? error : error.append(Component.text(" (" + label + ")"));
  }
}

package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.PromptDefinition;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.ComponentUtil;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;

/**
 * Additional validators aligned with the answers a dialog actually submits, excluding layout rows.
 */
final class DialogFieldValidation {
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

  /** The block check has already normalized the answer and applied any inherited validator. */
  boolean validate(CommandPrompter plugin, Player player, int index, String answer) {
    if (fields.isEmpty()) return true;
    var field = fields.get(index);
    if (field.alias() == null || field.alias().equals(blockAlias)) return true;

    var loader = plugin.getConfigLoader();
    var validator = loader.getPromptConfig().getInputValidator(field.alias(), player, plugin);
    if (validator.validate(answer)) return true;

    var error =
        loader
            .getI18n()
            .get(
                "validation.dialog_field",
                player,
                Placeholder.of("index", Integer.toString(index + 1)));
    // A label can be player-authored. Never interpolate it into a MiniMessage or PAPI template.
    var label =
        PlainTextComponentSerializer.plainText().serialize(ComponentUtil.mini(field.label()));
    if (!label.isBlank()) error = error.append(Component.text(" (" + label + ")"));
    var detail = validator.messageOnFail();
    if (detail != null && !detail.isBlank()) {
      var expanded = PapiTextUtil.expandForPlayer(plugin, player, detail);
      if (!expanded.isBlank()) error = error.appendSpace().append(ComponentUtil.mini(expanded));
    }
    player.sendMessage(error);
    return false;
  }
}

package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.entity.Player;
import org.geysermc.floodgate.api.FloodgateApi;

/**
 * {@link BedrockFormProvider} backed by the Floodgate API. Referenced only from {@link
 * FloodgateHook#activate} so {@code org.geysermc.*} classes never load without Floodgate present.
 */
final class FloodgateFormProvider implements BedrockFormProvider {

  private final Supplier<FloodgateApi> apiSupplier;

  FloodgateFormProvider() {
    this(FloodgateApi::getInstance);
  }

  FloodgateFormProvider(Supplier<FloodgateApi> apiSupplier) {
    this.apiSupplier = apiSupplier;
  }

  @Override
  public boolean supports(Player player) {
    var api = api();
    return player != null && api != null && api.isFloodgatePlayer(player.getUniqueId());
  }

  @Override
  public boolean sendTextInputForm(
      Player player, TextInputForm form, Consumer<String> onSubmit, Runnable onClose) {
    var api = api();
    if (player == null || api == null || !api.isFloodgatePlayer(player.getUniqueId())) {
      return false;
    }
    var customForm = CumulusForms.buildTextInputForm(form, onSubmit, onClose);
    return api.sendForm(player.getUniqueId(), customForm);
  }

  @Override
  public void closeForm(Player player) {
    var api = api();
    if (player == null || api == null || !api.isFloodgatePlayer(player.getUniqueId())) {
      return;
    }
    api.closeForm(player.getUniqueId());
  }

  private FloodgateApi api() {
    try {
      return apiSupplier.get();
    } catch (RuntimeException | LinkageError e) {
      return null;
    }
  }
}

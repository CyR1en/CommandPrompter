package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.entity.Player;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.connection.GeyserConnection;

/**
 * {@link BedrockFormProvider} backed by the Geyser-Spigot API. Referenced only from {@link
 * GeyserHook#activate} so {@code org.geysermc.*} classes never load without Geyser present.
 */
final class GeyserFormProvider implements BedrockFormProvider {

  private final Supplier<GeyserApi> apiSupplier;

  GeyserFormProvider() {
    this(GeyserApi::api);
  }

  GeyserFormProvider(Supplier<GeyserApi> apiSupplier) {
    this.apiSupplier = apiSupplier;
  }

  @Override
  public boolean supports(Player player) {
    return player != null && connection(player) != null;
  }

  @Override
  public boolean sendTextInputForm(
      Player player, TextInputForm form, Consumer<String> onSubmit, Runnable onClose) {
    var connection = connection(player);
    if (connection == null) return false;
    var customForm = CumulusForms.buildTextInputForm(form, onSubmit, onClose);
    return connection.sendForm(customForm);
  }

  @Override
  public void closeForm(Player player) {
    var connection = connection(player);
    if (connection != null) {
      connection.closeForm();
    }
  }

  private GeyserConnection connection(Player player) {
    if (player == null) return null;
    GeyserApi api;
    try {
      api = apiSupplier.get();
    } catch (RuntimeException | LinkageError e) {
      return null;
    }
    if (api == null) return null;
    return api.connectionByUuid(player.getUniqueId());
  }
}

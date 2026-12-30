package dev.cyr1en.promptpaper.screen.confirmation;

import dev.cyr1en.promptcore.ConfirmationMode;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.session.PromptSession;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.factory.MaterialMapper;
import dev.cyr1en.promptpaper.preset.ConfirmationPrompt;
import dev.cyr1en.promptpaper.screen.dialog.DialogLifecycle;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.util.BedrockUtil;
import java.util.List;
import java.util.function.Consumer;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Builds confirmation screens and their ordered dialog/GUI/chat fallback views. */
public final class ConfirmationScreenFactory {

  private ConfirmationScreenFactory() {}

  /**
   * The ordered views a confirmation tries, falling back to the next when one cannot open.
   *
   * <ul>
   *   <li>{@code DIALOG} → dialog, GUI, chat
   *   <li>{@code GUI} → GUI, chat
   *   <li>{@code CHAT} → chat; for a Bedrock player GUI, then chat, because Bedrock clients cannot
   *       click the chat view's buttons
   * </ul>
   *
   * @param bedrock whether the player is a Bedrock player (through Geyser or Floodgate)
   */
  static List<ConfirmationView> fallbackChain(
      ConfirmationMode mode,
      boolean bedrock,
      ConfirmationView dialogView,
      ConfirmationView guiView,
      ConfirmationView chatView) {
    return switch (mode) {
      case DIALOG -> List.of(dialogView, guiView, chatView);
      case GUI -> List.of(guiView, chatView);
      case CHAT -> bedrock ? List.of(guiView, chatView) : List.of(chatView);
    };
  }

  public static ConfirmationPromptScreen create(
      CommandPrompter plugin,
      MaterialMapper materialMapper,
      Player player,
      ConfirmationPrompt confirmation) {
    var promptConfig = plugin.getConfigLoader().getPromptConfig();
    var screenConfig = promptConfig != null ? promptConfig.confirmationConfig() : null;
    var defaultMode =
        screenConfig != null && screenConfig.defaultMode() != null
            ? screenConfig.defaultMode()
            : ConfirmationMode.GUI;
    var mode = confirmation.mode() != null ? confirmation.mode() : defaultMode;
    var sessionOpt =
        plugin.getEngine() != null
            ? plugin.getEngine().getSession(player)
            : java.util.Optional.<PromptSession>empty();
    var config = plugin.getConfigLoader().getConfig();
    int timeoutSeconds =
        sessionOpt
            .flatMap(PromptSession::currentPrompt)
            .map(PromptTag::timeout)
            .orElseGet(
                () -> {
                  if (confirmation.behavior() != null
                      && confirmation.behavior().timeout() != null) {
                    return confirmation.behavior().timeout();
                  }
                  if (confirmation.timeout() != null) return confirmation.timeout();
                  return config != null ? config.promptTimeout() : 60;
                });
    var responseLifetime = DialogLifecycle.responseLifetime(timeoutSeconds);

    var configTitle =
        confirmation.title() == null && screenConfig != null
            ? PapiTextUtil.expandForPlayer(plugin, player, screenConfig.guiTitle())
            : null;
    var configConfirm =
        confirmation.confirmText() == null && screenConfig != null
            ? PapiTextUtil.expandForPlayer(plugin, player, screenConfig.defaultConfirmLabel())
            : null;
    var configCancel =
        confirmation.cancelText() == null && screenConfig != null
            ? PapiTextUtil.expandForPlayer(plugin, player, screenConfig.defaultCancelLabel())
            : null;
    var dialogTitle =
        confirmation.title() != null
            ? ComponentUtil.mini(confirmation.title())
            : (configTitle != null
                ? ComponentUtil.mini(configTitle)
                : org.bukkit.Bukkit.getServer() != null
                    ? ComponentUtil.mini("Confirmation")
                    : null);
    var dialogBody = ComponentUtil.mini(confirmation.promptText());
    var dialogConfirm =
        confirmation.confirmText() != null
            ? ComponentUtil.mini(confirmation.confirmText())
            : (configConfirm != null
                ? ComponentUtil.mini(configConfirm)
                : ComponentUtil.mini("Confirm"));
    var dialogCancel =
        confirmation.cancelText() != null
            ? ComponentUtil.mini(confirmation.cancelText())
            : (configCancel != null
                ? ComponentUtil.mini(configCancel)
                : ComponentUtil.mini("Cancel"));
    boolean closeInventoryOnOpen =
        promptConfig == null
            || promptConfig.dialogConfig() == null
            || promptConfig.dialogConfig().closeInventoryOnOpen();
    var dialogView =
        new ConfirmationDialogView(
            plugin,
            player,
            dialogTitle,
            dialogBody,
            dialogConfirm,
            null,
            dialogCancel,
            null,
            null,
            responseLifetime,
            closeInventoryOnOpen);

    ConfirmationGuiConfig guiConfig;
    if (screenConfig != null) {
      var guiTitle =
          confirmation.title() != null
              ? ComponentUtil.mini(confirmation.title())
              : (configTitle != null
                  ? ComponentUtil.mini(configTitle)
                  : ComponentUtil.mini("<dark_gray>Confirmation</dark_gray>"));
      var confirmMat =
          materialMapper.resolveOrDefault(
              screenConfig.confirmItem().material(), "confirmation gui confirm_item");
      var confirmName =
          ComponentUtil.mini(
              confirmation.confirmText() != null
                  ? confirmation.confirmText()
                  : (screenConfig.confirmItem().name() != null
                      ? PapiTextUtil.expandForPlayer(
                          plugin, player, screenConfig.confirmItem().name())
                      : configConfirm));
      var cancelMat =
          materialMapper.resolveOrDefault(
              screenConfig.cancelItem().material(), "confirmation gui cancel_item");
      var cancelName =
          ComponentUtil.mini(
              confirmation.cancelText() != null
                  ? confirmation.cancelText()
                  : (screenConfig.cancelItem().name() != null
                      ? PapiTextUtil.expandForPlayer(
                          plugin, player, screenConfig.cancelItem().name())
                      : configCancel));
      var infoMat =
          materialMapper.resolveOrDefault(
              screenConfig.infoItem().material(), "confirmation gui info_item");
      var infoName =
          ComponentUtil.mini(
              screenConfig.infoItem().name() != null
                  ? PapiTextUtil.expandForPlayer(plugin, player, screenConfig.infoItem().name())
                  : "<yellow><bold>Information</bold></yellow>");
      var infoLore =
          confirmation.promptText() != null
              ? List.of(ComponentUtil.mini(confirmation.promptText()))
              : List.<net.kyori.adventure.text.Component>of();

      Consumer<String> warn =
          msg -> {
            if (plugin.getPluginLogger() != null) plugin.getPluginLogger().warn(msg);
          };
      var builder =
          ConfirmationGuiConfig.builder()
              .title(guiTitle)
              .confirmSlot(screenConfig.confirmItem().slot())
              .confirmItem(confirmMat, confirmName, screenConfig.confirmItem().itemModel(), warn)
              .declineSlot(screenConfig.cancelItem().slot())
              .declineItem(cancelMat, cancelName, screenConfig.cancelItem().itemModel(), warn)
              .infoSlot(screenConfig.infoItem().slot())
              .infoItem(infoMat, infoName, infoLore, screenConfig.infoItem().itemModel(), warn);
      if (screenConfig.fillerItemModel() != null && !screenConfig.fillerItemModel().isBlank()) {
        builder.fillerMaterial(
            Material.GRAY_STAINED_GLASS_PANE, screenConfig.fillerItemModel(), warn);
      }
      guiConfig = builder.build();
    } else {
      guiConfig =
          ConfirmationGuiConfig.builder()
              .title(
                  confirmation.title() != null
                      ? ComponentUtil.mini(confirmation.title())
                      : ComponentUtil.mini("<dark_gray>Confirmation</dark_gray>"))
              .infoMessage(ComponentUtil.mini(confirmation.promptText()))
              .build();
    }
    var guiView = new ConfirmationGuiView(plugin, player, guiConfig);

    var chatPrompt = ComponentUtil.mini(confirmation.promptText());
    var chatConfirm =
        confirmation.confirmText() != null
            ? ComponentUtil.mini(confirmation.confirmText())
            : (configConfirm != null
                ? ComponentUtil.mini(configConfirm)
                : ConfirmationChatView.DEFAULT_CONFIRM_LABEL);
    var chatCancel =
        confirmation.cancelText() != null
            ? ComponentUtil.mini(confirmation.cancelText())
            : (configCancel != null
                ? ComponentUtil.mini(configCancel)
                : ConfirmationChatView.DEFAULT_CANCEL_LABEL);

    long incarnation = sessionOpt.map(PromptSession::incarnation).orElse(0L);
    long generation = sessionOpt.map(PromptSession::generation).orElse(0L);
    int promptIndex = sessionOpt.map(PromptSession::currentIndex).orElse(0);

    var registry =
        plugin.getNonceRegistry() != null ? plugin.getNonceRegistry() : new NonceResponseRegistry();
    var chatView =
        new ConfirmationChatView(
            plugin,
            player,
            chatPrompt,
            chatConfirm,
            chatCancel,
            registry,
            incarnation,
            generation,
            promptIndex,
            // With the timeout disabled the prompt never expires, so neither may its buttons.
            timeoutSeconds > 0 ? responseLifetime : NonceResponseRegistry.NO_EXPIRY);

    var fallbackChain =
        fallbackChain(mode, BedrockUtil.isBedrockPlayer(player), dialogView, guiView, chatView);

    var soundKey =
        confirmation.sound() != null
            ? confirmation.sound()
            : screenConfig != null ? screenConfig.sound() : null;
    Runnable soundAction =
        soundKey != null && !soundKey.isBlank()
            ? () ->
                player
                    .getScheduler()
                    .run(
                        plugin,
                        task -> {
                          try {
                            var sound =
                                net.kyori.adventure.sound.Sound.sound(
                                    net.kyori.adventure.key.Key.key(soundKey),
                                    net.kyori.adventure.sound.Sound.Source.MASTER,
                                    1.0f,
                                    1.0f);
                            player.playSound(sound);
                          } catch (Throwable t) {
                            plugin
                                .getPluginLogger()
                                .warn("Invalid confirmation sound key: " + soundKey);
                          }
                        },
                        null)
            : null;

    boolean valueMode = confirmation.valueMode();
    String confirmValue = valueMode ? "true" : ConfirmationPromptScreen.DEFAULT_CONFIRM_VALUE;
    String declineValue = valueMode ? "false" : ConfirmationPromptScreen.DEFAULT_DECLINE_VALUE;
    return new ConfirmationPromptScreen(
        fallbackChain,
        confirmValue,
        declineValue,
        !valueMode,
        soundAction,
        valueMode,
        timeoutSeconds);
  }
}

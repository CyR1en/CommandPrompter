package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.AnvilInputScreen;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ItemModelUtil;
import dev.cyr1en.promptui.ScreenProvider;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.util.BedrockUtil;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceConfigurationError;
import org.bukkit.entity.Player;

/**
 * Prompt screen that presents an anvil GUI for text input, falling back to chat if no NMS provider
 * is available.
 */
public class AnvilPromptScreen extends AbstractWrapperPromptScreen {

  private final dev.cyr1en.promptpaper.preset.AnvilPrompt anvilPrompt;
  private final List<ScreenProvider> providers;
  private final Object lifecycleLock = new Object();
  private boolean closed;

  public AnvilPromptScreen(
      CommandPrompter plugin,
      Player player,
      dev.cyr1en.promptpaper.preset.AnvilPrompt anvilPrompt,
      List<ScreenProvider> providers) {
    super(plugin, player, anvilPrompt.promptText());
    this.anvilPrompt = anvilPrompt;
    this.providers = providers;
  }

  /**
   * Prefers a native Bedrock CustomForm when {@code Geyser-Anvil-Forms} is enabled and a form
   * provider has a session for this player; otherwise tries each {@link ScreenProvider} to create
   * an anvil screen, falling back to chat if none succeed.
   */
  @Override
  public void open() {
    synchronized (lifecycleLock) {
      if (closed) return;
    }
    if (tryOpenBedrockForm()) return;
    openAnvilOrChat();
  }

  /**
   * Tears the screen down: marks it closed, detaches the wrapped screen, and closes it outside the
   * lock. Once closed, no fallback chain may install a new screen.
   */
  @Override
  public void close() {
    InputScreen current;
    synchronized (lifecycleLock) {
      closed = true;
      open = false;
      current = wrapped;
      wrapped = null;
    }
    closeQuietly(current);
  }

  private boolean tryOpenBedrockForm() {
    var loader = plugin.getConfigLoader();
    if (loader == null) return false;
    var mainConfig = loader.getConfig();
    var hooks = plugin.hooks();
    if (mainConfig == null || !mainConfig.geyserAnvilForms() || hooks == null) return false;
    var formService = hooks.bedrockForms();
    if (formService == null || !formService.hasSession(player)) return false;

    BedrockFormInputScreen formScreen;
    try {
      formScreen =
          new BedrockFormInputScreen(
              plugin, player, formService, buildBedrockForm(loader.getPromptConfig()));
    } catch (Throwable t) {
      return handleBedrockFormThrowable(null, t);
    }
    formScreen.onResult(this::handleResult);
    formScreen.onOpenFailure(failure -> handleBedrockFormFailure(formScreen, failure));

    boolean installed;
    synchronized (lifecycleLock) {
      installed = !closed;
      if (installed) {
        this.wrapped = formScreen;
        this.open = true;
      }
    }
    if (!installed) {
      closeQuietly(formScreen);
      return true;
    }
    try {
      formScreen.open();
    } catch (Throwable t) {
      return handleBedrockFormThrowable(formScreen, t);
    }
    closeIfClosedDuringOpen(formScreen);
    return true;
  }

  /**
   * Handles a throwable raised while constructing or opening the Bedrock form screen. Only clears
   * {@code wrapped} when the failed screen is still installed — a fallback that {@code
   * onOpenFailure} already swapped in must never be clobbered. Fatal {@link Error}s propagate.
   *
   * @return true when the screen is already handled (closed or a fallback installed); false to let
   *     {@link #open()} continue with the anvil/chat chain
   */
  private boolean handleBedrockFormThrowable(BedrockFormInputScreen formScreen, Throwable t) {
    InputScreen toClose = null;
    boolean handled;
    synchronized (lifecycleLock) {
      if (formScreen != null && wrapped == formScreen) {
        open = false;
        wrapped = null;
        toClose = formScreen;
      }
      handled = closed || wrapped != null;
    }
    if (toClose != null) closeQuietly(toClose);
    if (isFatal(t)) throw (Error) t;
    plugin.getPluginLogger().debug("Bedrock form prompt could not open: " + t.getMessage());
    return handled;
  }

  private void handleBedrockFormFailure(BedrockFormInputScreen failed, Throwable failure) {
    InputScreen toClose = null;
    synchronized (lifecycleLock) {
      if (closed || !open || wrapped != failed) return;
      open = false;
      wrapped = null;
      toClose = failed;
    }
    closeQuietly(toClose);
    // Defense in depth: a fatal Error must never start the anvil/chat fallback chain.
    if (isFatal(failure)) return;
    plugin
        .getPluginLogger()
        .debug("Bedrock form prompt failed, falling back: " + failure.getMessage());
    openAnvilOrChat();
  }

  /**
   * Builds the {@link BedrockFormProvider.TextInputForm} spec for this prompt: preset prompts map
   * title/hover/prompt-text onto form title/label/placeholder; inline prompts split {@code
   * displayText} on {@code {br}} for the title/label pair and use the configured prompt message as
   * placeholder.
   */
  BedrockFormProvider.TextInputForm buildBedrockForm(PromptConfig cfg) {
    String rawTitle;
    String rawLabel;
    String rawPlaceholder;

    if (!anvilPrompt.inline()) {
      rawTitle = anvilPrompt.title();
      var hover = anvilPrompt.leftButton().buttonHoverText();
      if (hover != null && !hover.isBlank()) {
        rawLabel = hover;
        rawPlaceholder = anvilPrompt.promptText();
      } else {
        rawLabel = anvilPrompt.promptText();
        rawPlaceholder = "";
      }
    } else {
      var customTitle = PapiTextUtil.expandForPlayer(plugin, player, cfg.customTitle());
      var configuredPrompt = cfg.promptMessage();
      String configured =
          configuredPrompt == null || configuredPrompt.isEmpty() || "BLANK".equals(configuredPrompt)
              ? ""
              : PapiTextUtil.expandForPlayer(plugin, player, configuredPrompt);
      int brIndex = displayText.indexOf("{br}");
      String firstLine = brIndex >= 0 ? displayText.substring(0, brIndex) : displayText;
      String restLines = brIndex >= 0 ? displayText.substring(brIndex + 4) : "";
      if (cfg.enableTitle()) {
        if (customTitle != null && !customTitle.isEmpty()) {
          rawTitle = customTitle;
          rawLabel = displayText;
        } else {
          rawTitle = firstLine;
          rawLabel = restLines;
        }
      } else {
        rawTitle = "";
        rawLabel = displayText;
      }
      rawPlaceholder = configured;
    }

    return new BedrockFormProvider.TextInputForm(
        BedrockFormText.format(rawTitle),
        BedrockFormText.format(rawLabel),
        BedrockFormText.format(rawPlaceholder),
        "");
  }

  private void openAnvilOrChat() {
    var promptConfig = plugin.getConfigLoader().getPromptConfig();
    var config = buildConfig(promptConfig);

    for (var provider : providers) {
      InputScreen candidate = null;
      try {
        plugin
            .getPluginLogger()
            .debug("Attempting anvil provider: " + provider.getClass().getSimpleName());
        var nms = provider.createAnvil(plugin, player, displayText);
        candidate = nms;
        if (nms instanceof AnvilInputScreen anvilScreen) {
          anvilScreen.configure(config);
          anvilScreen.onResult(this::handleResult);
          anvilScreen.onOpenFailure(failure -> handleAsyncProviderFailure(anvilScreen, failure));
          boolean installed;
          synchronized (lifecycleLock) {
            installed = !closed;
            if (installed) {
              this.wrapped = anvilScreen;
              this.open = true;
            }
          }
          if (!installed) {
            closeQuietly(anvilScreen);
            return;
          }
          anvilScreen.open();
          closeIfClosedDuringOpen(anvilScreen);
          plugin
              .getPluginLogger()
              .debug("Anvil provider succeeded: " + provider.getClass().getSimpleName());
          return;
        }
      } catch (Throwable t) {
        synchronized (lifecycleLock) {
          // Clear only when this candidate is still installed; a fallback swapped in by
          // onOpenFailure must never be clobbered.
          if (candidate != null && wrapped == candidate) {
            open = false;
            wrapped = null;
          }
        }
        if (candidate != null) closeQuietly(candidate);
        if (isFatal(t)) throw (Error) t;
        plugin
            .getPluginLogger()
            .debug(
                "Anvil provider "
                    + provider.getClass().getSimpleName()
                    + " failed: "
                    + t.getMessage());
        synchronized (lifecycleLock) {
          // onOpenFailure may already have installed a replacement, or close() may have run;
          // never iterate to another provider or open a second chat fallback in that case.
          if (closed || wrapped != null) return;
        }
      }
    }
    plugin.getPluginLogger().debug("All anvil providers failed, falling back to chat");
    openChatFallback();
  }

  private void handleAsyncProviderFailure(AnvilInputScreen failed, Throwable failure) {
    synchronized (lifecycleLock) {
      if (closed || !open || wrapped != failed) return;
      open = false;
      wrapped = null;
    }
    plugin.getPluginLogger().debug("Asynchronous anvil provider failed: " + failure.getMessage());
    closeQuietly(failed);
    openChatFallback();
  }

  /** Builds, installs, and opens the chat fallback, honoring teardown at every step. */
  private void openChatFallback() {
    InputScreen chatFallback;
    try {
      chatFallback = fallbackToChat();
    } catch (Throwable t) {
      if (isFatal(t)) throw (Error) t;
      plugin.getPluginLogger().warn("Chat fallback for anvil prompt failed: " + t.getMessage());
      return;
    }
    boolean installed;
    synchronized (lifecycleLock) {
      installed = !closed;
      if (installed) {
        this.wrapped = chatFallback;
        this.open = true;
      }
    }
    if (!installed) {
      closeQuietly(chatFallback);
      return;
    }
    try {
      chatFallback.open();
      closeIfClosedDuringOpen(chatFallback);
    } catch (Throwable failure) {
      synchronized (lifecycleLock) {
        if (wrapped == chatFallback) {
          open = false;
          wrapped = null;
        }
      }
      if (isFatal(failure)) throw (Error) failure;
      plugin
          .getPluginLogger()
          .warn("Chat fallback for anvil prompt failed: " + failure.getMessage());
    }
  }

  /** Closes {@code candidate} quietly when teardown raced its open. */
  private void closeIfClosedDuringOpen(InputScreen candidate) {
    synchronized (lifecycleLock) {
      if (!closed) return;
    }
    closeQuietly(candidate);
  }

  private void closeQuietly(InputScreen screen) {
    if (screen == null) return;
    try {
      screen.close();
    } catch (Throwable t) {
      plugin.getPluginLogger().debug("Prompt screen cleanup failed: " + t.getMessage());
    }
  }

  private static boolean isFatal(Throwable t) {
    return t instanceof Error
        && !(t instanceof LinkageError)
        && !(t instanceof ServiceConfigurationError);
  }

  Map<String, String> buildConfig(PromptConfig cfg) {
    var config = new HashMap<String, String>();

    boolean isPreset = !anvilPrompt.inline();
    boolean bedrockPlayer = BedrockUtil.isBedrockPlayer(player);
    String initialText = anvilPrompt.promptText();
    if (!isPreset) {
      var configuredText = cfg.promptMessage();
      if ("BLANK".equals(configuredText)) initialText = "";
      else if (configuredText != null && !configuredText.isEmpty()) {
        initialText = PapiTextUtil.expandForPlayer(plugin, player, configuredText);
      }
    }

    config.put("enableTitle", isPreset ? "true" : String.valueOf(cfg.enableTitle()));
    config.put(
        "customTitle",
        isPreset
            ? anvilPrompt.title()
            : PapiTextUtil.expandForPlayer(plugin, player, cfg.customTitle()));
    // The left slot holds the input item; without it the client shows no text field, so the
    // prompt could only submit an empty answer. It is always shown.
    config.put("enableFirstItem", "true");
    if (isPreset && !anvilPrompt.leftButton().show()) {
      plugin
          .getPluginLogger()
          .warn(
              "Anvil preset '"
                  + anvilPrompt.id()
                  + "' hides left_button, but it holds the text input; showing it anyway");
    }
    config.put("promptMessage", initialText);
    config.put(
        "itemHoverText",
        isPreset
            ? anvilPrompt.leftButton().buttonHoverText()
            : java.util.Objects.requireNonNullElse(
                PapiTextUtil.expandForPlayer(plugin, player, cfg.itemHoverText()), ""));
    config.put(
        "itemDamage",
        String.valueOf(isPreset ? anvilPrompt.leftButton().damage() : cfg.itemDamage()));
    config.put(
        "cancelItemDamage", String.valueOf(isPreset ? anvilPrompt.rightButton().damage() : 0));
    config.put(
        "enableCancelItem",
        isPreset
            ? String.valueOf(anvilPrompt.rightButton().show())
            : String.valueOf(cfg.enableCancelItem()));
    config.put("anvilItem", isPreset ? anvilPrompt.leftButton().buttonIcon() : cfg.anvilItem());
    config.put("itemHideTooltips", String.valueOf(cfg.itemHideTooltips()));
    config.put(
        "itemCustomModelData",
        String.valueOf(
            isPreset ? anvilPrompt.leftButton().customModelData() : cfg.itemCustomModelData()));
    config.put(
        "itemItemModel",
        validItemModelOrEmpty(
            isPreset ? anvilPrompt.leftButton().itemModel() : cfg.itemItemModel()));
    config.put("itemAnvilEnchanted", String.valueOf(cfg.itemAnvilEnchanted()));

    config.put("anvilResultItem", cfg.anvilResultItem());
    config.put("resultItemHideTooltips", String.valueOf(cfg.resultItemHideTooltips()));
    config.put("resultItemCustomModelData", String.valueOf(cfg.resultItemCustomModelData()));
    config.put("resultItemItemModel", validItemModelOrEmpty(cfg.resultItemItemModel()));
    config.put("resultItemAnvilEnchanted", String.valueOf(cfg.resultItemAnvilEnchanted()));

    config.put(
        "anvilCancelItem",
        isPreset ? anvilPrompt.rightButton().buttonIcon() : cfg.anvilCancelItem());
    config.put("cancelItemHideTooltips", String.valueOf(cfg.cancelItemHideTooltips()));
    config.put(
        "cancelItemCustomModelData",
        String.valueOf(
            isPreset
                ? anvilPrompt.rightButton().customModelData()
                : cfg.cancelItemCustomModelData()));
    config.put(
        "cancelItemItemModel",
        validItemModelOrEmpty(
            isPreset ? anvilPrompt.rightButton().itemModel() : cfg.cancelItemItemModel()));
    config.put("cancelItemAnvilEnchanted", String.valueOf(cfg.cancelItemAnvilEnchanted()));
    config.put(
        "cancelItemMessage",
        isPreset
            ? anvilPrompt.rightButton().buttonText()
            : java.util.Objects.requireNonNullElse(
                PapiTextUtil.expandForPlayer(plugin, player, cfg.cancelItemName()), ""));
    config.put(
        "cancelItemHoverText",
        isPreset
            ? anvilPrompt.rightButton().buttonHoverText()
            : PapiTextUtil.expandForPlayer(plugin, player, cfg.cancelItemHoverText()));

    if (bedrockPlayer) {
      // A native Bedrock anvil needs an input to expose its text field and result operation.
      config.put("enableFirstItem", "true");
      // Bedrock predicts a real rename recipe. A cancel item in the material slot invalidates
      // that recipe, and its output must be the same item as the input. Closing cancels instead.
      config.put("enableCancelItem", "false");
      config.put("anvilItem", config.get("anvilResultItem"));
      config.put("itemHideTooltips", config.get("resultItemHideTooltips"));
      config.put("itemCustomModelData", config.get("resultItemCustomModelData"));
      config.put("itemItemModel", config.get("resultItemItemModel"));
      config.put("itemAnvilEnchanted", config.get("resultItemAnvilEnchanted"));
      config.put("itemHoverText", "");
      config.put("itemDamage", "0");
    }

    config.put("displayText", displayText);
    return config;
  }

  private static String validItemModelOrEmpty(String raw) {
    return raw != null && ItemModelUtil.isValid(raw) ? raw : "";
  }

  /**
   * Strips color codes from the answer, checks the cancel keyword, and forwards the result to the
   * callback.
   */
  @Override
  protected void handleResult(ScreenResult result) {
    synchronized (lifecycleLock) {
      if (closed || !open) return;
      open = false;
    }
    plugin
        .getPluginLogger()
        .debug("Anvil result for " + player.getName() + " cancelled=" + result.cancelled());
    if (callback == null) return;
    if (result.cancelled()) {
      callback.accept(result);
      return;
    }
    var raw = result.answer();
    var stripped = ComponentUtil.stripColor(raw).trim();
    if (stripped.equalsIgnoreCase(plugin.getConfigLoader().getConfig().cancelKeyword())) {
      plugin.getPluginLogger().debug("Anvil result matched cancel keyword for " + player.getName());
      callback.accept(ScreenResult.cancel());
      return;
    }
    // Cancel-keyword comparison stays color-insensitive; the forwarded answer only
    // strips color when the preset asks for sanitization.
    callback.accept(ScreenResult.answer(anvilPrompt.sanitize() ? stripped : raw.trim()));
  }
}

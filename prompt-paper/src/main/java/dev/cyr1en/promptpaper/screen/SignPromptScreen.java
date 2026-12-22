package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.InputScreen;
import dev.cyr1en.promptui.ScreenProvider;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.SignInputScreen;
import dev.cyr1en.promptui.VirtualSignScreen;
import io.papermc.paper.math.BlockPosition;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * Prompt screen that presents a sign GUI for text input, supporting single-line and multi-arg modes
 * with configurable input-field placement.
 */
public class SignPromptScreen extends AbstractWrapperPromptScreen implements PromptInputReceiver {

  private String[] promptLines;
  private boolean multiArg;
  private int labelCount;
  private final dev.cyr1en.promptpaper.preset.SignPrompt signPrompt;

  public SignPromptScreen(
      CommandPrompter plugin,
      Player player,
      dev.cyr1en.promptpaper.preset.SignPrompt signPrompt,
      List<ScreenProvider> providers) {
    super(plugin, player, signPrompt.promptText(), providers);
    this.signPrompt = signPrompt;
  }

  /**
   * Arranges prompt lines into sign slots and opens a {@link VirtualSignScreen}, or the sign screen
   * of a {@link ScreenProvider} while the config selects the old input. Falls back to chat when no
   * sign screen opens.
   */
  @Override
  public void open() {
    var promptConfig = plugin.getConfigLoader().getPromptConfig();
    var parts = displayText.split("\\{br\\}");
    var usesDefaultLines = !signPrompt.inline() && !signPrompt.defaultLines().isEmpty();
    // A preset's default lines replace the prompt parts on the sign, so their labels are not shown
    // and the result must not be read as labelled fields.
    this.labelCount =
        usesDefaultLines
            ? 0
            : (int) Arrays.stream(parts).limit(4).filter(p -> p.matches("[\\S]+:")).count();
    this.multiArg = labelCount > 0;
    var config = buildConfig(promptConfig);

    String[] arranged;
    if (usesDefaultLines) {
      arranged = new String[4];
      Arrays.fill(arranged, "");
      for (int i = 0; i < Math.min(4, signPrompt.defaultLines().size()); i++) {
        arranged[i] = signPrompt.defaultLines().get(i);
      }
    } else if (multiArg) {
      arranged = new String[4];
      Arrays.fill(arranged, "");
      System.arraycopy(parts, 0, arranged, 0, Math.min(parts.length, 4));
    } else {
      int lines = Math.min(parts.length, 3);
      arranged = arrangeLines(parts, lines, promptConfig.inputFieldLocation());
    }
    this.promptLines = arranged;

    plugin
        .getPluginLogger()
        .debug(
            "Opening sign prompt for "
                + player.getName()
                + " multiArg="
                + multiArg
                + " location="
                + promptConfig.inputFieldLocation());

    if (promptConfig.useOldSignInput()) {
      for (var provider : providers) {
        var name = provider.getClass().getSimpleName();
        if (openSign(name, () -> provider.createSign(plugin, player, arranged), config)) return;
      }
    } else if (openSign(
        "VirtualSignScreen", () -> new VirtualSignScreen(plugin, player, arranged), config)) {
      return;
    }
    plugin.getPluginLogger().debug("No sign screen could be opened, falling back to chat");
    wrapped = fallbackToChat();
    open = true;
    try {
      wrapped.open();
    } catch (Throwable failure) {
      open = false;
      plugin
          .getPluginLogger()
          .warn("Chat fallback for sign prompt failed: " + failure.getMessage());
    }
  }

  /** Creates and opens one sign screen. Returns false when it failed or is not a sign screen. */
  private boolean openSign(String name, Supplier<InputScreen> source, Map<String, String> config) {
    InputScreen candidate = null;
    try {
      plugin.getPluginLogger().debug("Attempting sign screen: " + name);
      candidate = source.get();
      if (!(candidate instanceof SignInputScreen signScreen)) return false;
      signScreen.configure(config);
      signScreen.onResult(this::handleResult);
      this.wrapped = signScreen;
      this.open = true;
      signScreen.onOpenFailure(failure -> handleAsyncFailure(signScreen, failure));
      signScreen.open();
      plugin.getPluginLogger().debug("Sign screen succeeded: " + name);
      return true;
    } catch (Throwable t) {
      open = false;
      if (candidate != null) {
        try {
          candidate.close();
        } catch (Throwable closeFailure) {
          plugin
              .getPluginLogger()
              .debug("Sign screen cleanup failed: " + closeFailure.getMessage());
        }
      }
      plugin.getPluginLogger().debug("Sign screen " + name + " failed: " + t.getMessage());
      return false;
    }
  }

  @Override
  public boolean onSignChange(BlockPosition position, List<Component> lines) {
    return wrapped instanceof VirtualSignScreen sign && sign.submit(position, lines);
  }

  @Override
  public void onSignUnreachable() {
    if (wrapped instanceof VirtualSignScreen sign) sign.cancel();
  }

  private void handleAsyncFailure(SignInputScreen failed, Throwable failure) {
    if (!open || wrapped != failed) return;
    plugin.getPluginLogger().debug("Asynchronous sign screen failure: " + failure.getMessage());
    open = false;
    try {
      failed.close();
    } catch (Throwable closeFailure) {
      plugin.getPluginLogger().debug("Sign screen cleanup failed: " + closeFailure.getMessage());
    }
    try {
      var fallback = fallbackToChat();
      wrapped = fallback;
      open = true;
      fallback.open();
    } catch (Throwable fallbackFailure) {
      open = false;
      plugin
          .getPluginLogger()
          .warn("Chat fallback for sign prompt failed: " + fallbackFailure.getMessage());
    }
  }

  private Map<String, String> buildConfig(PromptConfig cfg) {
    var config = new HashMap<String, String>();
    config.put("signMaterial", cfg.signMaterial());
    return config;
  }

  /**
   * Distributes prompt parts across the 4 sign lines according to the configured input-field
   * location (top, bottom, etc.).
   */
  static String[] arrangeLines(String[] parts, int partCount, String location) {
    var result = new String[4];
    Arrays.fill(result, "");
    int count = Math.min(partCount, 3);
    var promptParts = Arrays.copyOfRange(parts, 0, Math.min(parts.length, count));

    String loc = location == null ? "bottom" : location.toLowerCase();
    switch (loc) {
      case "top" ->
          System.arraycopy(promptParts, 0, result, 1, Math.min(count, promptParts.length));
      case "top-aggregate" -> {
        int promptStart = 4 - count;
        System.arraycopy(promptParts, 0, result, promptStart, Math.min(count, promptParts.length));
      }
      case "bottom-aggregate" ->
          System.arraycopy(promptParts, 0, result, 0, Math.min(count, promptParts.length));
      default -> System.arraycopy(promptParts, 0, result, 0, Math.min(count, promptParts.length));
    }
    return result;
  }

  /**
   * Processes sign lines — in multi-arg mode, extracts labeled values; in single mode, filters out
   * prompt lines or extracts based on input field location — then forwards the result.
   */
  @Override
  protected void handleResult(ScreenResult result) {
    handleResult(result, false);
  }

  @Override
  protected void handleFallbackResult(ScreenResult result) {
    handleResult(result, true);
  }

  private void handleResult(ScreenResult result, boolean chatFallback) {
    if (!open) return;
    open = false;
    if (callback == null) return;
    if (result.cancelled()) {
      plugin.getPluginLogger().debug("Sign result cancelled for " + player.getName());
      callback.accept(result);
      return;
    }

    var lines = result.answer().split("\n", -1);
    for (int i = 0; i < lines.length; i++)
      lines[i] = (signPrompt.sanitize() ? ComponentUtil.stripColor(lines[i]) : lines[i]).trim();

    String processed;
    if (chatFallback) {
      processed = String.join(" ", lines);
    } else if (multiArg) {
      var parts = new ArrayList<String>();
      for (var line : lines) {
        if (line.matches("[\\S]+:.*")) parts.add(line.split(":", 2)[1].trim());
      }
      if (parts.size() != labelCount || parts.contains("")) {
        // A blank field or a removed label would move the remaining values into the wrong
        // arguments, so it counts as a blank sign.
        plugin
            .getPluginLogger()
            .debug("Sign result for " + player.getName() + " has a blank or missing field");
        callback.accept(ScreenResult.blankInput());
        return;
      }
      processed = String.join(" ", parts);
    } else if (!signPrompt.inline() && !signPrompt.defaultLines().isEmpty()) {
      processed = joinAnswerLines(lines, 0, lines.length);
    } else {
      if (lines.length < 4) {
        processed = joinAnswerLines(lines, 0, lines.length);
      } else {
        var promptConfig = plugin.getConfigLoader().getPromptConfig();
        String location =
            promptConfig.inputFieldLocation() == null
                ? "bottom"
                : promptConfig.inputFieldLocation().toLowerCase();
        var parts = displayText.split("\\{br\\}");
        int promptPartsCount = Math.min(parts.length, 3);
        switch (location) {
          case "top" -> processed = lines[0];
          case "bottom" -> processed = lines[3];
          case "top-aggregate" -> {
            int promptStart = 4 - promptPartsCount;
            processed = joinAnswerLines(lines, 0, promptStart);
          }
          case "bottom-aggregate" -> processed = joinAnswerLines(lines, promptPartsCount, 4);
          default -> processed = lines[3];
        }
      }
    }

    plugin
        .getPluginLogger()
        .debug("Sign result for " + player.getName() + ": multiArg=" + multiArg);

    if (processed.isEmpty()) {
      callback.accept(ScreenResult.cancel());
      return;
    }

    if (processed.equalsIgnoreCase(plugin.getConfigLoader().getConfig().cancelKeyword())) {
      callback.accept(ScreenResult.cancel());
      return;
    }

    callback.accept(ScreenResult.answer(processed));
  }

  private String joinAnswerLines(String[] lines, int fromIndex, int toIndex) {
    var answers = new ArrayList<String>();
    int end = Math.min(toIndex, lines.length);
    for (int i = Math.max(fromIndex, 0); i < end; i++) {
      var line = lines[i];
      if (!line.isEmpty() && !matchesPromptLine(i, line)) {
        answers.add(line);
      }
    }
    return String.join(" ", answers);
  }

  private boolean matchesPromptLine(int index, String line) {
    if (promptLines == null || index >= promptLines.length) return false;
    var promptLine =
        signPrompt.sanitize()
            ? ComponentUtil.stripColor(promptLines[index]).trim()
            : promptLines[index].trim();
    return promptLine.equals(line);
  }
}

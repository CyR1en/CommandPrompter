package dev.cyr1en.promptpaper.engine;

import dev.cyr1en.promptcore.ItemGrammar;
import dev.cyr1en.promptcore.ItemOutputFormat;
import dev.cyr1en.promptcore.ParsedCommand;
import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.custom.ScreenKeyResolver;
import dev.cyr1en.promptpaper.custom.ScreenResolution;
import dev.cyr1en.promptpaper.preset.ExecutionPolicy;
import dev.cyr1en.promptpaper.preset.ItemPrompt;
import dev.cyr1en.promptpaper.preset.PlayerUiPrompt;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import java.util.Optional;

/**
 * What a command with {@code -follow} cannot have. It is checked before the first prompt opens, and
 * without a proxy as well, so that a command does not stop working once there is one.
 */
enum FollowRules {
  PROXY_COMMAND(
      "network.follow.proxy_command",
      "-follow does not work in a command of the proxy, which runs there and not on a server"),
  DELEGATED(
      "network.follow.delegated",
      "-follow does not work in a delegated command, whose rights do not count on another server"),
  TWICE("network.follow.twice", "a command can only have one -follow"),
  ITEM_SLOT(
      "network.follow.item_slot",
      "with -follow, an item prompt cannot answer with a slot, because that slot holds something"
          + " else on the other server"),
  POST_COMMAND(
      "network.follow.post_command",
      "with -follow, every on_complete command needs a run_on, because the player leaves this"
          + " server");

  private final String messageKey;
  private final String reason;

  FollowRules(String messageKey, String reason) {
    this.messageKey = messageKey;
    this.reason = reason;
  }

  String messageKey() {
    return messageKey;
  }

  /** For the console. */
  String reason() {
    return reason;
  }

  /** The rule that a command breaks. The options of its presets are already on their tags. */
  static Optional<FollowRules> check(
      ParsedCommand parsed, PresetSnapshot presets, ScreenKeyResolver keys, CommandOrigin origin) {
    long follows =
        parsed.promptTags().stream()
            .filter(tag -> tag.follows() && picksPlayer(tag, presets, keys))
            .count();
    if (follows == 0) return Optional.empty();
    if (origin == CommandOrigin.PROXY) return Optional.of(PROXY_COMMAND);
    if (origin == CommandOrigin.DELEGATE) return Optional.of(DELEGATED);
    if (follows > 1) return Optional.of(TWICE);
    if (parsed.promptTags().stream().anyMatch(tag -> answersWithSlot(tag, presets, keys))) {
      return Optional.of(ITEM_SLOT);
    }
    return parsed.postCmds().stream().anyMatch(post -> needsThisServer(post, presets))
        ? Optional.of(POST_COMMAND)
        : Optional.empty();
  }

  /** A custom screen may have a flag of its own that is called the same. */
  private static boolean picksPlayer(
      PromptTag tag, PresetSnapshot presets, ScreenKeyResolver keys) {
    if (tag.isPreset()) {
      return presets != null
          && presets.getPrompt(tag.displayText()).orElse(null) instanceof PlayerUiPrompt;
    }
    return keys.resolve(tag.key()) instanceof ScreenResolution.BuiltIn(var type)
        && type == ScreenType.PLAYER;
  }

  private static boolean answersWithSlot(
      PromptTag tag, PresetSnapshot presets, ScreenKeyResolver keys) {
    if (tag.isPreset()) {
      return presets != null
          && presets.getPrompt(tag.displayText()).orElse(null) instanceof ItemPrompt item
          && item.output() == ItemOutputFormat.SLOT;
    }
    return keys.resolve(tag.key()) instanceof ScreenResolution.BuiltIn(var type)
        && type == ScreenType.ITEM
        && ItemGrammar.parse(tag.grammarSource()).output() == ItemOutputFormat.SLOT;
  }

  /** Whether a post-command would have to run here after the command succeeded elsewhere. */
  private static boolean needsThisServer(PostCommandMeta post, PresetSnapshot presets) {
    if (!post.isPreset()) return !post.onCancel();
    if (presets == null) return false;
    var plain = presets.getPostCommand(post.command());
    if (plain.isPresent()) {
      return plain.get().executionPolicy() == ExecutionPolicy.ON_COMPLETE
          && plain.get().runOn() == null;
    }
    return presets
        .getConditionalPostCommand(post.command())
        .filter(conditional -> conditional.executionPolicy() == ExecutionPolicy.ON_COMPLETE)
        .filter(
            conditional ->
                needsThisServer(conditional.ifTrueAction())
                    || needsThisServer(conditional.ifFalseAction()))
        .isPresent();
  }

  private static boolean needsThisServer(TrustedPresetAction branch) {
    return branch != null && branch.runOn() == null;
  }
}

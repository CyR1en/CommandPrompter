package dev.cyr1en.promptpaper.execution.dispatch;

import org.bukkit.entity.Player;

/** Explicit provenance descriptor indicating source trust level and console delegation status. */
public record ActionProvenance(
    ActionTrustLevel trustLevel, boolean consoleDelegated, String sourceId) {
  /** The one node that lets a trusted preset action run as console. */
  public static final String CONSOLE_PERMISSION = "promptpaper.pcm.console";

  public ActionProvenance {
    if (trustLevel == null) {
      trustLevel = ActionTrustLevel.UNTRUSTED_INLINE;
    }
    sourceId = sourceId != null ? DispatchSanitizer.sanitizeDetail(sourceId) : null;
  }

  public static ActionProvenance trustedPreset(String sourceId) {
    return new ActionProvenance(ActionTrustLevel.TRUSTED_PRESET, false, sourceId);
  }

  public static ActionProvenance trustedPreset(String sourceId, boolean consoleDelegated) {
    return new ActionProvenance(ActionTrustLevel.TRUSTED_PRESET, consoleDelegated, sourceId);
  }

  public static ActionProvenance consoleDelegated(String sourceId) {
    return new ActionProvenance(ActionTrustLevel.CONSOLE_DELEGATED, true, sourceId);
  }

  public static ActionProvenance untrustedInline() {
    return new ActionProvenance(ActionTrustLevel.UNTRUSTED_INLINE, false, null);
  }

  public static ActionProvenance untrustedInline(boolean consoleDelegated) {
    return new ActionProvenance(ActionTrustLevel.UNTRUSTED_INLINE, consoleDelegated, null);
  }

  public boolean isTrustedPreset() {
    return trustLevel == ActionTrustLevel.TRUSTED_PRESET;
  }

  /**
   * Checks whether this action provenance authorizes console execution for the given player.
   *
   * <p>A console-delegated action is always authorized. A trusted preset action is authorized only
   * when the player holds {@value #CONSOLE_PERMISSION}; ops get it through the node's {@code
   * default: op} and {@code promptpaper.admin} through its child entry, so an explicit negation of
   * the node is honoured for both.
   *
   * @param player the player initiating the flow
   * @return true if authorized to execute as console; false otherwise
   */
  public boolean isConsoleAuthorized(Player player) {
    if (consoleDelegated || trustLevel == ActionTrustLevel.CONSOLE_DELEGATED) {
      return true;
    }
    if (trustLevel != ActionTrustLevel.TRUSTED_PRESET) {
      return false;
    }
    if (player == null) {
      return false;
    }
    return player.hasPermission(CONSOLE_PERMISSION);
  }
}

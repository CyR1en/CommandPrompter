package dev.cyr1en.promptpaper.preset;

import dev.cyr1en.promptnetwork.Message;
import java.util.HashMap;
import java.util.Map;

/**
 * The network's {@code presets.json}, which the proxy hands out.
 *
 * @param hash the {@link Message#presetsHash} of the file, as the proxy's greeting has it
 * @param presets everything in the file, including what the server's own presets hide
 * @param elsewhere the commands with a {@code run_on}, by the path both sides know them by
 */
public record SharedPresets(
    String hash, PresetSnapshot presets, Map<String, TrustedPresetAction> elsewhere) {
  /** The network shares nothing. */
  static final SharedPresets NONE =
      new SharedPresets(Message.NO_PRESETS, PresetSnapshot.empty(), Map.of());

  /** What the network's file means to this server. */
  public enum Status {
    /** There is none. */
    NONE,
    USED,
    /** This server has its own {@code Syntax.Template}, and the file is written in the default. */
    OWN_SYNTAX,
    /** The proxy has a file that has not arrived here. An older copy may still be in use. */
    MISSING,
    /** The current file has a mistake. A copy that worked is still in use, if there was one. */
    REFUSED
  }

  static SharedPresets of(String hash, PresetSnapshot presets) {
    var elsewhere = new HashMap<String, TrustedPresetAction>();
    for (var post : presets.postCommands().values()) {
      if (post.runOn() == null) continue;
      elsewhere.put(
          postCommandPath(post.id()),
          TrustedPresetAction.of(post.command(), post.executeAs(), post.delayTicks())
              .withAllowArgs(post.allowArgs())
              .withRunOn(post.runOn()));
    }
    for (var conditional : presets.conditionalPostCommands().values()) {
      add(elsewhere, branchPath(conditional.id(), true), conditional.ifTrueAction());
      add(elsewhere, branchPath(conditional.id(), false), conditional.ifFalseAction());
    }
    for (var gate : presets.approvalGates().values()) {
      add(elsewhere, onDenyPath(gate.id()), gate.onDenyAction());
    }
    return new SharedPresets(hash, presets, Map.copyOf(elsewhere));
  }

  private static void add(
      Map<String, TrustedPresetAction> elsewhere, String path, TrustedPresetAction action) {
    if (action != null && action.runOn() != null) elsewhere.put(path, action);
  }

  public static String postCommandPath(String id) {
    return "post_commands/" + id;
  }

  public static String branchPath(String id, boolean condition) {
    return "conditional_post_commands/" + id + (condition ? "/if_true" : "/if_false");
  }

  public static String onDenyPath(String gateId) {
    return "approval_gates/" + gateId + "/on_deny";
  }
}

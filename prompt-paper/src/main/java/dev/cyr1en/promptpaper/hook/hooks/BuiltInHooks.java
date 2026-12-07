package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.HookDescriptor;
import java.util.List;

/**
 * Ordered registry of all built-in integrations. Declaration order defines priority when multiple
 * providers implement the same capability (and reverse teardown order on shutdown).
 */
public final class BuiltInHooks {

  private static final List<HookDescriptor> DESCRIPTORS =
      List.of(
          GeyserStandaloneHook.DESCRIPTOR,
          SuperVanishSupport.PREMIUM,
          SuperVanishSupport.SUPER,
          CarbonChatHook.DESCRIPTOR,
          VanishNoPacketHook.DESCRIPTOR,
          PapiHook.DESCRIPTOR,
          TownyHook.DESCRIPTOR,
          LuckPermsHook.DESCRIPTOR,
          HuskTownsHook.DESCRIPTOR,
          WorldGuardHook.DESCRIPTOR,
          GeyserHook.DESCRIPTOR);

  private BuiltInHooks() {}

  /** Returns all built-in hook descriptors in priority order. */
  public static List<HookDescriptor> all() {
    return DESCRIPTORS;
  }
}

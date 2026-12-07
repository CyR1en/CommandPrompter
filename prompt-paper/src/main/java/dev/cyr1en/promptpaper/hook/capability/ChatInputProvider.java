package dev.cyr1en.promptpaper.hook.capability;

/**
 * Marker capability published by an external chat integration (e.g. CarbonChat) once it has
 * subscribed to chat input for active prompts, superseding the default Bukkit chat listener.
 */
public interface ChatInputProvider {
  /** Human-readable name of the chat integration owning prompt chat input. */
  String name();
}

package dev.cyr1en.promptpaper.preset;

import dev.cyr1en.promptnetwork.Message;
import java.nio.charset.StandardCharsets;

/** Gives a registry the network's presets.json without a proxy. */
public final class SharedFile {
  private SharedFile() {}

  /** What a greeting and a finished download do together. */
  public static void use(PresetRegistry registry, String file) {
    var bytes = file.getBytes(StandardCharsets.UTF_8);
    registry.offerShared(Message.presetsHash(bytes));
    registry.useShared(bytes);
  }
}

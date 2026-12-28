package dev.cyr1en.promptpaper.network;

import dev.cyr1en.promptnetwork.Link;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.configuration.file.YamlConfiguration;

/** Finds the secret this server shares with the proxy. */
final class NetworkKey {
  private NetworkKey() {}

  /**
   * Reads {@code network.key} if there is one. Otherwise it is Velocity's forwarding secret, which
   * Paper takes from the environment before its own file.
   *
   * @param environment {@code PAPER_VELOCITY_SECRET}, or null
   * @return the link's key, or null if this server has no secret
   */
  static byte[] read(Path keyFile, String environment, Path paperGlobal) throws IOException {
    if (Files.exists(keyFile)) return key(Files.readString(keyFile).strip());
    if (environment != null && !environment.isEmpty()) return key(environment);
    var paper = YamlConfiguration.loadConfiguration(paperGlobal.toFile());
    return key(paper.getString("proxies.velocity.secret", ""));
  }

  private static byte[] key(String secret) {
    return secret.isEmpty() ? null : Link.key(secret);
  }
}

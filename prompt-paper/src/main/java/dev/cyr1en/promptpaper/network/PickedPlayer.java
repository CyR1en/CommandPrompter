package dev.cyr1en.promptpaper.network;

import java.util.Objects;
import java.util.UUID;

/**
 * The player someone picked in PlayerUI, kept beside the answer, which is only the name.
 *
 * @param server what the proxy calls the server the player was on, or empty if this server is not
 *     linked to a proxy
 */
public record PickedPlayer(UUID id, String name, String server) {
  public PickedPlayer {
    Objects.requireNonNull(id, "id must not be null");
    Objects.requireNonNull(name, "name must not be null");
    server = server == null ? "" : server;
  }
}

package dev.cyr1en.promptpaper.preset;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchSanitizer;
import java.io.ByteArrayOutputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.Player;

/**
 * Gets the network's {@code presets.json} from the proxy when a greeting names one this server does
 * not have yet, and answers every greeting with whether the shared presets are in use.
 *
 * <p>The file comes over one player's connection, however many players join at once.
 */
public final class SharedPresetsDownload {
  /** How long the file may take before another player's connection is tried. */
  static final long PATIENCE_TICKS = 200;

  private final CommandPrompter plugin;
  private Running running;

  private static final class Running {
    private final String hash;
    private final UUID source;

    /** Players whose connection did not bring the file in time. */
    private final Set<UUID> tried;

    private final ByteArrayOutputStream file = new ByteArrayOutputStream();
    private int next;
    private boolean complete;

    private Running(String hash, UUID source, Set<UUID> tried) {
      this.hash = hash;
      this.source = source;
      this.tried = tried;
    }
  }

  public SharedPresetsDownload(CommandPrompter plugin) {
    this.plugin = plugin;
  }

  public void register() {
    plugin.network().on(Message.Hello.class, this::greeted);
    plugin.network().on(Message.PresetsPart.class, this::received);
  }

  private void greeted(Player player, Message.Hello hello) {
    var hash = hello.presets();
    var known = plugin.getPresetRegistry().offerShared(hash);
    if (known.isPresent()) {
      tell(player, known.get());
      return;
    }
    var download = new Running(hash, player.getUniqueId(), new HashSet<>());
    synchronized (this) {
      // Another player's connection brings it, and finish() then answers this player too. A new
      // greeting on that same connection means that what was asked there is not answered any more.
      if (running != null
          && running.hash.equals(hash)
          && !running.source.equals(player.getUniqueId())) return;
      running = download;
    }
    ask(player, download);
  }

  private void ask(Player player, Running download) {
    plugin.network().tell(player, new Message.Presets());
    plugin.getScheduler().runLater(() -> giveUp(download), PATIENCE_TICKS);
  }

  /** The player left, or a part was lost. Without anyone left to ask, the next greeting does. */
  private void giveUp(Running download) {
    download.tried.add(download.source);
    var other =
        plugin.getServer().getOnlinePlayers().stream()
            .filter(player -> !download.tried.contains(player.getUniqueId()))
            .filter(player -> offers(player, download.hash))
            .findFirst();
    var again =
        other.map(player -> new Running(download.hash, player.getUniqueId(), download.tried));
    synchronized (this) {
      if (running != download || download.complete) return;
      running = again.orElse(null);
    }
    if (again.isPresent()) ask(other.get(), again.get());
  }

  private void received(Player player, Message.PresetsPart part) {
    Running download;
    synchronized (this) {
      download = running;
      if (download == null || download.complete || !download.source.equals(player.getUniqueId()))
        return;
      if (part.part() != download.next
          || download.file.size() + part.bytes().length > PresetRegistry.MAX_FILE_SIZE_BYTES) {
        running = null;
        plugin.getPluginLogger().warn("The shared presets arrived incomplete and are not used");
        return;
      }
      download.file.writeBytes(part.bytes());
      if (++download.next < part.parts()) return;
      download.complete = true;
    }
    plugin.getScheduler().runAsync(() -> finish(download));
  }

  private void finish(Running download) {
    var registry = plugin.getPresetRegistry();
    var file = download.file.toByteArray();
    // Another hash means that the file changed on the proxy meanwhile. It greets everyone again.
    if (Message.presetsHash(file).equals(download.hash)) {
      try {
        registry.useShared(file);
        plugin
            .getPluginLogger()
            .info(
                "Using the shared presets of the network (%s)",
                registry.shared().presets().totalCount());
      } catch (PresetRegistry.PresetLoadException e) {
        plugin
            .getPluginLogger()
            .warn("The shared presets of the network are not used: " + e.getMessage());
      }
    }
    synchronized (this) {
      if (running == download) running = null;
    }
    for (var player : plugin.getServer().getOnlinePlayers()) {
      if (offers(player, download.hash)) {
        registry.offerShared(download.hash).ifPresent(problem -> tell(player, problem));
      }
    }
  }

  private boolean offers(Player player, String hash) {
    return plugin
        .network()
        .greeting(player.getUniqueId())
        .filter(hello -> hello.presets().equals(hash))
        .isPresent();
  }

  private void tell(Player player, String problem) {
    var text = problem.isEmpty() ? "" : DispatchSanitizer.sanitizeDetail(problem);
    plugin.network().tell(player, new Message.PresetsResult(text));
  }
}

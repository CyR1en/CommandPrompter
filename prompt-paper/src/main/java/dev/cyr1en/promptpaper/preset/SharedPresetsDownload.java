package dev.cyr1en.promptpaper.preset;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchSanitizer;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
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

  /** How long after a new file every player's proxy has said which one it has. */
  static final long SETTLED_TICKS = 100;

  private final CommandPrompter plugin;
  private Running running;

  /** Whether the console knows about proxies with different files. Once is enough. */
  private volatile boolean comparedProxies;

  private static final class Running {
    private final String hash;

    /** Compared as the object it is, which is another one after the player has rejoined. */
    private final Player source;

    /** Players whose connection did not bring the file. */
    private final Set<UUID> tried;

    /** How often the source was asked. Only the last time counts for {@link #PATIENCE_TICKS}. */
    private volatile int asked;

    private final ByteArrayOutputStream file = new ByteArrayOutputStream();
    private int next;
    private boolean complete;

    private Running(String hash, Player source, Set<UUID> tried) {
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

  /** Also called with the last greeting again after a reload, which may change the answer. */
  private void greeted(Player player, Message.Hello hello) {
    var hash = hello.presets();
    var download = new Running(hash, player, new HashSet<>());
    // There is nothing to fetch when the network stops sharing, only a copy to remove.
    download.complete = hash.equals(Message.NO_PRESETS);
    Optional<String> known;
    synchronized (this) {
      // With the lock, because two proxies can offer two files at once. The one that is fetched has
      // to be the one that the registry waits for.
      known = plugin.getPresetRegistry().offerShared(hash);
      if (known.isEmpty()) {
        if (running != null && running.hash.equals(hash)) {
          // The file is on its way already, and its end answers this player too.
          if (running.complete || !running.source.getUniqueId().equals(player.getUniqueId())) {
            return;
          }
          // If the proxy has started over with this connection, it never read what it was asked
          // before. If this server has, it did, and the parts that are on their way still count.
          if (running.source == player) download = running;
        }
        running = download;
      }
    }
    var next = download;
    if (known.isPresent()) tell(player, hash, known.get());
    else if (next.complete) plugin.getScheduler().runAsync(() -> finish(next));
    else ask(next);
  }

  private void ask(Running download) {
    int asked;
    synchronized (this) {
      asked = ++download.asked;
    }
    plugin.network().tell(download.source, new Message.Presets());
    plugin
        .getScheduler()
        .runLater(
            () -> {
              if (download.asked == asked) giveUp(download);
            },
            PATIENCE_TICKS);
  }

  /** The player left, or the file did not arrive whole. Another connection may do better. */
  private void giveUp(Running download) {
    var waiting = offered(download.hash);
    Running again;
    synchronized (this) {
      if (running != download || download.complete) return;
      download.tried.add(download.source.getUniqueId());
      again =
          waiting.stream()
              .filter(player -> !download.tried.contains(player.getUniqueId()))
              .findFirst()
              .map(player -> new Running(download.hash, player, download.tried))
              .orElse(null);
      running = again;
    }
    if (again != null) {
      ask(again);
      return;
    }
    if (waiting.isEmpty()) return;
    plugin
        .getPluginLogger()
        .warn("The shared presets of the network did not arrive. The next player to join retries.");
    waiting.forEach(player -> tell(player, download.hash, "the file did not arrive"));
  }

  private void received(Player player, Message.PresetsPart part) {
    Running download;
    synchronized (this) {
      download = running;
      if (download == null || download.complete || download.source != player) return;
      if (part.part() == 0) {
        // The answer to asking again starts from the beginning.
        download.file.reset();
        download.next = 0;
      }
      boolean fits =
          part.part() == download.next
              && download.file.size() + part.bytes().length <= PresetRegistry.MAX_FILE_SIZE_BYTES;
      if (fits) {
        download.file.writeBytes(part.bytes());
        if (++download.next < part.parts()) return;
        download.complete = Message.presetsHash(download.file.toByteArray()).equals(download.hash);
      }
    }
    if (download.complete) plugin.getScheduler().runAsync(() -> finish(download));
    else giveUp(download);
  }

  private void finish(Running download) {
    var registry = plugin.getPresetRegistry();
    try {
      registry.useShared(download.file.toByteArray());
      if (registry.sharedStatus() == SharedPresets.Status.USED) {
        plugin
            .getPluginLogger()
            .info(
                "Using the shared presets of the network (%s)",
                registry.shared().presets().totalCount());
        plugin.getScheduler().runLater(() -> compare(download.hash), SETTLED_TICKS);
      }
    } catch (PresetRegistry.PresetLoadException e) {
      plugin
          .getPluginLogger()
          .warn("The shared presets of the network are not used: " + e.getMessage());
    }
    synchronized (this) {
      if (running == download) running = null;
    }
    for (var player : offered(download.hash)) {
      registry
          .sharedAnswer(download.hash)
          .ifPresent(problem -> tell(player, download.hash, problem));
    }
  }

  /**
   * After a reload, a proxy tells all its players about the new file at once. So whoever still has
   * another one comes from another proxy.
   */
  private void compare(String hash) {
    if (comparedProxies || offered(hash).isEmpty()) return;
    boolean another =
        plugin.getServer().getOnlinePlayers().stream()
            .flatMap(player -> plugin.network().greeting(player.getUniqueId()).stream())
            .anyMatch(hello -> !hello.presets().equals(hash));
    if (!another) return;
    comparedProxies = true;
    plugin
        .getPluginLogger()
        .warn(
            "The players here come from proxies with different presets.json files, so the shared"
                + " presets change with whoever joins. Put the same file on every proxy.");
  }

  /** The players whose proxy says that this is the file. */
  private List<Player> offered(String hash) {
    var players = new ArrayList<Player>();
    for (var player : plugin.getServer().getOnlinePlayers()) {
      var greeting = plugin.network().greeting(player.getUniqueId());
      if (greeting.filter(hello -> hello.presets().equals(hash)).isPresent()) players.add(player);
    }
    return players;
  }

  private void tell(Player player, String hash, String problem) {
    var text = problem.isEmpty() ? "" : DispatchSanitizer.sanitizeDetail(problem);
    plugin.network().tell(player, new Message.PresetsResult(hash, text));
  }
}

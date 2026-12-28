package dev.cyr1en.promptpaper.screen.playerui;

import dev.cyr1en.promptpaper.config.PromptConfig;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

/**
 * Base class for player-list filters used by {@link HeadCache} to narrow which player heads appear
 * in a {@link PlayerUIScreen}.
 */
public abstract class CacheFilter {

  private final Pattern regexKey;
  private final String configKey;
  private final int capGroupOffset;

  public CacheFilter(Pattern regexKey, String configKey) {
    this(regexKey, configKey, 0);
  }

  public CacheFilter(Pattern regexKey, String configKey, int capGroupOffset) {
    this.regexKey = regexKey;
    this.configKey = configKey;
    this.capGroupOffset = capGroupOffset;
  }

  public Pattern getRegexKey() {
    return regexKey;
  }

  public String getConfigKey() {
    return configKey;
  }

  public int getCapGroupOffset() {
    return capGroupOffset;
  }

  public String getFormat(PromptConfig config) {
    return config.getFilterFormat(configKey);
  }

  /** Reconstructs this filter from a raw prompt-key string, extracting any embedded parameters. */
  public abstract CacheFilter reConstruct(String promptKey);

  /** Returns the online players here that match for a viewer, who may be on another server. */
  public abstract List<Player> filter(Viewer viewer);

  /** Whether this filter only makes sense for the players of the viewer's own server. */
  public boolean onlyHere() {
    return false;
  }

  /**
   * Writes this filter for the other servers behind the proxy, which know nothing about the viewer
   * but their name and UUID.
   *
   * @param token the filter as the viewer's prompt has it
   */
  public String elsewhere(String token, Viewer viewer) {
    return token;
  }

  @Override
  public String toString() {
    return getClass().getSimpleName();
  }

  /** A filter that needs the player itself, so it matches nobody for a viewer elsewhere. */
  private abstract static class NeedsPlayer extends CacheFilter {
    private NeedsPlayer(Pattern regexKey, String configKey, int capGroupOffset) {
      super(regexKey, configKey, capGroupOffset);
    }

    @Override
    public List<Player> filter(Viewer viewer) {
      var here = Bukkit.getPlayer(viewer.id());
      return here == null ? List.of() : filter(here);
    }

    abstract List<Player> filter(Player viewer);
  }

  public static class WorldFilter extends NeedsPlayer {
    public WorldFilter() {
      super(Pattern.compile("w"), "World", 0);
    }

    @Override
    List<Player> filter(Player p) {
      return p.getWorld().getPlayers();
    }

    @Override
    public boolean onlyHere() {
      return true;
    }

    public CacheFilter reConstruct(String s) {
      return new WorldFilter();
    }
  }

  public static class RadialFilter extends NeedsPlayer {
    private final int radius;

    public RadialFilter(int radius) {
      super(Pattern.compile("r(\\d+)"), "Radial", 1);
      this.radius = radius;
    }

    public RadialFilter() {
      this(0);
    }

    public CacheFilter reConstruct(String s) {
      var m = getRegexKey().matcher(s);
      if (!m.find()) return new RadialFilter(0);
      try {
        return new RadialFilter(Integer.parseInt(m.group(1)));
      } catch (NumberFormatException e) {
        // Only digits match, so this is a radius beyond int range: no effective limit.
        return new RadialFilter(Integer.MAX_VALUE);
      }
    }

    @Override
    public boolean onlyHere() {
      return true;
    }

    /**
     * On Folia other players tick on other region threads, so one may change worlds between {@code
     * getPlayers()} and {@code getLocation()}. Each location is read once and a player now in
     * another world is left out, instead of {@link org.bukkit.Location#distance} throwing.
     */
    @Override
    List<Player> filter(Player p) {
      var origin = p.getLocation();
      return p.getWorld().getPlayers().stream()
          .filter(
              o -> {
                var location = o.getLocation();
                return Objects.equals(location.getWorld(), origin.getWorld())
                    && location.distance(origin) <= radius;
              })
          .toList();
    }
  }

  public static class SelfFilter extends NeedsPlayer {
    public SelfFilter() {
      super(Pattern.compile("s"), "Self", 0);
    }

    @Override
    List<Player> filter(Player p) {
      return Bukkit.getOnlinePlayers().stream()
          .map(OfflinePlayer::getPlayer)
          .filter(Objects::nonNull)
          .filter(o -> !o.equals(p))
          .toList();
    }

    public CacheFilter reConstruct(String s) {
      return new SelfFilter();
    }
  }

  /** Players who hold a permission: {@code permduels.join;}. */
  public static class PermissionFilter extends CacheFilter {
    private final String permission;

    public PermissionFilter() {
      this("");
    }

    private PermissionFilter(String permission) {
      super(Pattern.compile("perm([^;]+);"), "Permission", 1);
      this.permission = permission;
    }

    @Override
    public List<Player> filter(Viewer viewer) {
      return Bukkit.getOnlinePlayers().stream()
          .<Player>map(o -> o)
          .filter(o -> o.hasPermission(permission))
          .toList();
    }

    @Override
    public CacheFilter reConstruct(String s) {
      var m = getRegexKey().matcher(s);
      return new PermissionFilter(m.find() ? m.group(1).trim() : "");
    }
  }

  /** A part that says where to look, not for whom. {@link PromptPlayerSource} acts on it. */
  abstract static class Where extends CacheFilter {
    private Where(Pattern regexKey, String configKey) {
      super(regexKey, configKey);
    }

    @Override
    public List<Player> filter(Viewer viewer) {
      return List.copyOf(Bukkit.getOnlinePlayers());
    }
  }

  /** Players of the whole network: {@code n}. */
  static final class NetworkFilter extends Where {
    NetworkFilter() {
      super(Pattern.compile("n"), "Network");
    }

    @Override
    public CacheFilter reConstruct(String s) {
      return this;
    }
  }

  /**
   * Players of some servers, or groups of servers: {@code srvsurvival,creative;}. Without a name,
   * {@code srv;} means the viewer's own server.
   */
  static final class ServerFilter extends Where {
    private final List<String> servers;

    ServerFilter() {
      this(List.of());
    }

    private ServerFilter(List<String> servers) {
      super(Pattern.compile("srv([^;]*);"), "Server");
      this.servers = servers;
    }

    List<String> servers() {
      return servers;
    }

    @Override
    public boolean onlyHere() {
      return servers.isEmpty();
    }

    @Override
    public CacheFilter reConstruct(String s) {
      var m = getRegexKey().matcher(s);
      if (!m.matches()) return new ServerFilter();
      return new ServerFilter(
          Arrays.stream(m.group(1).split(","))
              .map(String::strip)
              .filter(name -> !name.isEmpty())
              .toList());
    }
  }
}

package dev.cyr1en.promptproxy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** The proxy's config.yml. Every setting is optional. */
record ProxyConfig(
    Set<String> menuCommands,
    boolean showUnreported,
    Map<String, List<String>> groups,
    Map<String, Listed> servers) {

  /** How one server is shown. {@code permission} is empty when everyone may know about it. */
  record Listed(String title, String icon, boolean hidden, String permission) {}

  static ProxyConfig read(Path file) throws IOException {
    Map<?, ?> root = Map.of();
    if (Files.exists(file)) {
      try (var in = Files.newBufferedReader(file)) {
        var loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
        if (loaded instanceof Map<?, ?> map) root = map;
      }
    }
    var groups = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
    section(root, "groups").forEach((name, list) -> groups.put(String.valueOf(name), texts(list)));
    var servers = new LinkedHashMap<String, Listed>();
    section(root, "servers")
        .forEach(
            (name, value) -> {
              var s = value instanceof Map<?, ?> map ? map : Map.of();
              servers.put(
                  String.valueOf(name).toLowerCase(Locale.ROOT),
                  new Listed(
                      text(s, "name", String.valueOf(name)),
                      text(s, "icon", ""),
                      Boolean.TRUE.equals(s.get("hidden")),
                      text(s, "permission", "")));
            });
    var menus = root.get("menu-commands");
    return new ProxyConfig(
        (menus == null ? List.of("server") : texts(menus))
            .stream().map(c -> c.toLowerCase(Locale.ROOT)).collect(Collectors.toSet()),
        Boolean.TRUE.equals(root.get("show-unreported-players")),
        groups,
        servers);
  }

  Listed server(String name) {
    return servers.getOrDefault(name.toLowerCase(Locale.ROOT), new Listed(name, "", false, ""));
  }

  /** The order the owner wrote the servers in, then the rest by name. */
  Comparator<String> order() {
    var written = List.copyOf(servers.keySet());
    return Comparator.comparingInt(
            (String name) -> {
              int at = written.indexOf(name.toLowerCase(Locale.ROOT));
              return at < 0 ? written.size() : at;
            })
        .thenComparing(String.CASE_INSENSITIVE_ORDER);
  }

  /** The servers a name in a filter means: one server, or a group. Empty when it is neither. */
  List<String> expand(String name, Collection<String> known) {
    var wanted = groups.getOrDefault(name, List.of(name));
    return known.stream().filter(k -> wanted.stream().anyMatch(k::equalsIgnoreCase)).toList();
  }

  private static Map<?, ?> section(Map<?, ?> root, String key) {
    return root.get(key) instanceof Map<?, ?> map ? map : Map.of();
  }

  private static List<String> texts(Object value) {
    return value instanceof List<?> list
        ? list.stream().map(String::valueOf).toList()
        : List.of(String.valueOf(value));
  }

  private static String text(Map<?, ?> map, String key, String otherwise) {
    var value = map.get(key);
    return value == null ? otherwise : String.valueOf(value);
  }
}

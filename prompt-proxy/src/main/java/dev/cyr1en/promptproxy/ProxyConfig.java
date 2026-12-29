package dev.cyr1en.promptproxy;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;

/**
 * The proxy's config.yml. Every setting is optional, but one that is written has to make sense: a
 * typo in {@code hidden} would otherwise show a server that the owner meant to hide.
 */
record ProxyConfig(
    Set<String> menuCommands,
    boolean showUnreported,
    Map<String, List<String>> groups,
    Map<String, Listed> servers) {

  /** How one server is shown. {@code permission} is empty when everyone may know about it. */
  record Listed(String title, String icon, boolean hidden, String permission) {}

  static final ProxyConfig DEFAULTS = new ProxyConfig(Set.of("server"), false, Map.of(), Map.of());

  /**
   * @throws IllegalArgumentException if it is not a config.yml, with the reason for the owner
   */
  static ProxyConfig parse(String yaml) {
    var root = section("config.yml", load(yaml));
    only("config.yml", root, "menu-commands", "show-unreported-players", "groups", "servers");

    var menus =
        !root.containsKey("menu-commands")
            ? DEFAULTS.menuCommands
            : texts("menu-commands", root.get("menu-commands")).stream()
                .map(ProxyConfig::command)
                .collect(Collectors.toCollection(LinkedHashSet::new));

    var groups = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
    section("groups", root.get("groups"))
        .forEach(
            (name, list) ->
                add("groups", groups, text("groups", name), members("groups." + name, list)));

    var servers = new LinkedHashMap<String, Listed>();
    section("servers", root.get("servers"))
        .forEach(
            (name, s) -> add("servers", servers, key(text("servers", name)), listed("" + name, s)));

    return new ProxyConfig(
        menus,
        flag("show-unreported-players", root.get("show-unreported-players")),
        groups,
        servers);
  }

  private static String command(String written) {
    var command =
        (written.startsWith("/") ? written.substring(1) : written).toLowerCase(Locale.ROOT);
    if (command.chars().noneMatch(Character::isWhitespace)) return command;
    throw new IllegalArgumentException(
        "menu-commands takes only the first word of a command, not \"" + written + '"');
  }

  /** Upper and lower case do not matter, so the second would silently replace the first. */
  private static <T> void add(String where, Map<String, T> all, String name, T value) {
    if (all.put(name, value) == null) return;
    throw new IllegalArgumentException(
        where + "." + name + " is there twice, in upper and lower case");
  }

  private static List<String> members(String where, Object value) {
    var members = texts(where, value);
    if (!members.isEmpty()) return members;
    throw new IllegalArgumentException(where + " names no servers");
  }

  private static Listed listed(String name, Object value) {
    var where = "servers." + name;
    var server = section(where, value);
    only(where, server, "name", "icon", "hidden", "permission");
    return new Listed(
        text(where + ".name", server.get("name"), name),
        text(where + ".icon", server.get("icon"), ""),
        flag(where + ".hidden", server.get("hidden")),
        text(where + ".permission", server.get("permission"), ""));
  }

  Listed server(String name) {
    return servers.getOrDefault(key(name), new Listed(name, "", false, ""));
  }

  /** The order the owner wrote the servers in, then the rest by name. */
  Comparator<String> order() {
    var written = List.copyOf(servers.keySet());
    return Comparator.comparingInt(
            (String name) -> {
              int at = written.indexOf(key(name));
              return at < 0 ? written.size() : at;
            })
        .thenComparing(String.CASE_INSENSITIVE_ORDER);
  }

  /** The servers a name in a filter means: one server, or a group. Empty when it is neither. */
  List<String> expand(String name, Collection<String> known) {
    var wanted = groups.getOrDefault(name, List.of(name));
    return known.stream().filter(k -> wanted.stream().anyMatch(k::equalsIgnoreCase)).toList();
  }

  private static String key(String server) {
    return server.toLowerCase(Locale.ROOT);
  }

  // ---- Reading ------------------------------------------------------------------------------

  private static Object load(String yaml) {
    var options = new LoaderOptions();
    options.setAllowDuplicateKeys(false);
    try {
      return new Yaml(new SafeConstructor(options)).load(yaml);
    } catch (MarkedYAMLException e) {
      var at = e.getProblemMark();
      throw new IllegalArgumentException(
          (at == null ? "" : "line " + (at.getLine() + 1) + ": ") + e.getProblem(), e);
    }
  }

  private static Map<?, ?> section(String where, Object value) {
    if (value == null) return Map.of();
    if (value instanceof Map<?, ?> map) return map;
    throw new IllegalArgumentException(where + " has to be a section with settings below it");
  }

  private static void only(String where, Map<?, ?> section, String... known) {
    for (var key : section.keySet()) {
      if (!List.of(known).contains(String.valueOf(key))) {
        throw new IllegalArgumentException(
            where + " has no setting \"" + key + "\", only " + String.join(", ", known));
      }
    }
  }

  private static List<String> texts(String where, Object value) {
    if (value == null) return List.of();
    var entries = value instanceof List<?> list ? list : List.of(value);
    return entries.stream().map(entry -> entry(where, entry)).toList();
  }

  private static String entry(String where, Object value) {
    var text = text(where, value);
    if (!text.contains(",")) return text;
    // Without the brackets, YAML reads a whole list as one text.
    throw new IllegalArgumentException(where + ": put a list in brackets, as in [" + text + "]");
  }

  private static String text(String where, Object value, String otherwise) {
    return value == null ? otherwise : text(where, value);
  }

  /** YAML reads an unquoted 1.20 as the number 1.2, which would be another server. */
  private static String text(String where, Object value) {
    if (value instanceof String text) return text;
    throw new IllegalArgumentException(where + " has to be text. Put " + value + " in quotes.");
  }

  private static boolean flag(String where, Object value) {
    if (value == null) return false;
    if (value instanceof Boolean flag) return flag;
    throw new IllegalArgumentException(where + " has to be true or false");
  }
}

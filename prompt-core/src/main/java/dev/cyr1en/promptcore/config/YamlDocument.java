package dev.cyr1en.promptcore.config;

import java.util.List;
import java.util.Set;

/**
 * A YAML document read by dotted paths: {@code "PlayerUI.Size"} is the key {@code Size} under
 * {@code PlayerUI}. A backslash escapes the next character, so {@code a\.b} is the single key
 * {@code a.b}; build paths from keys found in the file with {@link #path}.
 */
public interface YamlDocument {

  /**
   * Builds a path from key segments, escaping dots and backslashes in each, so a key that itself
   * contains a dot (a permission group named {@code build.tools}) stays one segment. Use it for
   * every segment that comes from the file, such as a key returned by {@link #getKeys}.
   */
  static String path(String... segments) {
    var path = new StringBuilder();
    for (String segment : segments) {
      if (!path.isEmpty()) path.append('.');
      path.append(segment.replace("\\", "\\\\").replace(".", "\\."));
    }
    return path.toString();
  }

  Object get(String nodeName);

  String getString(String nodeName);

  int getInt(String nodeName);

  double getDouble(String nodeName);

  boolean getBoolean(String nodeName);

  List<?> getList(String nodeName);

  /**
   * Returns the list at a path for a setting whose elements have the given type. For {@code String}
   * elements, an implementation may return plain YAML scalars such as {@code no} or {@code 007} as
   * written rather than as the boolean or number YAML would type them.
   */
  default List<?> getList(String nodeName, Class<?> elementType) {
    return getList(nodeName);
  }

  Set<String> getKeys(String nodeName);

  void set(String nodeName, Object value, String[] comments);

  void setComments(String nodeName, String[] comments);
}

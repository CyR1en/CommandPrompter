package dev.cyr1en.promptcore.config;

import java.util.List;
import java.util.Set;

public interface YamlDocument {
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

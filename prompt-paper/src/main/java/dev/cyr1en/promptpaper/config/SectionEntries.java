package dev.cyr1en.promptpaper.config;

import dev.cyr1en.promptcore.config.YamlDocument;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The entries of a YAML mapping whose keys the admin chooses, read once while its file loads. An
 * entry of the wrong kind does not stop the load: each lookup that needs it throws its error.
 */
public final class SectionEntries<T> {

  private final Supplier<Map<String, Supplier<T>>> entries;

  private SectionEntries(Supplier<Map<String, Supplier<T>>> entries) {
    this.entries = entries;
  }

  /**
   * Reads every entry of a section.
   *
   * @param section the dotted path of the mapping
   * @param entryAt reads the entry at a dotted path
   */
  static <T> SectionEntries<T> read(
      YamlDocument document, String section, Function<String, T> entryAt) {
    return new SectionEntries<>(
        readNow(
            () -> {
              var entries = new LinkedHashMap<String, Supplier<T>>();
              var keys = document.getKeys(section);
              if (keys == null) return entries;
              for (var key : keys) {
                var path = section + "." + YamlDocument.path(key);
                entries.put(key, readNow(() -> entryAt.apply(path)));
              }
              return entries;
            }));
  }

  /** Reads now, and returns a supplier that gives the value or throws the error on every call. */
  private static <V> Supplier<V> readNow(Supplier<V> read) {
    try {
      var value = read.get();
      return () -> value;
    } catch (RuntimeException | StackOverflowError e) {
      // An alias can make a list contain itself, and then reading it as text never ends.
      return () -> {
        throw e;
      };
    }
  }

  /**
   * Returns the keys in file order.
   *
   * @throws RuntimeException if the section is not a mapping
   */
  public Set<String> keys() {
    return Collections.unmodifiableSet(entries.get().keySet());
  }

  /**
   * Returns the entry of a key, or null when the section has no such key or gives it no value.
   *
   * @throws RuntimeException if the section is not a mapping or the entry is of the wrong kind
   */
  public T get(String key) {
    var entry = entries.get().get(key);
    return entry != null ? entry.get() : null;
  }
}

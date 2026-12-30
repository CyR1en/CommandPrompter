package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Order;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What the owner's two files say. Both change together, or not at all.
 *
 * @param accepted the last presets that a server could use. Only servers find some mistakes. Then
 *     they go on with the file they had, so its commands have to run here as well.
 */
record Settings(ProxyConfig config, SharedPresets presets, SharedPresets accepted) {
  static final Settings DEFAULTS =
      new Settings(ProxyConfig.DEFAULTS, SharedPresets.NONE, SharedPresets.NONE);

  /** Named so that nobody takes it for the file to edit. */
  private static final String LAST_GOOD = "last-good-presets.cache";

  private interface Reader<T> {
    T read(Path file) throws IOException;
  }

  /**
   * Reads config.yml and presets.json. Either may be missing.
   *
   * @throws IOException if one of them cannot be used, with the reason and the file
   */
  static Settings read(Path folder) throws IOException {
    var config = config(folder);
    var presets = presets(folder.resolve("presets.json"));
    // Where nothing is shared, no server could find a mistake.
    boolean none = presets.hash.equals(Message.NO_PRESETS);
    return new Settings(config, presets, none ? presets : lastGood(folder));
  }

  /**
   * As {@link #read}, but with the presets that worked last. For a start with a broken
   * presets.json: without them, every server would drop the copy it has.
   */
  static Settings readLastGood(Path folder) throws IOException {
    if (!Files.exists(folder.resolve(LAST_GOOD))) {
      throw new IOException("there are no earlier presets");
    }
    var presets = presets(folder.resolve(LAST_GOOD));
    return new Settings(config(folder), presets, presets);
  }

  private static SharedPresets lastGood(Path folder) {
    try {
      return presets(folder.resolve(LAST_GOOD));
    } catch (IOException e) {
      // Nobody edits this file. If something broke it, there is only nothing to fall back on.
      return SharedPresets.NONE;
    }
  }

  /** These settings once a server has said that it can use the given presets. */
  Settings accept(SharedPresets usable) {
    return new Settings(config, presets, usable);
  }

  /** Keeps the accepted presets for the next time they are read. */
  void keep(Path folder) throws IOException {
    var copy = folder.resolve(LAST_GOOD);
    if (accepted == SharedPresets.NONE) Files.deleteIfExists(copy);
    else accepted.save(copy);
  }

  /** The command that a server means, or null if neither version of the file says the same. */
  SharedPresets.Action action(Order order) {
    var action = presets.action(order);
    return action != null ? action : accepted.action(order);
  }

  private static ProxyConfig config(Path folder) throws IOException {
    return read(
        folder.resolve("config.yml"),
        ProxyConfig.DEFAULTS,
        file -> ProxyConfig.parse(Files.readString(file)));
  }

  private static SharedPresets presets(Path file) throws IOException {
    return read(file, SharedPresets.NONE, f -> new SharedPresets(Files.readAllBytes(f)));
  }

  private static <T> T read(Path file, T otherwise, Reader<T> reader) throws IOException {
    if (!Files.exists(file)) return otherwise;
    try {
      return reader.read(file);
    } catch (CharacterCodingException e) {
      throw new IOException("the file is not saved as UTF-8 (in " + file + ")", e);
    } catch (FileSystemException e) {
      // Its message is only the path.
      var why =
          e instanceof AccessDeniedException ? "not allowed to read the file" : "" + e.getReason();
      throw new IOException(why + " (in " + file + ")", e);
    } catch (IOException | RuntimeException e) {
      throw new IOException(e.getMessage() + " (in " + file + ")", e);
    }
  }

  /** What is in effect now, for the owner who just reloaded. */
  List<String> describe(Settings before, Collection<String> known) {
    var lines = new ArrayList<String>();
    if (presets.count == 0) {
      lines.add("No presets are shared: presets.json is missing, or there are none in it.");
    } else {
      lines.add(
          "presets.json shares "
              + presets.count
              + (presets.count == 1 ? " preset" : " presets")
              + (presets.hash.equals(before.presets.hash)
                  ? " and has not changed."
                  : " and is new. Every server gets it now, and /cmdpproxy status names those that"
                      + " cannot use it."));
    }
    lines.add(
        config.menuCommands().isEmpty()
            ? "Menus may not start a proxy command."
            : "Menus may start: " + String.join(", ", config.menuCommands()));
    var restricted =
        config.servers().entrySet().stream()
            .filter(s -> s.getValue().hidden() || !s.getValue().permission().isEmpty())
            .map(s -> s.getKey() + (s.getValue().hidden() ? "" : " (needs a permission)"))
            .collect(Collectors.joining(", "));
    if (!restricted.isEmpty()) lines.add("Hidden servers: " + restricted);
    lines.addAll(mistakes(known));
    return lines;
  }

  /**
   * What works, but hardly as the owner wants it. A server that is meant to be hidden, but written
   * wrong or renamed since, is not hidden.
   */
  List<String> mistakes(Collection<String> known) {
    var mistakes = new ArrayList<>(presets.warning.stream().toList());
    var unknown = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
    Stream.concat(
            config.servers().keySet().stream(),
            config.groups().values().stream().flatMap(List::stream))
        .forEach(unknown::add);
    known.forEach(unknown::remove);
    if (!unknown.isEmpty()) {
      mistakes.add(
          "config.yml names servers this proxy does not have: " + String.join(", ", unknown));
    }
    return mistakes;
  }
}

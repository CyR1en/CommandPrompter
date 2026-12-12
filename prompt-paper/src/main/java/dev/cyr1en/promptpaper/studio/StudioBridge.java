package dev.cyr1en.promptpaper.studio;

import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.StudioPresetStore;
import java.net.URI;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Owns at most one invitation or editor. No socket or thread exists until the console opts in. */
public final class StudioBridge implements AutoCloseable {
  static final String DEFAULT_ORIGIN = "https://cmdp.cyr1en.dev";
  private final StudioPresetStore store;
  private final String server;
  private final BooleanSupplier reloading;
  private final Consumer<String> console;
  private volatile StudioConnection current;
  private volatile boolean disabled;

  public StudioBridge(
      PresetRegistry registry, String server, BooleanSupplier reloading, Consumer<String> console) {
    this.store = new StudioPresetStore(registry);
    this.server = server;
    this.reloading = reloading;
    this.console = console;
  }

  public synchronized void start() {
    if (disabled || reloading.getAsBoolean()) {
      console.accept("Studio is unavailable during reload or shutdown.");
      return;
    }
    if (current != null) {
      status();
      return;
    }
    URI origin;
    try {
      origin = origin(System.getProperty("commandprompter.studio.origin", DEFAULT_ORIGIN));
    } catch (IllegalArgumentException invalid) {
      console.accept("Invalid Studio origin. Use an HTTPS origin without a path.");
      return;
    }
    var connection =
        new StudioConnection(origin, store, server, console, this::isCurrent, this::finished);
    current = connection;
    console.accept("Connecting to " + origin + " for a one-time Studio link…");
    connection.start();
  }

  public void approve(String code) {
    withSession(session -> session.approve(code));
  }

  public void apply(String code) {
    withSession(session -> session.apply(code));
  }

  public void status() {
    withSession(StudioSession::status);
  }

  private void withSession(Consumer<StudioSession> action) {
    var connection = current;
    if (connection == null) console.accept("Studio is offline. Run cmdp studio to create a link.");
    else connection.withSession(action);
  }

  private boolean isCurrent(StudioConnection connection) {
    return current == connection && !disabled && !reloading.getAsBoolean();
  }

  private synchronized void finished(StudioConnection connection) {
    if (current == connection) current = null;
  }

  public synchronized void stop() {
    var connection = current;
    current = null;
    if (connection != null) connection.close();
  }

  @Override
  public synchronized void close() {
    disabled = true;
    stop();
  }

  // Only a server owner can set this JVM property. Never take an endpoint from a command or peer.
  static URI origin(String value) {
    var uri = URI.create(value);
    if (uri.getHost() == null
        || uri.getRawUserInfo() != null
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null
        || !uri.getRawPath().isEmpty()
        || !("https".equals(uri.getScheme())
            || ("http".equals(uri.getScheme())
                && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost())))) {
      throw new IllegalArgumentException("Expected a secure Studio origin");
    }
    return uri;
  }
}

package dev.cyr1en.promptpaper.studio;

import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.StudioPresetStore;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Outbound-only transport. Listener callbacks never touch Bukkit or perform disk IO. */
final class StudioConnection implements WebSocket.Listener, AutoCloseable {
  private static final long MAX_FRAME = PresetRegistry.MAX_FILE_SIZE_BYTES + 4096;
  private final URI origin;
  private final StudioPresetStore store;
  private final String server;
  private final Consumer<String> console;
  private final Predicate<StudioConnection> current;
  private final Consumer<StudioConnection> finished;
  private final ScheduledExecutorService worker =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("CommandPrompter-Studio").factory());
  private final AtomicBoolean closed = new AtomicBoolean();
  private final ByteArrayOutputStream fragments = new ByteArrayOutputStream();
  private volatile HttpClient client;
  private volatile WebSocket socket;
  private StudioCipher cipher;
  private StudioSession session;
  private boolean exchanged;

  StudioConnection(
      URI origin,
      StudioPresetStore store,
      String server,
      Consumer<String> console,
      Predicate<StudioConnection> current,
      Consumer<StudioConnection> finished) {
    this.origin = origin;
    this.store = store;
    this.server = server;
    this.console = console;
    this.current = current;
    this.finished = finished;
  }

  void start() {
    submit(
        () -> {
          cipher = new StudioCipher();
          var scheme = origin.getScheme().equals("https") ? "wss" : "ws";
          var uri = URI.create(scheme + "://" + origin.getRawAuthority() + "/live/v1/plugin");
          client =
              HttpClient.newBuilder()
                  .connectTimeout(Duration.ofSeconds(10))
                  .followRedirects(HttpClient.Redirect.NEVER)
                  .build();
          if (closed.get()) {
            client.shutdownNow();
            return;
          }
          socket =
              client
                  .newWebSocketBuilder()
                  .connectTimeout(Duration.ofSeconds(10))
                  .buildAsync(uri, this)
                  .orTimeout(12, TimeUnit.SECONDS)
                  .join();
          if (closed.get()) {
            socket.abort();
            return;
          }
          send(cipher.room());
          long deadline = now() + 12;
          worker.scheduleAtFixedRate(
              () ->
                  run(
                      () -> {
                        if (session != null) session.tick();
                        else if (now() >= deadline) close();
                      }),
              1,
              1,
              TimeUnit.SECONDS);
        });
  }

  void withSession(Consumer<StudioSession> action) {
    submit(
        () -> {
          if (session == null)
            console.accept("Studio is connecting. Run cmdp studio stop to cancel.");
          else action.accept(session);
        });
  }

  @Override
  public void onOpen(WebSocket webSocket) {
    if (closed.get()) webSocket.abort();
    else webSocket.request(1);
  }

  @Override
  public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
    if (closed.get() || data.remaining() > MAX_FRAME - fragments.size()) {
      close();
      return null;
    }
    var part = new byte[data.remaining()];
    data.get(part);
    fragments.writeBytes(part);
    if (!last) {
      webSocket.request(1);
      return null;
    }
    var message = fragments.toByteArray();
    fragments.reset();
    // Backpressure applies through decryption, validation, commit and acknowledgement.
    submit(
        () -> {
          accept(message);
          if (!closed.get()) webSocket.request(1);
        });
    return null;
  }

  private void accept(byte[] frame) throws Exception {
    if (session == null) {
      if (frame.length != 1 || frame[0] != 1) {
        close();
        return;
      }
      session =
          new StudioSession(
              store,
              server,
              () -> !closed.get() && current.test(this),
              this::sendEncrypted,
              console,
              this::close,
              StudioConnection::now);
      console.accept(
          "Open this one-time link within 2 minutes. Run the approval command from your own Studio tab here in the console.");
      console.accept(origin + "/#live=" + cipher.invitation());
    } else if (!exchanged) {
      cipher.accept(frame);
      exchanged = true;
      send(cipher.publicKey());
    } else {
      session.receive(cipher.decrypt(frame));
    }
  }

  private void sendEncrypted(String text) {
    if (!exchanged || closed.get()) return;
    try {
      send(cipher.encrypt(text));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Could not secure the Studio message", e);
    }
  }

  private void send(byte[] frame) {
    socket.sendBinary(ByteBuffer.wrap(frame), true).orTimeout(10, TimeUnit.SECONDS).join();
  }

  private static long now() {
    return TimeUnit.NANOSECONDS.toSeconds(System.nanoTime());
  }

  @Override
  public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
    close();
    return null;
  }

  @Override
  public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
    close();
    return null;
  }

  @Override
  public void onError(WebSocket webSocket, Throwable error) {
    close();
  }

  private void submit(Task task) {
    try {
      worker.execute(() -> run(task));
    } catch (RejectedExecutionException ignored) {
      // Revoked while an outstanding socket callback was returning.
    }
  }

  private void run(Task task) {
    if (closed.get()) return;
    try {
      task.run();
    } catch (Exception failure) {
      if (!closed.get()) {
        console.accept(
            session == null
                ? "Studio could not connect. Check outbound WebSocket access to " + origin + "."
                : "Studio stopped after a connection or message error.");
      }
      close();
    }
  }

  @Override
  public void close() {
    if (!closed.compareAndSet(false, true)) return;
    finished.accept(this);
    var active = socket;
    if (active != null) active.abort();
    var http = client;
    if (http != null) http.shutdownNow();
    worker.shutdownNow();
    console.accept("Studio disconnected. Run cmdp studio to pair again.");
  }

  @FunctionalInterface
  private interface Task {
    void run() throws Exception;
  }
}

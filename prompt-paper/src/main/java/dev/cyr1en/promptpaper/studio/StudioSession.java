package dev.cyr1en.promptpaper.studio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.StudioPresetStore;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * One console-approved editing session. All calls are serialized on the connection worker. The peer
 * has no operation to approve its own pairing or a change to actions.
 */
final class StudioSession {
  private static final int PAIR_SECONDS = 120;
  private static final int REVIEW_SECONDS = 120;
  private static final int IDLE_SECONDS = 15 * 60;
  private static final int MAX_SECONDS = 60 * 60;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final StudioPresetStore store;
  private final String server;
  private final BooleanSupplier authorized;
  private final Consumer<String> send;
  private final Consumer<String> console;
  private final Runnable disconnect;
  private final LongSupplier clock;
  private long expires;
  private long absolute;
  private long nextCheck;
  private String code;
  private String base;
  private boolean changed;

  private record Review(StudioPresetStore.Change change, String code, long expires) {}

  private Review pending;
  private boolean ended;

  StudioSession(
      StudioPresetStore store,
      String server,
      BooleanSupplier authorized,
      Consumer<String> send,
      Consumer<String> console,
      Runnable disconnect,
      LongSupplier clock) {
    this.store = store;
    this.server = server;
    this.authorized = authorized;
    this.send = send;
    this.console = console;
    this.disconnect = disconnect;
    this.clock = clock;
    expires = clock.getAsLong() + PAIR_SECONDS;
  }

  void receive(String message) {
    if (!valid()) return;
    if (base == null) {
      if (code != null || !message.equals("hello")) {
        end("invalid");
        return;
      }
      code = String.format(Locale.ROOT, "%08d", RANDOM.nextInt(100_000_000));
      var verification = event("verify");
      verification.addProperty("code", code);
      send.accept(verification.toString());
      console.accept(
          "A browser is waiting. Check the code in your own Studio tab and run cmdp studio approve <code>. Only approve a browser you trust to edit presets.");
      return;
    }
    touch();
    if (message.equals("touch")) {
      reply("active");
    } else if (message.equals("cancel")) {
      if (pending != null) {
        pending = null;
        reply("cancelled");
      }
    } else if (pending != null) {
      error("Finish or cancel the pending console review first.");
    } else if (message.equals("read")) {
      safely(this::snapshot);
    } else if (message.startsWith("save ") && message.length() > 70 && message.charAt(69) == '\n') {
      var expected = message.substring(5, 69);
      if (!expected.equals(base)) {
        conflict();
        return;
      }
      safely(
          () -> {
            var change = store.prepare(expected, message.substring(70));
            if (change.changesActions()) {
              var nonce = new byte[6];
              RANDOM.nextBytes(nonce);
              pending =
                  new Review(
                      change, HexFormat.of().formatHex(nonce), clock.getAsLong() + REVIEW_SECONDS);
              var review = event("review");
              review.addProperty("revision", change.revision());
              review.addProperty("code", pending.code());
              review.addProperty("reviewSeconds", REVIEW_SECONDS);
              send.accept(review.toString());
              console.accept(
                  "Studio requested changes to commands or approval gates (revision "
                      + change.revision().substring(0, 12)
                      + "). These can run as console. Review the matching revision in Studio before using its one-time apply command.");
            } else {
              commit(change);
            }
          });
    } else {
      end("invalid");
    }
  }

  /** Only the local console can reach this path. A wrong code consumes the invitation. */
  void approve(String candidate) {
    if (!valid()) return;
    if (code == null || base != null) {
      console.accept("No browser is awaiting approval.");
      return;
    }
    if (!code.equals(candidate)) {
      console.accept("Studio code did not match. Run cmdp studio to start over.");
      end("denied");
      return;
    }
    code = null;
    absolute = clock.getAsLong() + MAX_SECONDS;
    touch();
    safely(this::snapshot);
    if (base == null) {
      end("unavailable");
      return;
    }
    console.accept(
        "Studio connected. Server ID "
            + store.serverId()
            + ". Run cmdp studio stop to revoke access. The session expires after 15 minutes idle or one hour total.");
  }

  /** A review approves one validated document and is consumed even if the disk write fails. */
  void apply(String approval) {
    if (!valid()) return;
    var review = pending;
    if (review == null || clock.getAsLong() >= review.expires()) {
      console.accept("No current action changes awaiting review.");
      return;
    }
    pending = null;
    if (!review.code().equals(approval)) {
      console.accept("Studio review did not match. No changes applied.");
      error("The console code didn’t match. Review the changes and try again.");
      return;
    }
    safely(() -> commit(review.change()));
  }

  void status() {
    if (!valid()) return;
    String phase =
        pending != null
            ? "awaiting action review"
            : base != null
                ? "connected"
                : code != null ? "awaiting approval" : "waiting for your browser";
    console.accept(
        "Studio is "
            + phase
            + " ("
            + (expires - clock.getAsLong())
            + "s left). Server ID "
            + store.serverId()
            + ". Run cmdp studio stop to disconnect.");
  }

  void tick() {
    if (!valid() || base == null) return;
    long now = clock.getAsLong();
    if (pending != null && now >= pending.expires()) {
      pending = null;
      error("The action review expired. Your draft is still here.");
    }
    if (!changed && now >= nextCheck) {
      nextCheck = now + 5;
      try {
        if (!store.revision().equals(base)) conflict();
      } catch (IOException | IllegalArgumentException unavailable) {
        conflict();
      }
    }
  }

  private void snapshot() throws IOException {
    var document = store.read();
    base = document.revision();
    changed = false;
    nextCheck = clock.getAsLong() + 5;
    var metadata = event("snapshot");
    metadata.addProperty("revision", base);
    metadata.addProperty("server", server);
    metadata.addProperty("instance", document.instance().toString());
    metadata.addProperty("pendingActions", document.pendingActions());
    send.accept(metadata + "\n" + document.text());
  }

  private void commit(StudioPresetStore.Change change) throws IOException {
    store.commit(
        change,
        () -> {
          if (ended || !authorized.getAsBoolean() || clock.getAsLong() >= expires) {
            throw new IllegalStateException("Studio session revoked");
          }
        });
    base = change.revision();
    changed = false;
    var result = event("saved");
    result.addProperty("revision", base);
    send.accept(result.toString());
    console.accept(
        "Studio published presets.json ("
            + base.substring(0, 12)
            + "). The previous file is presets.before-studio.json.");
  }

  private void conflict() {
    changed = true;
    pending = null;
    reply("conflict");
  }

  private void touch() {
    expires = Math.min(absolute, clock.getAsLong() + IDLE_SECONDS);
  }

  private boolean valid() {
    if (ended) return false;
    if (!authorized.getAsBoolean() || clock.getAsLong() >= expires) {
      end("expired");
      return false;
    }
    return true;
  }

  private void end(String reason) {
    ended = true;
    pending = null;
    code = null;
    try {
      var info = event("ended");
      info.addProperty("reason", reason);
      send.accept(info.toString());
    } finally {
      disconnect.run();
    }
  }

  private JsonObject event(String type) {
    var info = new JsonObject();
    info.addProperty("type", type);
    info.addProperty("seconds", Math.max(0, expires - clock.getAsLong()));
    return info;
  }

  private void reply(String type) {
    send.accept(event(type).toString());
  }

  private void error(String message) {
    var info = event("error");
    info.addProperty("message", message);
    send.accept(info.toString());
  }

  private void safely(FileOperation operation) {
    try {
      operation.run();
    } catch (PresetRegistry.EditConflict conflict) {
      conflict();
    } catch (IOException io) {
      error("Check access to presets.json and the backup directory on the server.");
      console.accept("Studio file operation failed. Check the plugin directory and disk space.");
    } catch (PresetRegistry.PresetLoadException
        | IllegalArgumentException
        | JsonParseException invalid) {
      String message = store.validationMessage(invalid);
      error(message);
      console.accept(
          "Studio rejected a preset document. See the validation message in the paired browser.");
    }
  }

  @FunctionalInterface
  private interface FileOperation {
    void run() throws IOException;
  }
}

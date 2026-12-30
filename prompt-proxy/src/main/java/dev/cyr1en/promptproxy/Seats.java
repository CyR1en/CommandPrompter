package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Message;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Who is where, who may know about it, and how to reach them. Everything else builds on this. */
final class Seats<P> {
  static final CompletionStage<Void> DONE = CompletableFuture.completedFuture(null);

  /** How long another server, or a ping, may take. */
  static final long REPLY_MILLIS = 750;

  private static final long JOINING_NANOS = TimeUnit.SECONDS.toNanos(5);

  /** Far more than one player can keep a server busy with, and little enough to hold. */
  private static final int OPEN_LIMIT = 200;

  private static final int COMPLAINT_LIMIT = 5;
  private static final long COMPLAINT_MILLIS = 60_000;
  private static final Pattern UNPRINTABLE = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp}§]");

  final ProxyPlatform<P> proxy;
  private final Map<UUID, Seat> seats = new ConcurrentHashMap<>();
  private volatile Settings settings;

  Seats(ProxyPlatform<P> proxy, Settings settings) {
    this.proxy = proxy;
    this.settings = settings;
  }

  Settings settings() {
    return settings;
  }

  void use(Settings settings) {
    this.settings = settings;
  }

  /** Returns the seat this one replaces, or null. */
  Seat put(Seat seat) {
    return seats.put(seat.player, seat);
  }

  boolean remove(Seat seat) {
    return seats.remove(seat.player, seat);
  }

  Seat get(UUID player) {
    return seats.get(player);
  }

  Seat of(P player) {
    return seats.get(proxy.id(player));
  }

  /** False once the player left, changed servers or was greeted again. */
  boolean current(Seat seat) {
    return seats.get(seat.player) == seat;
  }

  Stream<Seat> all() {
    return seats.values().stream();
  }

  Stream<Seat> on(String server) {
    return all().filter(s -> s.server.equals(server));
  }

  Seat find(String nameOrId) {
    try {
      return seats.get(UUID.fromString(nameOrId));
    } catch (IllegalArgumentException e) {
      return all().filter(s -> s.name.equalsIgnoreCase(nameOrId)).findFirst().orElse(null);
    }
  }

  // ---- Who may know -------------------------------------------------------------------------

  /**
   * The servers this player may know about: their own, and every one that is not hidden, not behind
   * a permission they lack and, on BungeeCord, not restricted for them. Its /glist skips those too.
   */
  Set<String> known(P viewer, Seat from) {
    var names = new HashSet<String>();
    names.add(from.server);
    for (var name : proxy.servers(viewer)) {
      var listed = settings.config().server(name);
      if (listed.hidden()) continue;
      var permission = listed.permission();
      if (permission.isEmpty() || proxy.allowed(viewer, permission)) names.add(name);
    }
    return names;
  }

  /** Whether someone who knows about these servers may know that the target is there. */
  boolean visible(Set<String> known, Seat target) {
    if (!known.contains(target.server)) return false;
    if (target.linked()) return target.look.shown();
    return settings.config().showUnreported() && !joining(target);
  }

  /** Names of servers and players that this viewer may not learn. Case does not matter in it. */
  Set<String> secrets(P viewer, Seat from) {
    var known = known(viewer, from);
    var seen = all().filter(seat -> visible(known, seat)).map(seat -> seat.name).toList();
    var names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    // Not only those with a seat: whoever is on no server yet may be about to join one vanished.
    proxy.players().stream().filter(name -> !seen.contains(name)).forEach(names::add);
    // Without this server in a list, one could tell that someone hidden has its name.
    known.forEach(names::remove);
    proxy.servers().stream().filter(name -> !known.contains(name)).forEach(names::add);
    return names;
  }

  /** Whether the server may still answer the greeting. */
  boolean joining(Seat seat) {
    return seat.contact == Seat.Contact.SILENT && proxy.nanoTime() - seat.since < JOINING_NANOS;
  }

  // ---- Reaching them ------------------------------------------------------------------------

  /** Returns whether it was sent. */
  boolean send(Seat seat, Message message) {
    return send(seat, message, seat);
  }

  /**
   * @param by whose server chose what is in it. Problems count against them, or one server could
   *     use up what is logged about a player on another.
   */
  boolean send(Seat seat, Message message, Seat by) {
    if (seat == null || !current(seat)) return false;
    // Losing one only makes the question time out. Sending it would get the player disconnected.
    if (seat.send(message)) return true;
    complain(by, "A " + message.getClass().getSimpleName() + " message is too large to send");
    return false;
  }

  /**
   * Does something for a server. The work counts as open until its stage completes, and a server
   * that has too much open gets no answer, because each of them holds memory and a timer.
   */
  void work(Seat seat, Supplier<CompletionStage<?>> work) {
    if (seat.open.incrementAndGet() > OPEN_LIMIT) {
      seat.open.decrementAndGet();
      complain(seat, "Too many requests are open");
      return;
    }
    CompletionStage<?> done = null;
    try {
      done = work.get();
    } finally {
      if (done == null) seat.open.decrementAndGet();
    }
    done.whenComplete(
        (x, error) -> {
          seat.open.decrementAndGet();
          if (error != null) complain(seat, "Could not finish a request: " + error);
        });
  }

  /**
   * Counts what a server may do only so often within some time. Returns false if this is too much.
   * Then it does not count.
   */
  boolean within(int most, long millis, AtomicInteger used, int more) {
    if (used.addAndGet(more) > most) {
      used.addAndGet(-more);
      return false;
    }
    after(millis, () -> used.addAndGet(-more));
    return true;
  }

  CompletableFuture<Void> after(long millis, Runnable task) {
    var done = new CompletableFuture<Void>();
    proxy.later(
        () -> {
          try {
            task.run();
          } finally {
            done.complete(null);
          }
        },
        millis);
    return done;
  }

  void warn(String text) {
    proxy.warn(plain(text));
  }

  /** Logs what went wrong with one connection, but not so often that it could fill the console. */
  void complain(Seat about, String problem) {
    if (!within(COMPLAINT_LIMIT, COMPLAINT_MILLIS, about.complaints, 1)) return;
    boolean last = about.complaints.get() == COMPLAINT_LIMIT;
    warn(
        problem
            + " ("
            + about.name
            + " on "
            + about.server
            + ")"
            + (last ? ". Nothing more is logged about them for a minute." : ""));
  }

  /** Text from another side, safe to print: no control characters, line breaks or colours. */
  static String plain(String text) {
    return UNPRINTABLE.matcher(text).replaceAll("");
  }
}

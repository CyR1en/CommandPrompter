package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.ConfirmResult;
import dev.cyr1en.promptnetwork.Message.ListResult;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Lists players and checks picks. Each server answers for its own players, and only for those. */
final class Players<P> {
  private static final long MATCHES_NANOS = TimeUnit.SECONDS.toNanos(5);

  /**
   * How often one connection may do so within a second. Other servers go through all of their
   * players each time, on the thread that runs their game.
   */
  private static final int SEARCHES = 50;

  /**
   * Whose connection to ask a server over. Any of its players would do, but one whose client has
   * stopped reading keeps every answer from getting through. So connections that are known to work
   * come first, and they take turns: after a moment in which nobody answered, all of them look the
   * same.
   */
  private static final Comparator<Seat> BEST_CARRIER =
      Comparator.comparing((Seat seat) -> seat.lastAnswer)
          .thenComparingLong(seat -> seat.lastQuestion);

  /** A question sent over one connection. Only that connection may answer it, once. */
  private record Question(
      Seat carrier, Class<? extends Message> kind, CompletableFuture<Optional<Message>> answer) {}

  /** Who passed a filter, as each server said about its own players. */
  record Matches(
      String who,
      Set<String> servers,
      Map<String, Set<UUID>> byServer,
      List<String> silent,
      long at) {
    boolean has(Seat seat) {
      return byServer.getOrDefault(seat.server, Set.of()).contains(seat.player);
    }
  }

  private final Seats<P> seats;
  private final Map<Long, Question> questions = new ConcurrentHashMap<>();
  private final AtomicLong ids = new AtomicLong();

  Players(Seats<P> seats) {
    this.seats = seats;
  }

  CompletionStage<?> list(P viewer, Seat seat, Message.ListPlayers wanted) {
    if (tooLong(seat, wanted.who())) return Seats.DONE;
    var known = seats.known(viewer, seat);
    var servers = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    for (var name : wanted.servers()) {
      // One they may not know about has to look like one that does not exist.
      var meant = seats.settings().config().expand(name, known);
      if (meant.isEmpty()) {
        seats.send(seat, ListResult.unknown(wanted.request(), name));
        return Seats.DONE;
      }
      servers.addAll(meant);
    }
    Predicate<Seat> candidate =
        s ->
            (wanted.servers().isEmpty() || servers.contains(s.server))
                && !(wanted.withoutViewer() && s.player.equals(seat.player))
                && seats.visible(known, s);
    if (wanted.who().isEmpty()) {
      page(seat, wanted, candidate, List.of());
      return Seats.DONE;
    }
    var asked = seats.all().filter(candidate).map(s -> s.server).collect(Collectors.toSet());
    var last = seat.matches;
    boolean reuse =
        !wanted.fresh()
            && last != null
            && last.who().equals(wanted.who())
            && last.servers().equals(asked)
            && seats.proxy.nanoTime() - last.at() < MATCHES_NANOS;
    if (!reuse && tooOften(seat)) return Seats.DONE;
    var matches =
        reuse ? CompletableFuture.completedFuture(last) : matching(seat, wanted.who(), asked);
    return matches.thenAccept(m -> page(seat, wanted, candidate.and(m::has), m.silent()));
  }

  /** Asks each server which of its own players pass the filter. Pages reuse the answer briefly. */
  private CompletableFuture<Matches> matching(Seat viewer, String who, Set<String> servers) {
    var replies = new ConcurrentHashMap<String, Message.QueryResult>();
    var all = servers.stream().map(server -> matchingOn(server, viewer, who, replies));
    return CompletableFuture.allOf(all.toArray(CompletableFuture[]::new))
        .thenApply(
            x -> {
              var passing = new HashMap<String, Set<UUID>>();
              replies.forEach((server, reply) -> passing.put(server, Set.copyOf(reply.passing())));
              var silent =
                  servers.stream()
                      .filter(s -> !replies.containsKey(s) || !replies.get(s).complete())
                      .sorted()
                      .toList();
              return viewer.matches =
                  new Matches(who, servers, passing, silent, seats.proxy.nanoTime());
            });
  }

  private CompletableFuture<Void> matchingOn(
      String server, Seat viewer, String who, Map<String, Message.QueryResult> replies) {
    var carrier = carrier(server);
    if (carrier.isEmpty()) return CompletableFuture.completedFuture(null);
    return ask(
            viewer,
            carrier.get(),
            Message.QueryResult.class,
            id -> new Message.Query(id, viewer.player, viewer.name, who))
        .thenAccept(reply -> reply.ifPresent(r -> replies.put(server, r)));
  }

  private Optional<Seat> carrier(String server) {
    return seats.on(server).filter(Seat::linked).min(BEST_CARRIER);
  }

  private void page(
      Seat to, Message.ListPlayers asked, Predicate<Seat> wanted, List<String> silent) {
    var text = asked.text().toLowerCase(Locale.ROOT);
    var all =
        seats
            .all()
            .filter(wanted)
            .filter(s -> contains(s.name, text) || contains(s.server, text))
            .sorted(Comparator.comparing(s -> s.name, String.CASE_INSENSITIVE_ORDER))
            .toList();
    var rows =
        onPage(all, asked.offset(), asked.limit()).stream()
            .map(s -> new ListResult.Row(s.player, s.name, s.server, s.look.skin(), s.look.label()))
            .toList();
    seats.send(to, new ListResult(asked.request(), null, all.size(), silent, rows));
  }

  /** The part of a list that a server asked for, whatever numbers it sent. */
  static <T> List<T> onPage(List<T> all, int offset, int limit) {
    int from = Math.max(0, Math.min(offset, all.size()));
    int size = Math.max(0, Math.min(limit, Message.PAGE));
    return all.subList(from, Math.min(from + size, all.size()));
  }

  private static boolean contains(String value, String text) {
    return value.toLowerCase(Locale.ROOT).contains(text);
  }

  /** Finds one player, then asks their own server whether the pick still stands. */
  CompletionStage<?> confirm(P viewer, Seat seat, Message.Confirm asked) {
    if (tooLong(seat, asked.who())) return Seats.DONE;
    var target = seats.find(asked.target());
    var known = seats.known(viewer, seat);
    if (target == null || !on(target, asked.servers()) || !seats.visible(known, target)) {
      confirmed(seat, asked, null);
      return Seats.DONE;
    }
    if (!target.linked()) {
      // Only listed because the owner allows unreported players. Nobody there can check a filter.
      confirmed(seat, asked, asked.who().isEmpty() ? target : null);
      return Seats.DONE;
    }
    if (tooOften(seat)) return Seats.DONE;
    // Not simply over the target's connection: their client could keep them from being picked.
    return ask(
            seat,
            carrier(target.server).orElse(target),
            Message.CheckResult.class,
            id -> new Message.Check(id, target.player, seat.player, seat.name, asked.who()))
        .thenAccept(
            reply -> {
              // They may have vanished or left while their server was answering.
              var now = seats.get(target.player);
              boolean visible = now != null && seats.visible(known, now);
              if (visible && reply.isEmpty()) {
                seats.send(seat, ConfirmResult.noAnswer(asked.request()));
                return;
              }
              boolean stands = visible && reply.get().passes() && now.server.equals(target.server);
              confirmed(seat, asked, stands ? now : null);
            });
  }

  /** Whether the target is on one of these servers or groups. No names means anywhere. */
  private boolean on(Seat target, List<String> where) {
    var here = List.of(target.server);
    var config = seats.settings().config();
    return where.isEmpty() || where.stream().anyMatch(n -> !config.expand(n, here).isEmpty());
  }

  private void confirmed(Seat to, Message.Confirm asked, Seat target) {
    var found =
        target == null ? null : new ConfirmResult.Found(target.player, target.name, target.server);
    seats.send(to, new ConfirmResult(asked.request(), found));
  }

  // ---- Questions to one server --------------------------------------------------------------

  /** A filter is part of a command or a preset, so it is never longer than a whole command. */
  private boolean tooLong(Seat by, String who) {
    if (who.length() <= SharedPresets.LONGEST_COMMAND) return false;
    seats.complain(by, "Dropped a request with a filter that is too long");
    return true;
  }

  private boolean tooOften(Seat by) {
    if (seats.within(SEARCHES, 1_000, by.searches, 1)) return false;
    seats.complain(by, "Dropped a request because this server asks others too often");
    return true;
  }

  /** Completes with the answer, or with nothing when the time is up. */
  private <M extends Message> CompletableFuture<Optional<M>> ask(
      Seat by, Seat carrier, Class<M> kind, LongFunction<Message> question) {
    long id = ids.incrementAndGet();
    carrier.lastQuestion = id;
    var answer = new CompletableFuture<Optional<Message>>();
    questions.put(id, new Question(carrier, kind, answer));
    seats.after(
        Seats.REPLY_MILLIS,
        () -> {
          if (questions.remove(id) == null) return;
          carrier.lastAnswer = Seat.Answer.MISSING;
          answer.complete(Optional.empty());
        });
    seats.send(carrier, question.apply(id), by);
    return answer.thenApply(reply -> reply.map(kind::cast));
  }

  void answered(Seat seat, long id, Message answer) {
    var question = questions.get(id);
    if (question == null || question.carrier() != seat || !question.kind().isInstance(answer)) {
      return;
    }
    if (!questions.remove(id, question)) return;
    seat.lastAnswer = Seat.Answer.CAME;
    question.answer().complete(Optional.of(answer));
  }
}

package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Decision;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Questions to a player on another server. They follow the player who is asked, and end when the
 * one who asks moves on.
 *
 * <p>One lock guards all of it. Without it, a player who arrives while a question is being filed
 * would never be shown it.
 */
final class Approvals<P> {
  private static final int LONGEST_MILLIS = 3_600_000;

  /** An answered question counts as an open request for this long at most. */
  private static final long LOOK_MILLIS = 60_000;

  private static final class Ask {
    final long id;
    final Seat asker;
    final long request;
    final UUID target;
    final String text;
    final long until;
    Seat shownOn;

    Ask(long id, Seat asker, long request, UUID target, String text, long until) {
      this.id = id;
      this.asker = asker;
      this.request = request;
      this.target = target;
      this.text = text;
      this.until = until;
    }
  }

  private final Seats<P> seats;
  private final Map<Long, Ask> asks = new LinkedHashMap<>();
  private long ids;

  Approvals(Seats<P> seats) {
    this.seats = seats;
  }

  synchronized CompletionStage<?> ask(P asker, Seat seat, Message.Ask asked) {
    if (!seats.current(seat)) return Seats.DONE;
    withdraw(open -> open.asker == seat);
    var target = seats.find(asked.target());
    boolean reachable =
        target != null
            && (target.linked()
                ? seats.visible(seats.known(asker, seat), target)
                : asked.justLeft() && justLeft(asker, seat, target));
    if (!reachable) {
      seats.send(seat, new Message.AskResult(asked.request(), Decision.NOT_THERE));
      return Seats.DONE;
    }
    int millis = Math.max(1, Math.min(LONGEST_MILLIS, asked.millis()));
    long until = seats.proxy.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
    long id = ++ids;
    var ask = new Ask(id, seat, asked.request(), target.player, asked.text(), until);
    asks.put(id, ask);
    if (target.linked()) show(ask, target);
    return end(id);
  }

  /**
   * Ends a question when its time is up. A timer cannot be stopped, so this looks again and again
   * whether there still is one. It holds only the number, because it runs on after the answer.
   */
  private synchronized CompletionStage<?> end(long id) {
    var ask = asks.get(id);
    if (ask == null) return Seats.DONE;
    int left = millisLeft(ask);
    if (left <= 0) {
      tellCancelled(ask);
      finish(ask, Decision.TIMED_OUT);
      return Seats.DONE;
    }
    return seats.after(Math.min(left, LOOK_MILLIS), () -> {}).thenCompose(x -> end(id));
  }

  /**
   * Whether the target was on the asker's server a moment ago and may still turn up. Only that
   * server knew of them, so for anyone else this would give away who is online.
   */
  private boolean justLeft(P asker, Seat seat, Seat target) {
    return seat.server.equals(target.from)
        && seats.joining(target)
        && seats.known(asker, seat).contains(target.server);
  }

  /**
   * The player's server can show questions now, with the time that is left. After a reload it may
   * have been sent some right behind the greeting.
   */
  synchronized void linked(Seat seat) {
    changed(seat);
    if (!seats.current(seat)) return;
    for (var ask : about(seat)) {
      if (ask.shownOn != seat) show(ask, seat);
    }
  }

  /**
   * The player arrived somewhere, or their server says something new about them. For someone who
   * may not see them any more, that has to look as if they had left.
   */
  synchronized void changed(Seat seat) {
    if (!seats.current(seat)) return;
    for (var ask : about(seat)) {
      if (mayKnow(ask, seat)) continue;
      tellCancelled(ask);
      finish(ask, Decision.NOT_THERE);
    }
  }

  private boolean mayKnow(Ask ask, Seat target) {
    var asker = seats.proxy.byId(ask.asker.player);
    if (asker == null) return false;
    var known = seats.known(asker, ask.asker);
    // Where nobody can show it yet, the question waits. Whether they are vanished is not known.
    return target.linked() ? seats.visible(known, target) : known.contains(target.server);
  }

  private void show(Ask ask, Seat target) {
    int left = millisLeft(ask);
    if (left <= 0) return;
    ask.shownOn = target;
    var viewer = seats.proxy.byId(target.player);
    boolean named = viewer != null && seats.known(viewer, target).contains(ask.asker.server);
    seats.send(
        target,
        new Message.AskTarget(
            ask.id,
            ask.asker.player,
            ask.asker.name,
            named ? ask.asker.server : "",
            ask.text,
            left),
        ask.asker);
  }

  /** Rounded up, so that it is 0 only once the time is up. */
  private int millisLeft(Ask ask) {
    return (int) TimeUnit.NANOSECONDS.toMillis(ask.until - seats.proxy.nanoTime() + 999_999);
  }

  synchronized void answered(Seat seat, Message.Answer answer) {
    var ask = asks.get(answer.question());
    if (ask != null && ask.shownOn == seat) finish(ask, answer.decision());
  }

  synchronized void cancelled(Seat seat, long request) {
    withdraw(ask -> ask.asker == seat && ask.request == request);
  }

  /** The player who asked has left this seat. */
  synchronized void left(Seat seat) {
    withdraw(ask -> ask.asker == seat);
  }

  /** That server waits for no more answers, and has dropped the questions it showed. */
  synchronized void refused(Seat seat) {
    left(seat);
    for (var ask : about(seat)) ask.shownOn = null;
  }

  synchronized void quit(Seat seat) {
    left(seat);
    for (var ask : about(seat)) finish(ask, Decision.NOT_THERE);
  }

  synchronized void withdrawAll() {
    withdraw(ask -> true);
  }

  private List<Ask> about(Seat target) {
    return asks.values().stream().filter(a -> a.target.equals(target.player)).toList();
  }

  /** Takes questions back: their buttons stop working and nobody waits for an answer. */
  private void withdraw(Predicate<Ask> which) {
    asks.values()
        .removeIf(
            ask -> {
              if (!which.test(ask)) return false;
              tellCancelled(ask);
              return true;
            });
  }

  private void tellCancelled(Ask ask) {
    if (ask.shownOn != null) seats.send(ask.shownOn, new Message.AskCancel(ask.id));
  }

  private void finish(Ask ask, Decision decision) {
    asks.remove(ask.id);
    seats.send(ask.asker, new Message.AskResult(ask.request, decision));
  }
}

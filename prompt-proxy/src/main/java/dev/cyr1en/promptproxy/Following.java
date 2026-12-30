package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.FollowResult;
import dev.cyr1en.promptnetwork.Message.FollowResult.Stayed;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Moves a player to where someone else is and has their command run there. */
final class Following<P> {
  /** For the move, and once more for the command to run after it. */
  private static final long ARRIVAL_MILLIS = 10_000;

  /**
   * @param from where the player was when they asked
   * @param tasks what runs once the command has
   * @param decided set once, either by giving the command to the server or by giving up
   */
  private record Arrival(
      Seat from,
      long request,
      String server,
      Message.RunHere command,
      List<Commands.Task> tasks,
      AtomicBoolean decided) {}

  private final Seats<P> seats;
  private final Commands<P> commands;

  /** The players who are on their way. */
  private final Map<UUID, Arrival> arrivals = new ConcurrentHashMap<>();

  /** Commands that a server was told to run, by their number, until it says how they went. */
  private final Map<Long, Arrival> running = new ConcurrentHashMap<>();

  private final AtomicLong numbers = new AtomicLong();

  Following(Seats<P> seats, Commands<P> commands) {
    this.seats = seats;
    this.commands = commands;
  }

  CompletionStage<?> follow(P player, Seat seat, Message.Follow asked) {
    var target = seats.get(asked.target());
    // Also stops a move to a restricted server: BungeeCord's connect() does not look at that.
    if (target == null || !target.linked() || !seats.visible(seats.known(player, seat), target)) {
      return stayed(seat, asked, Stayed.GONE, "");
    }
    if (seat.leaving.waits()) return stayed(seat, asked, Stayed.REFUSED, Commands.IS_LEAVING);
    var label = Typed.label(asked.line());
    if (seats.proxy.owns(player, label)) {
      return stayed(seat, asked, Stayed.REFUSED, "the proxy runs " + label + ", not a server");
    }
    boolean here = target.server.equals(seat.server);
    // Before the typed line is used up, so that it still counts once the owner has changed this.
    if (!here && !seats.proxy.mayUseServerCommand(player)) {
      var problem = withoutServerCommand(label);
      if (problem != null) return stayed(seat, asked, Stayed.REFUSED, problem);
    }
    var tasks = commands.tasks(seat, asked.orders());
    var problem = commands.problem(seat, asked.line(), tasks);
    if (problem != null) return stayed(seat, asked, Stayed.REFUSED, problem);

    var arrival =
        new Arrival(
            seat,
            asked.request(),
            target.server,
            new Message.RunHere(
                numbers.incrementAndGet(),
                here ? asked.request() : 0,
                target.player,
                asked.line(),
                asked.sensitive()),
            tasks,
            new AtomicBoolean());
    var earlier = arrivals.put(seat.player, arrival);
    if (earlier != null) giveUp(earlier);
    var over = seats.after(ARRIVAL_MILLIS, () -> giveUp(arrival));
    if (here) {
      runHere(seat, arrival);
      return over;
    }
    seats
        .proxy
        .connect(player, target.server)
        .thenAccept(
            connected -> {
              if (!connected) giveUp(arrival);
            });
    return over;
  }

  /** Why a player who may not use {@code /server} cannot follow with this command, or null. */
  private String withoutServerCommand(String label) {
    var problem = "the player may not use /server";
    // The owner lists a command of the proxy for menus. That must not become a way around a
    // /server they took away.
    if (label.equals("server") || seats.proxy.has(label)) return problem;
    if (seats.settings().config().menuCommands().contains(label)) return null;
    return problem
        + ". To let everyone follow with this command, add "
        + label
        + " to menu-commands in the proxy's config.yml";
  }

  private CompletionStage<?> stayed(Seat to, Message.Follow asked, Stayed why, String reason) {
    seats.send(to, new FollowResult(asked.request(), why, reason));
    return Seats.DONE;
  }

  /** The server did not let the player in. The proxy may have said before that they are there. */
  void refused(UUID player, String server) {
    var arrival = arrivals.get(player);
    if (arrival != null && arrival.server().equals(server)) giveUp(arrival);
  }

  /** Forgets the command, and tells the server they are still on, if they are. */
  private void giveUp(Arrival arrival) {
    if (!arrival.decided().compareAndSet(false, true)) return;
    arrivals.remove(arrival.from().player, arrival);
    seats.send(arrival.from(), new FollowResult(arrival.request(), Stayed.CANNOT_JOIN, ""));
  }

  /** The player is on a new server. If it is not the one they followed someone to, that is over. */
  void moved(Seat to) {
    arrivals.computeIfPresent(to.player, (id, a) -> a.server().equals(to.server) ? a : null);
    running.values().removeIf(a -> isFor(a, to.player) && !a.server().equals(to.server));
  }

  void quit(Seat seat) {
    arrivals.remove(seat.player);
    running.values().removeIf(a -> isFor(a, seat.player));
  }

  private static boolean isFor(Arrival arrival, UUID player) {
    return arrival.from().player.equals(player);
  }

  /** The player's server has answered the greeting, so it can be told to run the command. */
  void linked(Seat seat) {
    var arrival = arrivals.get(seat.player);
    if (arrival != null && arrival.server().equals(seat.server)) runHere(seat, arrival);
  }

  /** Sent once. A reload greets the server again, and the command must not run twice. */
  private void runHere(Seat seat, Arrival arrival) {
    if (!arrival.decided().compareAndSet(false, true)) return;
    long number = arrival.command().number();
    running.put(number, arrival);
    arrivals.remove(seat.player, arrival);
    seats.after(ARRIVAL_MILLIS, () -> running.remove(number));
    seats.send(seat, arrival.command());
  }

  /**
   * The command ran, or failed, on the server the player followed someone to. Only that server can
   * say so, over the connection of that player.
   */
  CompletionStage<?> ran(Seat seat, Message.RanHere report) {
    var arrival = running.get(report.number());
    if (arrival == null || !isFor(arrival, seat.player) || !arrival.server().equals(seat.server)) {
      return Seats.DONE;
    }
    if (!running.remove(report.number(), arrival) || !report.succeeded()) return Seats.DONE;
    return commands.perform(seat, arrival.tasks());
  }
}

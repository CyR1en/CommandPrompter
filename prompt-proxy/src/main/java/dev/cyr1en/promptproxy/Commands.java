package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Order;
import dev.cyr1en.promptnetwork.Message.Orders;
import dev.cyr1en.promptnetwork.Message.Outcome;
import java.util.List;
import java.util.concurrent.CompletionStage;

/** Typed lines that go to a server's prompts, and finished commands and orders that come back. */
final class Commands<P> {
  /**
   * How many commands one connection may start within a second, on the proxy and on other servers.
   * No player gets near it, and without it one server could keep the consoles of all others busy.
   */
  private static final int STARTS = 50;

  private final Seats<P> seats;

  Commands(Seats<P> seats) {
    this.seats = seats;
  }

  /**
   * Remembers what a player typed, so that their server may finish it. Returns whether the proxy
   * has this command but the server's prompts have to come first.
   */
  boolean typed(P player, Seat seat, String line) {
    if (seat == null || !seat.linked()) return false;
    var typed = Typed.read(line, seat.look.open(), seat.look.close());
    if (typed == null) return false;
    // Also for a command of the server, which may be finished with -follow.
    seat.typed.remember(typed);
    return seats.proxy.owns(player, Typed.label(line));
  }

  CompletionStage<?> run(P player, Seat seat, Message.Run asked) {
    var line = asked.line();
    if (!seats.proxy.owns(player, Typed.label(line))) {
      seats.send(seat, new Message.RunResult(asked.request(), Outcome.NOT_MINE, ""));
      return Seats.DONE;
    }
    var presets = seats.settings().presets();
    var problem = problem(seat, line, presets, asked.orders());
    // Reply before running: the command may move the player off this server.
    seats.send(seat, new Message.RunResult(asked.request(), outcome(problem), text(problem)));
    if (problem != null) return Seats.DONE;
    return seats
        .proxy
        .run(player, line)
        .thenCompose(ran -> ran ? perform(seat, presets, asked.orders().list()) : Seats.DONE);
  }

  CompletionStage<?> actions(Seat seat, Message.Actions asked) {
    var presets = seats.settings().presets();
    var problem = presets.problem(asked.orders());
    if (problem == null) problem = tooMany(seat, asked.orders().list().size());
    seats.send(seat, new Message.ActionsResult(asked.request(), outcome(problem), text(problem)));
    return problem == null ? perform(seat, presets, asked.orders().list()) : Seats.DONE;
  }

  CompletionStage<?> complete(P player, Seat seat, Message.Complete asked) {
    return seats
        .proxy
        .complete(player, asked.line())
        .thenAccept(
            found -> {
              // Velocity's own /server offers every server there is.
              var secrets = seats.secrets(player, seat);
              var shown = found.stream().filter(text -> !secrets.contains(text));
              seats.send(
                  seat,
                  new Message.CompleteResult(
                      asked.request(), shown.limit(Message.CompleteResult.LIMIT).toList()));
            });
  }

  private static Outcome outcome(String problem) {
    return problem == null ? Outcome.ACCEPTED : Outcome.REFUSED;
  }

  private static String text(String problem) {
    return problem == null ? "" : problem;
  }

  /** Why a server may not finish this command, or null. A typed line is used up by a null. */
  String problem(Seat seat, String line, SharedPresets presets, Orders orders) {
    if (line.chars().anyMatch(Character::isISOControl)) {
      return "the command has control characters in it";
    }
    if (line.length() > SharedPresets.LONGEST_COMMAND) return "the command is too long";
    var problem = presets.problem(orders);
    if (problem == null) problem = tooMany(seat, 1 + orders.list().size());
    if (problem != null || allowed(seat, line)) return problem;
    return "the player did not type this, and " + Typed.label(line) + " is not on menu-commands";
  }

  private String tooMany(Seat seat, int more) {
    if (seats.within(STARTS, seat.commands, more)) return null;
    var problem = "the server started more than " + STARTS + " commands within a second";
    seats.complain(seat, "Refused a command because " + problem);
    return problem;
  }

  /** A server may only finish what the player typed, or what the owner lets menus start. */
  private boolean allowed(Seat seat, String line) {
    return seats.settings().config().menuCommands().contains(Typed.label(line))
        || seat.typed.finish(line);
  }

  /**
   * Runs shared commands one after the other. Each waits for the delays before it, then for its
   * own. They stay the ones that were checked, even if the file changes meanwhile.
   */
  CompletionStage<Void> perform(Seat by, SharedPresets presets, List<Order> orders) {
    if (orders.isEmpty()) return Seats.DONE;
    var order = orders.get(0);
    var rest = orders.subList(1, orders.size());
    var action = presets.actions.get(order.path());
    if (!action.onProxy()) {
      there(by, presets, order);
      // The other server waits out the action's own delay itself, since it has the same file.
      return pause(action).thenCompose(x -> perform(by, presets, rest));
    }
    return pause(action)
        .thenCompose(x -> onProxy(by, action, order))
        // The proxy logs a command that fails. The next one does not depend on it.
        .handle((ran, error) -> null)
        .thenCompose(x -> perform(by, presets, rest));
  }

  private CompletionStage<Void> pause(SharedPresets.Action action) {
    if (action.delayTicks() == 0) return Seats.DONE;
    return seats.after(action.delayTicks() * 50L, () -> {});
  }

  private CompletionStage<?> onProxy(Seat by, SharedPresets.Action action, Order order) {
    var line = action.line(order.values());
    if (action.console()) return seats.proxy.runAsConsole(line);
    var player = seats.proxy.byId(by.player);
    return player == null ? Seats.DONE : seats.proxy.run(player, line);
  }

  /** Hands a command to the server where the picked player is now. */
  private void there(Seat by, SharedPresets presets, Order order) {
    var seat = seats.get(order.picked());
    if (seat == null || !seat.linked()) {
      seats.complain(
          by, order.path() + " did not run: the picked player is not on a linked server");
      return;
    }
    var action = new Message.ActionsHere(presets.hash, by.name, order.path(), order.values());
    seats.send(seat, action, by);
  }
}

package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Order;
import dev.cyr1en.promptnetwork.Message.Orders;
import dev.cyr1en.promptnetwork.Message.Outcome;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Typed lines that go to a server's prompts, and finished commands and orders that come back. */
final class Commands<P> {
  /**
   * How many commands one connection may start within a second, on the proxy and on other servers.
   * No player gets near it, and without it one server could keep the consoles of all others busy.
   */
  private static final int STARTS = 50;

  /**
   * An accepted command runs within this time or never. The server says go at once, and waits
   * longer than this for the answer to that.
   */
  private static final long GO_MILLIS = 3_000;

  /**
   * A command that takes longer than this counts as one that went well. Most are over at once. One
   * that waits for the move it has started would not end before the server has heard of it, because
   * only then the player may go.
   */
  private static final long RUN_MILLIS = 1_000;

  /** How long a player stays on a server that does not say that they may leave. */
  private static final long STAY_MILLIS = 5_000;

  /** Why nothing starts while a move of the player waits. */
  static final String IS_LEAVING = "the player is about to go to another server";

  /** Why a shared command as the player did not run. */
  private static final String FORBIDDEN =
      "another plugin on the proxy cancelled it, or the player may not use it";

  private static final String LEFT_TO_SERVER =
      "another plugin on the proxy left it to the player's server";

  private static final CompletionStage<Boolean> NOT_RUN = CompletableFuture.completedFuture(false);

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

  /**
   * Checks a finished command. One that is accepted waits here until the server says {@link
   * Message.Go}. A client can hold back what its server says for as long as it likes, and the
   * server gives up meanwhile. The command must not run then, so it does not wait for long.
   */
  CompletionStage<?> run(P player, Seat seat, Message.Run asked) {
    var line = asked.line();
    if (!seats.proxy.owns(player, Typed.label(line))) {
      seats.send(seat, new Message.RunResult(asked.request(), Outcome.NOT_MINE, ""));
      return Seats.DONE;
    }
    var presets = seats.settings().presets();
    var problem = problem(seat, line, presets, asked.orders());
    var go = new CompletableFuture<Message.Go>();
    if (problem == null) seat.accepted.put(asked.request(), go);
    seats.send(seat, new Message.RunResult(asked.request(), outcome(problem), text(problem)));
    if (problem != null) return Seats.DONE;
    var tooLate = seats.after(GO_MILLIS, () -> seat.accepted.remove(asked.request(), go));
    tooLate.thenRun(() -> go.complete(null));
    return go.thenCompose(said -> said == null ? NOT_RUN : start(player, seat, said, line, tooLate))
        .thenCompose(ran -> ran ? perform(seat, presets, asked.orders().list()) : Seats.DONE);
  }

  /** The server still waits for this command. */
  void go(Seat seat, Message.Go said) {
    var waiting = seat.accepted.remove(said.run());
    if (waiting == null || !waiting.complete(said)) {
      answer(seat, said, Outcome.REFUSED, "it does not wait for this command any more");
    }
  }

  /**
   * Runs a command unless another plugin on the proxy cancels it, and then tells the server whether
   * it went well. If the command takes the player away, they stay until the server is done with
   * what comes next. See {@link Leaving}. Completes with what the server was told, after the
   * command.
   */
  private CompletionStage<Boolean> start(
      P player, Seat seat, Message.Go said, String line, CompletableFuture<?> tooLate) {
    var vetted = new CompletableFuture<String>();
    seats.proxy.vet(player, line).thenAccept(vetted::complete);
    tooLate.thenRun(() -> vetted.complete(null));
    return vetted.thenCompose(
        allowed -> {
          if (tooLate.isDone()) {
            answer(seat, said, Outcome.REFUSED, "another plugin on the proxy took too long");
            return NOT_RUN;
          }
          if (allowed == null) {
            answer(seat, said, Outcome.CANCELLED, "");
            return NOT_RUN;
          }
          if (allowed.isEmpty() || !seats.proxy.owns(player, Typed.label(allowed))) {
            answer(seat, said, Outcome.NOT_MINE, "");
            return NOT_RUN;
          }
          if (seat.leaving.waits()) {
            answer(seat, said, Outcome.REFUSED, IS_LEAVING);
            return NOT_RUN;
          }
          // The server would never hear how it went.
          if (!seats.current(seat)) return NOT_RUN;
          var over = seat.leaving.keep(said.run());
          seats.after(STAY_MILLIS, over);
          var ran = Seats.DONE.thenCompose(x -> seats.proxy.run(player, allowed));
          var known = new CompletableFuture<Boolean>();
          ran.whenComplete((well, error) -> known.complete(error == null && well));
          seats.after(RUN_MILLIS, () -> known.complete(true));
          var told =
              known.thenApply(
                  well -> {
                    answer(seat, said, well ? Outcome.ACCEPTED : Outcome.CANCELLED, "");
                    if (!well) over.run();
                    return well;
                  });
          return ran.thenCompose(x -> told);
        });
  }

  private void answer(Seat seat, Message.Go said, Outcome outcome, String reason) {
    seats.send(seat, new Message.RunResult(said.request(), outcome, reason));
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
    return "the player did not type this, and menus can only start it if you add "
        + Typed.label(line)
        + " to menu-commands in the proxy's config.yml";
  }

  private String tooMany(Seat seat, int more) {
    if (seats.within(STARTS, 1_000, seat.commands, more)) return null;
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
    return pause(action)
        .thenCompose(x -> action.onProxy() ? onProxy(by, action, order) : there(by, presets, order))
        .handle((problem, error) -> error == null ? problem : error.toString())
        .thenCompose(
            problem -> {
              // The proxy does not say so itself. The next command does not depend on this one.
              if (problem != null) seats.complain(by, order.path() + " did not run: " + problem);
              return perform(by, presets, rest);
            });
  }

  private CompletionStage<Void> pause(SharedPresets.Action action) {
    if (action.delayTicks() == 0) return Seats.DONE;
    return seats.after(action.delayTicks() * 50L, () -> {});
  }

  /** Runs a command here, and completes with why it did not run, or with null. */
  private CompletionStage<String> onProxy(Seat by, SharedPresets.Action action, Order order) {
    var line = action.line(order.values());
    if (action.console()) return seats.proxy.runAsConsole(line).thenApply(Commands::unlessItRan);
    var player = seats.proxy.byId(by.player);
    // They may have come back, but what they do then has nothing to do with this.
    if (player == null || player != by.owner) {
      return CompletableFuture.completedFuture("the player has left");
    }
    return seats
        .proxy
        .vet(player, line)
        .thenCompose(
            allowed -> {
              if (allowed == null) return CompletableFuture.completedFuture(FORBIDDEN);
              if (allowed.isEmpty()) return CompletableFuture.completedFuture(LEFT_TO_SERVER);
              return seats.proxy.run(player, allowed).thenApply(Commands::unlessItRan);
            });
  }

  private static String unlessItRan(boolean ran) {
    return ran ? null : "the proxy has no such command, did not allow it, or could not run it";
  }

  /**
   * Hands a command to the server where the picked player is now, which runs it at once. Completes
   * with why there is none, or with null.
   */
  private CompletionStage<String> there(Seat by, SharedPresets presets, Order order) {
    var seat = seats.get(order.picked());
    if (seat == null || !seat.linked()) {
      return CompletableFuture.completedFuture("the picked player is not on a linked server");
    }
    var action = new Message.ActionsHere(presets.hash, by.name, order.path(), order.values());
    seats.send(seat, action, by);
    return CompletableFuture.completedFuture(null);
  }
}

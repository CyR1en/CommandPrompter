package dev.cyr1en.promptpaper.execution.dispatch;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.network.Network;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Takes a player to the server of the player they picked before their command runs, and runs the
 * commands of those who arrive here in this way.
 *
 * <p>Everything else goes straight to the {@link PaperPrimaryCommandDispatcher}.
 */
public final class Following implements PrimaryCommandDispatcher {

  /** A command whose player is about to leave. */
  private static final class Departure {
    final PrimaryDispatchRequest request;
    final PrimaryDispatchCallback callback;

    /** The {@link Message.Follow} for it, once it is sent. Only for the player's scheduler. */
    long asked;

    Departure(PrimaryDispatchRequest request, PrimaryDispatchCallback callback) {
      this.request = request;
      this.callback = callback;
    }
  }

  private final CommandPrompter plugin;
  private final PaperPrimaryCommandDispatcher here;
  private final Map<UUID, Departure> departures = new ConcurrentHashMap<>();

  public Following(CommandPrompter plugin, PaperPrimaryCommandDispatcher here) {
    this.plugin = plugin;
    this.here = here;
  }

  public void register() {
    plugin
        .network()
        .on(
            Message.RunHere.class,
            (player, command) -> {
              if (command.request() == 0) arrived(player, command);
              else targetCame(player, command);
            });
  }

  @Override
  public void dispatch(PrimaryDispatchRequest request, PrimaryDispatchCallback callback) {
    if (request.follow() == null) {
      here.dispatch(request, callback);
      return;
    }
    if (isHere(request.follow().id())) {
      runHere(request, callback);
      return;
    }
    var player = request.player();
    plugin
        .network()
        .onceGreeted(
            player,
            () -> {
              if (!request.canDispatch().getAsBoolean()) {
                fail(
                    callback,
                    DispatchErrorKind.EXECUTION_CANCELLED,
                    "execution cancelled before dispatch");
              } else if (isLinked(player)) {
                depart(new Departure(request, callback));
              } else if (request.follow().server().isEmpty() || isHere(request.follow().id())) {
                runHere(request, callback);
              } else {
                fail(callback, DispatchErrorKind.PROXY_SILENT, "this server has lost its proxy");
              }
            });
  }

  /** Nobody has to move. The proxy is not asked, so this works like following someone elsewhere. */
  private void runHere(PrimaryDispatchRequest request, PrimaryDispatchCallback callback) {
    here.runHere(request.player(), request.command().strip(), request.canDispatch(), callback);
  }

  private boolean isLinked(Player player) {
    return plugin.network().standing(player.getUniqueId()) == Network.Standing.LINKED;
  }

  /** Whether the player to follow is on this server now, as far as anyone may know. */
  private boolean isHere(UUID target) {
    var player = Bukkit.getPlayer(target);
    return player != null && !plugin.hooks().vanish().isVanished(player);
  }

  // ---- Leaving -------------------------------------------------------------------------------

  private void depart(Departure departure) {
    var request = departure.request;
    var player = request.player();
    Runnable left =
        () -> stay(departure, DispatchErrorKind.SCHEDULER_RETIRED, "player scheduler retired");
    departures.put(player.getUniqueId(), departure);
    // Not the limit of the question: that also ends without an answer when the proxy greets this
    // connection again, and then the player may still be on their way.
    var limit =
        player
            .getScheduler()
            .runDelayed(
                plugin,
                task ->
                    stay(
                        departure,
                        DispatchErrorKind.UNCONFIRMED,
                        "the proxy did not say why the player is still here"),
                left,
                Network.FOLLOW.toMillis() / 50);
    if (limit == null) {
      left.run();
      return;
    }
    plugin
        .network()
        .ask(
            player,
            Network.FOLLOW,
            Message.FollowResult.class,
            id -> {
              departure.asked = id;
              return new Message.Follow(
                  id,
                  request.follow().id(),
                  request.command().strip(),
                  request.sensitive(),
                  request.orders());
            })
        .thenAccept(answer -> answer.ifPresent(stayed -> stay(departure, stayed)));
  }

  private void stay(Departure departure, Message.FollowResult result) {
    switch (result.why()) {
      case GONE ->
          stay(departure, DispatchErrorKind.FOLLOW_GONE, "the player to follow is not there");
      case REFUSED ->
          stay(
              departure,
              DispatchErrorKind.FOLLOW_REFUSED,
              "the proxy refused to follow with this command: " + result.reason());
      case CANNOT_JOIN ->
          stay(
              departure,
              DispatchErrorKind.FOLLOW_CANNOT_JOIN,
              "the player could not join the other server");
    }
  }

  private void stay(Departure departure, DispatchErrorKind why, String detail) {
    if (departures.remove(departure.request.player().getUniqueId(), departure)) {
      fail(departure.callback, why, detail);
    }
  }

  private static void fail(PrimaryDispatchCallback callback, DispatchErrorKind why, String detail) {
    callback.onComplete(DispatchOutcome.failure(why, detail));
  }

  /** The one to follow came here meanwhile, so nobody has to go anywhere. */
  private void targetCame(Player player, Message.RunHere command) {
    var departure = departures.get(player.getUniqueId());
    if (departure == null
        || departure.asked != command.request()
        || !departures.remove(player.getUniqueId(), departure)) {
      // It was given up here, and the player may even have started it again.
      plugin.network().tell(player, new Message.RanHere(command.number(), false));
      return;
    }
    run(
        player,
        command,
        departure.request.canDispatch(),
        outcome -> departure.callback.onComplete(outcome.withOrdersElsewhere()));
  }

  // ---- Arriving ------------------------------------------------------------------------------

  private void arrived(Player player, Message.RunHere command) {
    int delay = plugin.getConfigLoader().getConfig().networkFollowDelay();
    if (delay == 0) {
      runAfterArrival(player, command);
    } else {
      player
          .getScheduler()
          .runDelayed(plugin, task -> runAfterArrival(player, command), null, delay);
    }
  }

  private void runAfterArrival(Player player, Message.RunHere command) {
    if (!player.isOnline()) return;
    run(
        player,
        command,
        () -> true,
        outcome ->
            plugin
                .getExecutionCoordinator()
                .report(player, null, command.line(), command.sensitive(), outcome));
  }

  private void run(
      Player player,
      Message.RunHere command,
      BooleanSupplier canDispatch,
      PrimaryDispatchCallback then) {
    PrimaryDispatchCallback report =
        outcome -> {
          plugin.network().tell(player, new Message.RanHere(command.number(), outcome.isSuccess()));
          then.onComplete(outcome);
        };
    if (!isHere(command.target())) {
      fail(report, DispatchErrorKind.FOLLOW_GONE, "the player to follow has left again");
      return;
    }
    here.runHere(player, command.line(), canDispatch, report);
  }
}

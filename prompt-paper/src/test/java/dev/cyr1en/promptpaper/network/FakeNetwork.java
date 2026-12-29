package dev.cyr1en.promptpaper.network;

import dev.cyr1en.promptnetwork.Message;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.LongFunction;
import org.bukkit.entity.Player;

/**
 * A proxy that says what a test tells it to. It starts as {@link Network#ABSENT} does.
 *
 * <p>Everything happens at once, on the thread of the test. Use {@link #answer} for an immediate
 * answer, or {@link #hold} to answer later, or never.
 */
public final class FakeNetwork implements Network {
  /** A question that waits for {@link #answer(Message.Reply)} or {@link #silence()}. */
  public static final class Waiting {
    public final Player player;

    /** Null for one who only waits for the greeting. */
    public final Message question;

    public final Duration limit;
    private final CompletableFuture<Optional<Message.Reply>> result = new CompletableFuture<>();

    private Waiting(Player player, Message question, Duration limit) {
      this.player = player;
      this.question = question;
      this.limit = limit;
    }

    public void answer(Message.Reply reply) {
      result.complete(Optional.of(reply));
    }

    /** The limit has passed. */
    public void silence() {
      result.complete(Optional.empty());
    }
  }

  /** Everything asked or told, oldest first. */
  public final List<Message> sent = new CopyOnWriteArrayList<>();

  /** The questions held back by {@link #hold}, oldest first. */
  public final List<Waiting> waiting = new ArrayList<>();

  private final Map<UUID, Message.Hello> greetings = new HashMap<>();
  private final Map<UUID, Standing> standings = new HashMap<>();
  private final Map<Class<?>, Function<Message, Message.Reply>> answers = new HashMap<>();
  private final Map<Class<?>, BiConsumer<Player, Message>> handlers = new HashMap<>();
  private long number;

  /** Links this player's connection to a proxy that calls this server {@code server}. */
  public void link(Player player, String server, String... menuCommands) {
    link(
        player,
        new Message.Hello(server, player.getUniqueId(), Message.NO_PRESETS, List.of(menuCommands)));
  }

  /** Links this player's connection, which also runs the handler for a greeting. */
  public void link(Player player, Message.Hello hello) {
    greetings.put(player.getUniqueId(), hello);
    standing(player, Standing.LINKED);
    receive(player, hello);
  }

  public void standing(Player player, Standing standing) {
    standings.put(player.getUniqueId(), standing);
    if (standing != Standing.LINKED) greetings.remove(player.getUniqueId());
    if (standing == Standing.JOINING) return;
    var greeted = waiting.stream().filter(w -> w.question == null && w.player == player).toList();
    waiting.removeAll(greeted);
    greeted.forEach(Waiting::silence);
  }

  /** Answers every question of this kind at once. A null answer means silence. */
  public <Q extends Message> void answer(Class<Q> question, Function<Q, Message.Reply> answer) {
    answers.put(question, asked -> answer.apply(question.cast(asked)));
  }

  /** Keeps questions of this kind in {@link #waiting}. A kind without an answer is held as well. */
  public void hold(Class<? extends Message> question) {
    answers.remove(question);
  }

  /** Says something to the plugin, as the proxy would over this player's connection. */
  public void receive(Player player, Message message) {
    var handler = handlers.get(message.getClass());
    if (handler != null) handler.accept(player, message);
  }

  /** What was sent of one kind, oldest first. */
  public <M extends Message> List<M> sent(Class<M> kind) {
    return sent.stream().filter(kind::isInstance).map(kind::cast).toList();
  }

  @Override
  public Standing standing(UUID player) {
    return standings.getOrDefault(player, Standing.ABSENT);
  }

  @Override
  public boolean linked(Player player) {
    return standing(player.getUniqueId()) == Standing.LINKED;
  }

  @Override
  public Optional<Message.Hello> greeting(UUID player) {
    return Optional.ofNullable(greetings.get(player));
  }

  @Override
  public <R extends Message.Reply> CompletableFuture<Optional<R>> ask(
      Player player, Duration limit, Class<R> answer, LongFunction<? extends Message> question) {
    if (standing(player.getUniqueId()) == Standing.ABSENT) {
      return CompletableFuture.completedFuture(Optional.empty());
    }
    var message = question.apply(++number);
    if (message != null) sent.add(message);
    var asked = new Waiting(player, message, limit);
    var known = message == null ? null : answers.get(message.getClass());
    if (known == null) {
      waiting.add(asked);
    } else {
      asked.result.complete(Optional.ofNullable(known.apply(message)));
    }
    return asked.result.thenApply(reply -> reply.map(answer::cast));
  }

  @Override
  public boolean tell(Player player, Message message) {
    if (standing(player.getUniqueId()) != Standing.LINKED) return false;
    sent.add(message);
    return true;
  }

  @Override
  public <M extends Message> void on(Class<M> kind, BiConsumer<Player, M> handler) {
    handlers.put(kind, (player, message) -> handler.accept(player, kind.cast(message)));
  }

  /** Players the plugin wanted to report again, oldest first. */
  public final List<UUID> refreshed = new ArrayList<>();

  @Override
  public void refresh(Player player) {
    refreshed.add(player.getUniqueId());
  }
}

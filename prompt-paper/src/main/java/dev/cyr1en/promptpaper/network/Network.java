package dev.cyr1en.promptpaper.network;

import dev.cyr1en.promptnetwork.Message;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.LongFunction;
import org.bukkit.entity.Player;

/**
 * This server's side of the link to the proxy.
 *
 * <p>Any thread may call this. What comes back, and every message handed to {@link #on}, arrives on
 * the scheduler of the player it concerns.
 */
public interface Network {

  /** How long a menu, a check or a list waits for the proxy. */
  Duration REPLY = Duration.ofMillis(1_500);

  /** How long a finished command waits for the proxy to accept it. */
  Duration COMMAND = Duration.ofSeconds(3);

  /**
   * How long a command that was told to go waits for the proxy to say how it went. This is longer
   * than the three seconds within which the proxy takes that word and the second it then gives the
   * command. So a command that was given up here never runs later.
   */
  Duration GO = Duration.ofSeconds(5);

  /** The proxy says within ten seconds that a player who follows someone stays here. */
  Duration FOLLOW = Duration.ofSeconds(12);

  /** How the connection of one player stands. */
  enum Standing {
    /** No proxy part, or it is switched off here. Work as a server on its own. */
    ABSENT,
    /**
     * The player joined a moment ago, this server has been linked before, and the proxy has not
     * greeted this connection yet. Do not assume that there is no proxy: ask, which waits for it.
     */
    JOINING,
    LINKED
  }

  Standing standing(UUID player);

  /**
   * Whether this very object is a player who is {@link Standing#LINKED}. One from before they left
   * and came back is not, because nothing is answered for it.
   */
  boolean linked(Player player);

  /** What the proxy said when it greeted this player's connection. Empty unless linked. */
  Optional<Message.Hello> greeting(UUID player);

  /**
   * Asks the proxy something for this player. While {@link Standing#JOINING}, it first waits for
   * the link, within the same limit.
   *
   * @param question makes the message from the number that the answer will carry
   * @return the answer, or empty if there is none: not linked, too large to send, no answer within
   *     the limit, greeted again meanwhile, or the player left. It never fails. When the player
   *     left, it completes on the thread that noticed, after the plugin has cleaned up their
   *     session and their running command.
   */
  <R extends Message.Reply> CompletableFuture<Optional<R>> ask(
      Player player, Duration limit, Class<R> answer, LongFunction<? extends Message> question);

  /**
   * Goes on once it is clear whether this player is linked: at once, unless they are {@link
   * Standing#JOINING}.
   */
  default void onceGreeted(Player player, Runnable next) {
    if (standing(player.getUniqueId()) != Standing.JOINING) {
      next.run();
      return;
    }
    // Any question waits for the greeting, and one about the player themself is harmless.
    ask(
            player,
            REPLY,
            Message.ConfirmResult.class,
            id -> new Message.Confirm(id, player.getUniqueId().toString(), List.of(), ""))
        .thenRun(next);
  }

  /**
   * Sends something that has no answer.
   *
   * @return false if the player is not linked, so that there is nobody to send it to
   */
  boolean tell(Player player, Message message);

  /**
   * Says who handles one kind of message from the proxy. A later handler replaces an earlier one.
   *
   * <p>A {@link Message.Hello} arrives here once the link is on, so asking and telling already work
   * inside its handler.
   */
  <M extends Message> void on(Class<M> kind, BiConsumer<Player, M> handler);

  /**
   * Tells the proxy again how this player looks, if that changed: vanished or not, skin, formatted
   * name, or the characters around a tag.
   */
  void refresh(Player player);

  /** A server on its own. */
  Network ABSENT =
      new Network() {
        @Override
        public Standing standing(UUID player) {
          return Standing.ABSENT;
        }

        @Override
        public boolean linked(Player player) {
          return false;
        }

        @Override
        public Optional<Message.Hello> greeting(UUID player) {
          return Optional.empty();
        }

        @Override
        public <R extends Message.Reply> CompletableFuture<Optional<R>> ask(
            Player player,
            Duration limit,
            Class<R> answer,
            LongFunction<? extends Message> question) {
          return CompletableFuture.completedFuture(Optional.empty());
        }

        @Override
        public boolean tell(Player player, Message message) {
          return false;
        }

        @Override
        public <M extends Message> void on(Class<M> kind, BiConsumer<Player, M> handler) {}

        @Override
        public void refresh(Player player) {}
      };
}

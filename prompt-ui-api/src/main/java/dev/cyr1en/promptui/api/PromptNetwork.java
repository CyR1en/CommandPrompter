package dev.cyr1en.promptui.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import org.bukkit.entity.Player;

/**
 * The players of every server behind the same proxy, as CommandPrompter's own player menu lists
 * them. Get it from {@link CommandPrompterAPI#network()}. You can keep the object: it stays valid
 * when CommandPrompter is reloaded and when the proxy comes or goes. Once CommandPrompter is
 * disabled, every question fails with {@link PromptNetworkException.Reason#NO_ANSWER}.
 *
 * <p>Only CommandPrompter implements this interface. Later versions may add methods to it.
 *
 * <h2>Without a proxy</h2>
 *
 * <p>All of this also works on a server that has no proxy, or whose proxy does not have
 * CommandPrompter. It then answers for this server alone: {@link #linked} is false, {@link
 * #players} lists the players here, {@link #find} looks here, and {@link NetworkPlayer#server()} is
 * empty. Only a filter that names a server fails, with {@link
 * PromptNetworkException.Reason#NO_PROXY}.
 *
 * <h2>Why every method takes a viewer</h2>
 *
 * <p>The viewer is a player on this server, and the one who will see the answer. They are needed
 * for two reasons:
 *
 * <ul>
 *   <li>A server has no line of its own to the proxy. It can only send a question along the
 *       connection of a player who is online here. So there is nothing to ask while nobody is
 *       online, and no answer if the viewer leaves meanwhile.
 *   <li>The proxy decides what each player may know. It leaves out servers that are hidden from the
 *       viewer, and everyone on them. Vanished players are left out for everyone. Do not show the
 *       answer for one viewer to somebody else.
 * </ul>
 *
 * <h2>Threads</h2>
 *
 * <p>You can call this from any thread. A stage completes on the viewer's scheduler ({@link
 * Player#getScheduler()}), which is the main thread on Paper and the thread of the viewer's region
 * on Folia. If you also call from there, as in the viewer's commands and most of their events, then
 * everything you attach to the stage right away runs there too, and may use the viewer. There are
 * two exceptions:
 *
 * <ul>
 *   <li>If you call from another thread, as in {@code AsyncChatEvent}, the answer can be there
 *       before you attach your code, which then runs on your own thread, as with every {@link
 *       CompletionStage}. Go back to the viewer's scheduler before you touch the viewer.
 *   <li>If the viewer has left or CommandPrompter is disabled, the stage fails on whichever thread
 *       notices.
 * </ul>
 *
 * <p><b>Never wait for a stage on a server thread</b>, for example with {@code join()}. The answer
 * needs that thread to arrive, so the server would hang.
 *
 * <h2>Errors</h2>
 *
 * <p>A mistake in the arguments throws at once. Anything that goes wrong later fails the stage with
 * a {@link PromptNetworkException}. The stage that these methods return hands it over as it is.
 * After a further step, such as {@code thenApply}, Java wraps it in a {@link
 * java.util.concurrent.CompletionException}, and it is the cause of that.
 *
 * @since 3.5.0
 */
public interface PromptNetwork {

  /**
   * Whether the proxy answers for this player, so that players on other servers can be found.
   *
   * <p>You do not have to check it before you call the other methods. It turns true a moment after
   * a player has joined, so in {@code PlayerJoinEvent} it is still false. The other methods then
   * wait for the proxy by themselves, but only if this server has been linked since it started.
   * Before that, nobody can know whether there is a proxy to wait for, and the first player gets
   * the answers of a server without one. So do not ask in {@code PlayerJoinEvent} itself, but about
   * a second later.
   *
   * @throws NullPointerException if the viewer is null
   */
  boolean linked(Player viewer);

  /**
   * Lists players, one page at a time.
   *
   * <p>Players of the network are sorted by name. If only this server is listed, they come in the
   * order of the player menu here, which its settings decide.
   *
   * <p>If other servers have to be asked about the filter, their answers are reused for a few
   * seconds while you ask for later pages. The first page, with an offset of 0, always asks again.
   *
   * @return the page, or a failure with any {@link PromptNetworkException.Reason}
   * @throws NullPointerException if an argument is null
   * @throws IllegalArgumentException if the filter can never work: a part of it does not exist, it
   *     is too long (over 256 characters, counted without the server names and with a space between
   *     its parts), or it asks for other servers and for something that is only known here, such as
   *     {@code nw}
   */
  CompletionStage<Page> players(Player viewer, Query query);

  /**
   * Finds one player who is online.
   *
   * <p>Empty means that there is nobody the viewer may know about. A vanished player looks exactly
   * like one who is offline. If the server of someone the viewer may know about is too slow to
   * answer, the stage fails instead of being empty. The player may leave or move at any time after
   * the answer.
   *
   * @param nameOrId the player's full name, in upper or lower case, or their UUID
   * @return the player, or a failure with {@link PromptNetworkException.Reason#NO_ANSWER} or {@link
   *     PromptNetworkException.Reason#FAILED}
   * @throws NullPointerException if an argument is null
   */
  CompletionStage<Optional<NetworkPlayer>> find(Player viewer, String nameOrId);

  /**
   * A player on some server behind the proxy.
   *
   * @param server what the proxy calls the server they are on, or empty without a proxy. It can
   *     also be empty for players here while the viewer has only just joined.
   */
  record NetworkPlayer(UUID id, String name, String server) {
    public NetworkPlayer {
      Objects.requireNonNull(id, "id must not be null");
      Objects.requireNonNull(name, "name must not be null");
      Objects.requireNonNull(server, "server must not be null");
    }
  }

  /**
   * What to list.
   *
   * @param search a part of the player's or server's name, in upper or lower case, or empty for
   *     everyone. When only this server is listed, it is looked for in the names as the player menu
   *     shows them, which can include a rank.
   * @param filter who to list, written as in a tag, or empty for the whole network. In {@code
   *     <p:srvpvp;s:Who?>} the filter is {@code srvpvp;s}. Everything works that works in a preset,
   *     including {@code s} (not the viewer), {@code srvpvp;} (only that server or group of
   *     servers), {@code srv;} (only this server) and {@code permduels.join;} (who has that
   *     permission).
   * @param offset how many players to leave out, 0 for the first page
   * @param limit how many players to return at most, from 1 to {@value #MAX_LIMIT}
   */
  record Query(String search, String filter, int offset, int limit) {
    /** The most players that fit on one page. */
    public static final int MAX_LIMIT = 45;

    /**
     * @throws NullPointerException if the search or the filter is null
     * @throws IllegalArgumentException if the offset is negative or the limit is out of range
     */
    public Query {
      Objects.requireNonNull(search, "search must not be null, use an empty text");
      Objects.requireNonNull(filter, "filter must not be null, use an empty text");
      if (offset < 0) throw new IllegalArgumentException("offset must not be negative: " + offset);
      if (limit < 1 || limit > MAX_LIMIT) {
        throw new IllegalArgumentException("limit must be 1 to " + MAX_LIMIT + ": " + limit);
      }
    }
  }

  /**
   * One page.
   *
   * @param players empty if nobody matches, or if the offset is past the end
   * @param total how many players match on all pages together
   * @param silentServers servers that did not say in time who of their players matches. Whoever
   *     they did not answer for is missing. On Folia that can happen to a single player, and it can
   *     be this server, whose name is empty without a proxy.
   */
  record Page(List<NetworkPlayer> players, int total, List<String> silentServers) {
    public Page {
      players = List.copyOf(players);
      silentServers = List.copyOf(silentServers);
    }
  }
}

package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptproxy.Seat.Contact;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The part of the proxy that is the same on Velocity and BungeeCord. What differs is behind {@link
 * ProxyPlatform}. This class greets servers, hands their messages to whoever deals with them, and
 * answers {@code /cmdpproxy}.
 *
 * <p>Any thread may call this, but the messages of one connection have to come in order.
 */
public final class NetworkCore<P> {
  public static final String ADMIN = "promptproxy.admin";

  /** Longer names could push a full page over the size limit. The plain name is shown instead. */
  private static final int LONGEST_LABEL = 150;

  private static final Pattern SKIN = Pattern.compile("[A-Za-z0-9_-]{0,64}");
  private static final int LONGEST_PROBLEM = 200;

  /** A server asks once for each new file. These allow for a few reloads in a row. */
  private static final int TRANSFERS = 5;

  private static final long TRANSFERS_MILLIS = 10_000;

  private final ProxyPlatform<P> proxy;
  private final Path folder;
  private final byte[] key;
  private final Seats<P> seats;
  private final Players<P> players;
  private final Commands<P> commands;
  private final Following<P> following;
  private final Approvals<P> approvals;
  private final Servers<P> servers;

  /** Why a server does not use the shared presets, by the server's name. */
  private final Map<String, String> presetProblems = new ConcurrentHashMap<>();

  /** What is wrong with the prompt tags of a server, by the server's name. */
  private final Map<String, String> tagProblems = new ConcurrentHashMap<>();

  /**
   * False until there are settings to work with. Nobody is greeted before: a mistake in config.yml
   * must not show servers it was meant to hide, nor one in presets.json make every server drop the
   * copy it has.
   */
  private volatile boolean ready;

  /** What is wrong with the files as they are now, or null. */
  private volatile String problem;

  /** What was shared before the last reload. Only {@link #accept} asks for it. */
  private SharedPresets earlier = SharedPresets.NONE;

  /**
   * @param forwardingSecret the secret the servers already share with this proxy, or null
   */
  public NetworkCore(ProxyPlatform<P> proxy, Path folder, String forwardingSecret)
      throws IOException {
    this.proxy = proxy;
    this.folder = folder;
    this.seats = new Seats<>(proxy, Settings.DEFAULTS);
    this.players = new Players<>(seats);
    this.commands = new Commands<>(seats);
    this.following = new Following<>(seats, commands);
    this.approvals = new Approvals<>(seats);
    this.servers = new Servers<>(seats);
    Files.createDirectories(folder);
    this.key = key(folder.resolve("network.key"), forwardingSecret);
    writeExample(folder.resolve("config.yml"));
    try {
      use(Settings.read(folder));
    } catch (IOException e) {
      try {
        use(Settings.readLastGood(folder));
        problem = "The last presets.json that worked is shared until this is fixed and reloaded: ";
      } catch (IOException noneEither) {
        problem = "Prompts across servers are off until this is fixed and reloaded: ";
      }
      problem += e.getMessage();
      seats.warn(problem);
    }
  }

  /** Call this once the proxy knows its servers, and when it has read its own settings again. */
  public void checkFiles() {
    seats.settings().mistakes(proxy.servers()).forEach(seats::warn);
  }

  private void use(Settings settings) {
    seats.use(settings);
    ready = true;
    try {
      settings.keep(folder);
    } catch (IOException e) {
      seats.warn("Could not keep a copy of presets.json: " + e);
    }
  }

  private byte[] key(Path file, String forwardingSecret) throws IOException {
    if (!Files.exists(file)) {
      if (forwardingSecret != null) return Link.key(forwardingSecret);
      var random = new byte[32];
      new SecureRandom().nextBytes(random);
      writeSecret(file, HexFormat.of().formatHex(random));
      seats.warn(
          "Copy "
              + file
              + " to plugins/CommandPrompterPaper/ on every server and run /cmdp reload there."
              + " Until then they cannot talk to this proxy. Keep the file secret: whoever has it"
              + " can pretend to be one of your servers.");
    } else if (forwardingSecret != null) {
      seats.warn(
          "Using "
              + file
              + " instead of the forwarding secret. Unless every server has the same file, delete it"
              + " and restart the proxy.");
    }
    var shared = Files.readString(file).strip();
    if (shared.isEmpty()) {
      throw new IOException(file + " is empty. Delete it, and the next start writes a new one.");
    }
    return Link.key(shared);
  }

  /** So that other users of the machine cannot read it, where the file system knows about those. */
  private static void writeSecret(Path file, String text) throws IOException {
    var owner = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
    boolean posix = file.getFileSystem().supportedFileAttributeViews().contains("posix");
    FileAttribute<?>[] attributes =
        posix ? new FileAttribute<?>[] {owner} : new FileAttribute<?>[0];
    var options = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    try (var out = Channels.newOutputStream(Files.newByteChannel(file, options, attributes))) {
      out.write(text.getBytes(StandardCharsets.UTF_8));
    }
  }

  private void writeExample(Path file) {
    if (Files.exists(file)) return;
    try (var example = NetworkCore.class.getResourceAsStream("config.yml")) {
      Files.copy(example, file);
    } catch (IOException e) {
      seats.warn("Could not write an example " + file + ": " + e);
    }
  }

  // ---- Players come and go ------------------------------------------------------------------

  /**
   * Starts a conversation over one connection to one server. The proxy always speaks first, so a
   * server stays silent when the proxy part is not installed. Call this once the player is in game
   * there: Paper has no player to attach an earlier message to.
   */
  public void joined(P player, String server, Consumer<byte[]> connection) {
    var before = seats.of(player);
    var seat = arrive(player, server, connection);
    // A move that waited to get them away from there is over.
    if (before != null) before.leaving.drop();
    if (seat != null) approvals.changed(seat);
  }

  private synchronized Seat arrive(P player, String server, Consumer<byte[]> connection) {
    // The event for leaving may have come first, and nothing else would remove a new seat. The
    // same account may even be back already, and its seat must stay.
    if (!proxy.online(player)) return null;
    var before = seats.of(player);
    var from = before == null ? null : before.server;
    var seat = seat(player, server, from, connection, null);
    var old = seats.put(seat);
    if (old != null) approvals.left(old);
    following.moved(seat);
    var greeting = greeting(seat);
    if (greeting != null) seat.write(greeting);
    return seat;
  }

  /**
   * Asks whether a move to another server may start. Nearly always the answer is there already. For
   * a moment after a command it is not, see {@link Message.MayLeave}, and the adapter has to hold
   * the move back. Then it completes with true when the move may go on, or with false if it is over
   * because the player has chosen another server, got to one, or quit.
   */
  public CompletableFuture<Boolean> mayLeave(P player) {
    var seat = own(player);
    return seat == null ? CompletableFuture.completedFuture(true) : seat.leaving.ask();
  }

  /** A move starts that cannot be held back. It takes the place of one that waits. */
  public void leaves(P player) {
    var seat = own(player);
    if (seat != null) seat.leaving.drop();
  }

  /** The server turned the player away while they were on their way to it. */
  public void refused(P player, String server) {
    following.refused(proxy.id(player), server);
  }

  public void quit(P player) {
    var seat = own(player);
    if (seat != null && remove(seat)) seat.leaving.drop();
  }

  /** The seat of this very connection, or null. The same account may be back on a new one. */
  private Seat own(P player) {
    var seat = seats.of(player);
    return seat != null && seat.owner == player ? seat : null;
  }

  private synchronized boolean remove(Seat seat) {
    if (!seats.remove(seat)) return false;
    following.quit(seat);
    approvals.quit(seat);
    return true;
  }

  private Seat seat(
      P player, String server, String from, Consumer<byte[]> connection, Seat earlier) {
    return new Seat(
        player,
        proxy.id(player),
        proxy.name(player),
        server,
        from,
        connection,
        Link.fromProxy(key),
        proxy.nanoTime(),
        earlier);
  }

  /** The first frame for a seat, or null if its server cannot be greeted now. */
  private byte[] greeting(Seat seat) {
    if (!ready) return null;
    var settings = seats.settings();
    try {
      return seat.link.hello(
          new Message.Hello(
              seat.server,
              seat.player,
              settings.presets().hash,
              List.copyOf(settings.config().menuCommands())));
    } catch (IOException e) {
      seats.complain(seat, "Could not write a greeting: " + e.getMessage());
      return null;
    }
  }

  // ---- Typed commands -----------------------------------------------------------------------

  // An adapter calls exactly one of these for each typed line, because each call allows the
  // server to finish it once.

  /**
   * Gives a typed line to the server's prompts if it has a tag and the proxy has the command.
   * Returns false if the proxy should carry on with it.
   */
  public boolean prompt(P player, String line) {
    var seat = seats.of(player);
    return commands.typed(player, seat, line) && seats.send(seat, new Message.Prompt(line));
  }

  /**
   * For a line that reaches the server as it was typed, or may have to. Returns whether it should,
   * although the proxy has the command.
   */
  public boolean typed(P player, String line) {
    return commands.typed(player, seats.of(player), line);
  }

  // ---- Messages -----------------------------------------------------------------------------

  /** A client used the channel, which only servers may. The adapter has to drop that message. */
  public void clientSpoke(P client) {
    var seat = seats.of(client);
    if (seat != null) seats.complain(seat, "Dropped a network message sent by a client");
  }

  /** A server said something over this player's connection. */
  public void received(P carrier, byte[] frame) {
    var seat = seats.of(carrier);
    if (seat == null) return;
    if (Link.isNoKey(frame)) {
      if (seat.linked() && !seat.carriedOver) return;
      seat.contact = Contact.WRONG_KEY;
      approvals.refused(seat);
      return;
    }
    try {
      var message = seat.link.open(frame);
      if (message != null) handle(carrier, seat, message);
      else seats.complain(seat, "Dropped a network message that is forged, repeated or too late");
    } catch (IOException e) {
      seats.complain(seat, "Dropped a malformed network message");
    } catch (RuntimeException e) {
      seats.complain(seat, "Could not handle a network message: " + e);
    }
  }

  private void handle(P carrier, Seat seat, Message message) {
    if (message instanceof Message.State state) {
      state(seat, state);
    } else if (message instanceof Message.Refuse refuse) {
      seat.contact =
          switch (refuse.reason()) {
            case OTHER_VERSION -> Contact.OTHER_VERSION;
            case OTHER_ID -> Contact.OTHER_ID;
            case SWITCHED_OFF -> Contact.SWITCHED_OFF;
          };
      approvals.refused(seat);
    } else if (!seat.linked()) {
      return;
    } else if (message instanceof Message.Go go) {
      // Not new work, so there is always room for it. The server counts on this command to run.
      commands.go(seat, go);
    } else if (message instanceof Message.MayLeave done) {
      seat.leaving.done(done.run());
    } else {
      seats.work(seat, () -> work(carrier, seat, message));
    }
  }

  private CompletionStage<?> work(P carrier, Seat seat, Message message) {
    if (message instanceof Message.ListPlayers m) return players.list(carrier, seat, m);
    if (message instanceof Message.Confirm m) return players.confirm(carrier, seat, m);
    if (message instanceof Message.ListServers m) return servers.list(carrier, seat, m);
    if (message instanceof Message.Complete m) return commands.complete(carrier, seat, m);
    if (message instanceof Message.Run m) return commands.run(carrier, seat, m);
    if (message instanceof Message.Actions m) return commands.actions(seat, m);
    if (message instanceof Message.Follow m) return following.follow(carrier, seat, m);
    if (message instanceof Message.RanHere m) return following.ran(seat, m);
    if (message instanceof Message.Ask m) return approvals.ask(carrier, seat, m);
    if (message instanceof Message.Presets) return sendPresets(seat);
    if (message instanceof Message.CheckResult m) players.answered(seat, m.question(), m);
    else if (message instanceof Message.QueryResult m) players.answered(seat, m.question(), m);
    else if (message instanceof Message.Answer m) approvals.answered(seat, m);
    else if (message instanceof Message.AskCancel m) approvals.cancelled(seat, m.number());
    else if (message instanceof Message.PresetsResult m) usesPresets(seat, m);
    else {
      var kind = message.getClass().getSimpleName();
      seats.complain(seat, "Dropped a " + kind + " message, which is not a server's to send");
    }
    return Seats.DONE;
  }

  private void state(Seat seat, Message.State state) {
    var before = seat.look;
    boolean tags = Typed.tags(state.open(), state.close());
    if (tags) tagProblems.remove(seat.server);
    else refuseTags(seat, state);
    seat.look =
        new Message.State(
            state.shown(),
            SKIN.matcher(state.skin()).matches() ? state.skin() : "",
            state.label().length() > LONGEST_LABEL ? "" : state.label(),
            tags ? state.open() : before.open(),
            tags ? state.close() : before.close());
    if (seat.linked() && !seat.carriedOver) {
      approvals.changed(seat);
      return;
    }
    synchronized (this) {
      // A reload may have replaced it just now. The answer to the new greeting counts then, and a
      // command that waits for this player can be handed over only once.
      if (!seats.current(seat)) return;
      seat.contact = Contact.LINKED;
      seat.carriedOver = false;
      following.linked(seat);
    }
    approvals.linked(seat);
  }

  /** An honest server may have such tags too. Its prompts just never open for a proxy command. */
  private void refuseTags(Seat seat, Message.State state) {
    var problem =
        "no prompts in proxy commands, because its tags "
            + shown(state.open())
            + " and "
            + shown(state.close())
            + " look like ordinary text";
    if (problem.equals(tagProblems.put(seat.server, problem))) return;
    seats.complain(seat, seat.server + ": " + problem + ". Tags such as < and > work");
  }

  private static String shown(String tag) {
    var text = Seats.plain(tag);
    return '"' + (text.length() > 20 ? text.substring(0, 20) + "..." : text) + '"';
  }

  private CompletionStage<?> sendPresets(Seat seat) {
    if (seat.presetTransfers.incrementAndGet() > TRANSFERS) {
      seat.presetTransfers.decrementAndGet();
      seats.complain(seat, "Asked for the shared presets too often");
      return Seats.DONE;
    }
    for (var part : seats.settings().presets().parts()) seats.send(seat, part);
    return seats.after(TRANSFERS_MILLIS, seat.presetTransfers::decrementAndGet);
  }

  private void usesPresets(Seat seat, Message.PresetsResult said) {
    var text = Seats.plain(said.problem());
    if (text.isEmpty()) accept(said.presets());
    // After a reload, this may still be about the file before it.
    if (!said.presets().equals(seats.settings().presets().hash)) return;
    if (text.isEmpty()) {
      presetProblems.remove(seat.server);
      return;
    }
    var problem = text.substring(0, Math.min(text.length(), LONGEST_PROBLEM));
    if (problem.equals(presetProblems.put(seat.server, problem))) return;
    seats.complain(seat, seat.server + " cannot use the shared presets: " + problem);
  }

  /**
   * A server can use these presets, so the ones before them are over. If it says so only after a
   * reload, it keeps them until it can use the newest, so their commands have to run here as well.
   */
  private synchronized void accept(String hash) {
    var settings = seats.settings();
    if (settings.accepted() == settings.presets()) return;
    if (hash.equals(settings.presets().hash)) use(settings.accept(settings.presets()));
    else if (hash.equals(earlier.hash)) use(settings.accept(earlier));
  }

  // ---- /cmdpproxy ---------------------------------------------------------------------------

  /** Runs {@code /cmdpproxy} and returns the lines to show. */
  public List<String> admin(String[] args) {
    var word = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
    return switch (word) {
      case "status" -> status();
      case "reload" -> reload();
      default -> List.of("Usage: /cmdpproxy <status|reload>");
    };
  }

  /** What could come next in {@code /cmdpproxy}. */
  public static List<String> suggest(String[] args) {
    if (args.length > 1) return List.of();
    var start = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
    return Stream.of("status", "reload").filter(word -> word.startsWith(start)).toList();
  }

  /**
   * Reads both files again and greets every server again, which hands out what is new. If one of
   * them is broken, both stay as they were.
   */
  private synchronized List<String> reload() {
    var before = seats.settings();
    Settings next;
    try {
      next = Settings.read(folder);
    } catch (IOException e) {
      problem =
          (ready
                  ? "What was read before a mistake was made is still in use: "
                  : "Prompts across servers are off until this is fixed and reloaded: ")
              + e.getMessage();
      return List.of("Nothing changed: " + e.getMessage());
    }
    // While the connections the questions went over still count.
    approvals.withdrawAll();
    use(next);
    earlier = before.presets();
    problem = null;
    presetProblems.clear();
    tagProblems.clear();
    for (var old : seats.all().toList()) {
      var player = proxy.byId(old.player);
      if (player == null || player != old.owner) continue;
      var seat = seat(player, old.server, old.from, old.connection, old);
      var greeting = greeting(seat);
      if (greeting != null) seat.goOnFrom(old);
      // Whoever finds the new seat may send something at once. That waits for this lock, because
      // the server can read it only after the greeting.
      synchronized (seat.link) {
        seats.put(seat);
        if (greeting != null) seat.write(greeting);
      }
      // One that was asked since the others were withdrawn.
      approvals.left(old);
    }
    var lines = new ArrayList<>(List.of("Reloaded."));
    lines.addAll(next.describe(before, proxy.servers()));
    return lines;
  }

  private List<String> status() {
    var lines = new ArrayList<String>();
    if (problem != null) lines.add(problem);
    for (var name : new TreeSet<>(proxy.servers())) {
      var contact = seats.on(name).map(s -> s.contact).max(Comparator.naturalOrder());
      var line = new StringBuilder(name + ": ");
      line.append(contact.map(c -> c.text).orElse("nobody there, cannot check"));
      if (contact.filter(Contact.LINKED::equals).isPresent()) {
        Stream.of(presetProblems, tagProblems)
            .map(problems -> problems.get(name))
            .filter(Objects::nonNull)
            .forEach(why -> line.append(", ").append(why));
      }
      lines.add(line.toString());
    }
    lines.addAll(seats.settings().mistakes(proxy.servers()));
    return lines;
  }
}

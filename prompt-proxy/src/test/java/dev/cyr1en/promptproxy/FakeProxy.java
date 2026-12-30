package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Refuse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A proxy without a network: its clock moves only in {@link #advance}, its servers are linked
 * unless a test says otherwise, and everything happens at once on the thread of the test.
 *
 * <pre>
 * var proxy = new FakeProxy(folder);
 * var ann = proxy.join("Ann", "lobby");
 * var bob = proxy.join("Bob", "pvp");
 * ann.say(new Message.Confirm(1, "Bob", List.of(), ""));
 * ann.next(Message.ConfirmResult.class);
 * </pre>
 */
final class FakeProxy implements ProxyPlatform<FakeProxy.Player> {
  static final String SECRET = "shared";

  final class Player {
    final UUID id;
    final String name;
    final Set<String> permissions = new HashSet<>();
    boolean online = true;
    Connection at;

    Player(String name) {
      this.name = name;
      this.id = idOf(name);
    }

    /** What the adapters do with a typed command. Returns whether it went to the server. */
    boolean types(String line) {
      return core.prompt(this, line);
    }

    Connection moveTo(String server) {
      at = new Connection(this, servers.get(server));
      core.joined(this, server, at::receive);
      return at;
    }

    void quit() {
      online = false;
      players.remove(id);
      core.quit(this);
    }
  }

  /** A server, and how it behaves. */
  static final class Server {
    final String name;
    boolean plugin = true;
    String secret = SECRET;
    Refuse.Reason refuses;

    /** Whether it answers a greeting at once. */
    boolean reports = true;

    /** Whether it answers questions about its players by itself. */
    boolean answers = true;

    /** Whether it can ask all of its players about a filter in time. */
    boolean complete = true;

    /** By filter, the names it says pass, whether they are here or not. */
    final Map<String, Set<String>> passing = new HashMap<>();

    /** The filters it was asked about, in order. */
    final List<String> asked = new ArrayList<>();

    final Set<String> vanished = new HashSet<>();
    String open = "<";
    String close = ">";

    Server(String name) {
      this.name = name;
    }
  }

  /** One player's connection to one server, as that server sees it. */
  final class Connection {
    final Player player;
    final Server server;
    final List<Message> inbox = new CopyOnWriteArrayList<>();
    final List<byte[]> frames = new ArrayList<>();
    Message.Hello greeting;
    Link link;

    /** Whether the client has stopped reading, which keeps every answer from getting through. */
    boolean muted;

    Connection(Player player, Server server) {
      this.player = player;
      this.server = server;
    }

    void receive(byte[] frame) {
      frames.add(frame);
      if (!server.plugin) return;
      if (Link.isGreeting(frame)) {
        greeted(frame);
        return;
      }
      try {
        var message = link.open(frame);
        assertTrue(message != null, "the server could not read a message");
        boolean answers = server.answers && !muted;
        if (answers && message instanceof Message.Check check) {
          server.asked.add(check.who());
          say(new Message.CheckResult(check.question(), passes(check.player(), check.who())));
        } else if (answers && message instanceof Message.Query query) {
          server.asked.add(query.who());
          var passing = server.passing.getOrDefault(query.who(), Set.of());
          var ids = passing.stream().map(FakeProxy::idOf).toList();
          say(new Message.QueryResult(query.question(), server.complete, ids));
        } else inbox.add(message);
      } catch (IOException e) {
        fail(e);
      }
    }

    private boolean passes(UUID id, String who) {
      var asked = players.get(id);
      return asked != null
          && asked.at.server == server
          && !server.vanished.contains(asked.name)
          && (who.isEmpty() || server.passing.getOrDefault(who, Set.of()).contains(asked.name));
    }

    /** Answers a greeting, as /cmdp reload does again with the last one. */
    void greeted(byte[] frame) {
      var result = Link.greeted(Link.key(server.secret), frame, link);
      if (result instanceof Link.Greeting.Readable readable) {
        link = readable.link();
        greeting = readable.hello();
        if (server.refuses != null) say(new Refuse(Link.VERSION, server.refuses));
        else if (server.reports) report();
        if (onGreeted != null) onGreeted.accept(this);
      } else core.received(player, Link.noKey());
    }

    void report() {
      say(
          new Message.State(
              !server.vanished.contains(player.name),
              "skin-" + player.name,
              "label of " + player.name,
              server.open,
              server.close));
    }

    void say(Message message) {
      // Delivered after the link is done with it, as over a network.
      var sent = new ArrayList<byte[]>();
      assertTrue(link.send(message, sent::add));
      sent.forEach(frame -> core.received(player, frame));
    }

    /** Says that this server can use the presets it was offered, or why it cannot. */
    void usesPresets(String problem) {
      say(new Message.PresetsResult(greeting.presets(), problem));
    }

    /** Takes the next message of this kind out of the inbox. */
    <M extends Message> M next(Class<M> kind) {
      for (var message : inbox) {
        if (!kind.isInstance(message)) continue;
        inbox.remove(message);
        return kind.cast(message);
      }
      return fail("no " + kind.getSimpleName() + " arrived, only " + inbox);
    }

    boolean heard(Class<? extends Message> kind) {
      return inbox.stream().anyMatch(kind::isInstance);
    }

    // What the tests ask most often.

    List<String> names(String who, String... servers) {
      return list("", 0, Message.PAGE, true, who, servers).rows().stream()
          .map(Message.ListResult.Row::name)
          .toList();
    }

    Message.ListResult list(
        String text, int offset, int limit, boolean fresh, String who, String... servers) {
      say(new Message.ListPlayers(1, text, offset, limit, true, fresh, List.of(servers), who));
      return next(Message.ListResult.class);
    }

    /** The server of the player if the pick stands, else null. */
    String confirm(String target, String who, String... servers) {
      say(new Message.Confirm(2, target, List.of(servers), who));
      var found = next(Message.ConfirmResult.class).found();
      return found == null ? null : found.server();
    }

    /** Has the proxy run a command if it accepts it, and says all that a server says to that. */
    Message.RunResult run(String line, Message.Order... orders) {
      var result = propose(3, line, orders);
      if (result.outcome() == Message.Outcome.ACCEPTED) result = go(3);
      if (result.outcome() == Message.Outcome.ACCEPTED) say(new Message.MayLeave(3));
      return result;
    }

    /** Has the proxy check a command, and leaves it at that. */
    Message.RunResult propose(long request, String line, Message.Order... orders) {
      say(new Message.Run(request, line, orders(orders)));
      return next(Message.RunResult.class);
    }

    /** Has the proxy run a command that it accepted under this number. */
    Message.RunResult go(long run) {
      say(new Message.Go(1_000 + run, run));
      var result = next(Message.RunResult.class);
      assertEquals(1_000 + run, result.request());
      return result;
    }

    Message.ActionsResult act(Message.Order... orders) {
      say(new Message.Actions(4, orders(orders)));
      return next(Message.ActionsResult.class);
    }

    void follow(String target, String line, Message.Order... orders) {
      say(new Message.Follow(5, idOf(target), line, false, orders(orders)));
    }

    void ask(long request, String target, int seconds) {
      say(new Message.Ask(request, target, "Trade?", seconds * 1_000, false));
    }

    Message.ServersResult servers(int offset, int limit) {
      say(new Message.ListServers(6, offset, limit));
      return next(Message.ServersResult.class);
    }

    private static Message.Orders orders(Message.Order... orders) {
      return new Message.Orders(List.of(orders));
    }
  }

  private record Task(Runnable task, long at, long number) {}

  final Path folder;
  NetworkCore<Player> core;
  final Map<UUID, Player> players = new ConcurrentHashMap<>();
  final Map<String, Server> servers = new TreeMap<>();
  final List<String> log = new ArrayList<>();

  /** Labels the proxy has. */
  final Set<String> commands = new HashSet<>(Set.of("server", "send", "msg", "alert"));

  /** The ones of them that no player may use. */
  final Set<String> forbidden = new HashSet<>();

  /** What ran on the proxy, as {@code Ann: server pvp} or {@code console: alert hi}. */
  final List<String> ran = new ArrayList<>();

  /** Called with every command that runs. */
  Consumer<String> onRun = line -> {};

  /** What the other plugins say to a line before a player runs it. A null cancels it. */
  Function<String, CompletionStage<String>> others = CompletableFuture::completedFuture;

  /** Labels whose commands do not finish until a test completes them. */
  final Map<String, CompletableFuture<Boolean>> slow = new HashMap<>();

  final Set<String> restricted = new HashSet<>();

  /** Names of players who may not use {@code /server}. */
  final Set<String> withoutServerCommand = new HashSet<>();

  final Set<String> down = new HashSet<>();
  final Set<String> hanging = new HashSet<>();

  /** Pings that end when a test says so, by server. */
  final Map<String, CompletableFuture<Boolean>> slowPings = new HashMap<>();

  /** Runs once, the next time the shared code asks which servers a player may join. */
  volatile Runnable onServers;

  /** Called whenever a server has dealt with a greeting. */
  Consumer<Connection> onGreeted;

  final List<String> pinged = new ArrayList<>();
  List<String> suggestions = List.of();
  boolean refusesConnections;

  /** Servers that accept a connection, which the proxy reports as a success, and then kick. */
  final Set<String> kicking = new HashSet<>();

  /** Labels about which the proxy cannot say whether it has them. */
  final Set<String> broken = new HashSet<>();

  private final PriorityQueue<Task> tasks =
      new PriorityQueue<>(Comparator.comparingLong(Task::at).thenComparingLong(Task::number));
  private long now = 1_000;
  private long scheduled;

  FakeProxy(Path folder) {
    this.folder = folder;
    for (var name : List.of("lobby", "pvp", "games")) servers.put(name, new Server(name));
  }

  /** Starts with these files. Null leaves one out. */
  FakeProxy start(String config, String presets) {
    try {
      write("config.yml", config == null ? "" : config);
      if (presets != null) write("presets.json", presets);
      core = new NetworkCore<>(this, folder, SECRET);
      return this;
    } catch (IOException e) {
      return fail(e);
    }
  }

  void write(String file, String text) {
    try {
      Files.write(folder.resolve(file), text.getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      fail(e);
    }
  }

  static UUID idOf(String name) {
    return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
  }

  Connection join(String name, String server) {
    return login(name).moveTo(server);
  }

  /** The player is on the proxy, but on no server yet. */
  Player login(String name) {
    var player = new Player(name);
    players.put(player.id, player);
    return player;
  }

  List<String> admin(String... args) {
    return core.admin(args);
  }

  void reload() {
    var said = admin("reload");
    assertTrue(said.contains("Reloaded."), said::toString);
  }

  /** Lets time pass and does what was planned meanwhile, in order. */
  void advance(long millis) {
    long until = now + millis;
    while (!tasks.isEmpty() && tasks.peek().at() <= until) {
      var next = tasks.poll();
      now = next.at();
      next.task().run();
    }
    now = until;
  }

  int waiting() {
    return tasks.size();
  }

  @Override
  public UUID id(Player player) {
    return player.id;
  }

  @Override
  public String name(Player player) {
    return player.name;
  }

  @Override
  public Player byId(UUID id) {
    return players.get(id);
  }

  @Override
  public Collection<String> players() {
    return players.values().stream().map(player -> player.name).toList();
  }

  @Override
  public boolean online(Player player) {
    return player.online;
  }

  @Override
  public boolean allowed(Player player, String permission) {
    return player.permissions.contains(permission);
  }

  @Override
  public boolean mayUseServerCommand(Player player) {
    return !withoutServerCommand.contains(player.name);
  }

  @Override
  public Collection<String> servers() {
    return servers.keySet();
  }

  @Override
  public Collection<String> servers(Player player) {
    var meanwhile = onServers;
    onServers = null;
    if (meanwhile != null) meanwhile.run();
    return servers.keySet().stream().filter(s -> !restricted.contains(s)).toList();
  }

  @Override
  public CompletionStage<Boolean> ping(String server) {
    pinged.add(server);
    if (slowPings.containsKey(server)) return slowPings.get(server);
    if (hanging.contains(server)) return new CompletableFuture<>();
    if (down.contains(server)) return CompletableFuture.failedFuture(new IOException("refused"));
    return CompletableFuture.completedFuture(true);
  }

  @Override
  public CompletionStage<List<String>> complete(Player player, String line) {
    return CompletableFuture.completedFuture(suggestions);
  }

  @Override
  public boolean owns(Player player, String label) {
    if (broken.contains(label)) throw new IllegalStateException("broken plugin");
    if (label.equals("server") && !mayUseServerCommand(player)) return false;
    return has(label) && !forbidden.contains(label);
  }

  @Override
  public boolean has(String label) {
    return commands.contains(label);
  }

  @Override
  public CompletionStage<String> vet(Player player, String line) {
    return others.apply(line);
  }

  @Override
  public CompletionStage<Boolean> run(Player player, String line) {
    return ran(player.name, line);
  }

  @Override
  public CompletionStage<Boolean> runAsConsole(String line) {
    return ran("console", line);
  }

  private CompletionStage<Boolean> ran(String who, String line) {
    ran.add(who + ": " + line);
    onRun.accept(line);
    var pending = slow.get(line.split(" ")[0]);
    return pending != null ? pending : CompletableFuture.completedFuture(true);
  }

  @Override
  public CompletionStage<Boolean> connect(Player player, String server) {
    if (hanging.contains(server)) return new CompletableFuture<>();
    if (kicking.contains(server)) return CompletableFuture.completedFuture(true);
    if (!refusesConnections) player.moveTo(server);
    return CompletableFuture.completedFuture(!refusesConnections);
  }

  @Override
  public synchronized void later(Runnable task, long millis) {
    tasks.add(new Task(task, now + millis, scheduled++));
  }

  @Override
  public long nanoTime() {
    return now * 1_000_000;
  }

  @Override
  public void warn(String message) {
    log.add(message);
  }
}

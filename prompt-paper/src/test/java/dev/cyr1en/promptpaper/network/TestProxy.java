package dev.cyr1en.promptpaper.network;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptproxy.NetworkCore;
import dev.cyr1en.promptproxy.ProxyPlatform;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.mockbukkit.mockbukkit.ServerMock;

/**
 * A proxy in the test's own JVM: the real {@link NetworkCore} between the plugin under test, which
 * is the server {@value #HERE}, and any number of simulated servers.
 *
 * <pre>{@code
 * class SomethingTest extends MockBukkitTest {
 *   @TempDir Path folder;
 *
 *   @Test
 *   void something() {
 *     var proxy = new TestProxy(plugin, folder);          // plugin.network() is now the real link
 *     var ann = createPlayer("Ann");
 *     proxy.join(ann);                                    // linked
 *     var bob = proxy.join("Bob", "survival");            // on a simulated server, linked as well
 *     proxy.server("survival")
 *         .answer(Message.Check.class, c -> new Message.CheckResult(c.question(), true));
 *
 *     proxy.command("msg");                               // now the proxy owns /msg
 *     proxy.type(ann, "msg <p:Who?> hi");                 // reaches the plugin as Message.Prompt
 *     // ... answer the prompt ...
 *     assertEquals(List.of("Ann: msg Bob hi"), proxy.ran);
 *
 *     proxy.move(bob, TestProxy.HERE);                    // bob.player() is a player here
 *     performTicks(30);                                   // what has no answer by now times out
 *   }
 * }
 * }</pre>
 *
 * <p>Messages arrive at once, on the thread of the test. A simulated server passes a {@code Check}
 * without a filter and stays silent on everything else, until {@link Server#answer} says otherwise.
 * What it was told is in {@link Server#heard}. Delays of the proxy pass with the ticks of the test.
 */
public final class TestProxy implements ProxyPlatform<TestProxy.Person> {
  public static final String HERE = "here";
  public static final String SECRET = "secret";

  /** One player of the network, wherever they are. */
  public static final class Person {
    public final UUID id;
    public final String name;

    /** Permissions on the proxy. */
    public final Set<String> permissions = new HashSet<>();

    private TestPlayerMock player;
    private String server;

    private Person(UUID id, String name) {
      this.id = id;
      this.name = name;
    }

    /** The player on the server under test, or null while they are somewhere else. */
    public TestPlayerMock player() {
      return player;
    }

    public String server() {
      return server;
    }
  }

  /** A server that says what the test tells it to. */
  public static final class Server {
    /** Everything the proxy said to this server after its greetings, oldest first. */
    public final List<Message> heard = new ArrayList<>();

    private final Map<Class<?>, Function<Message, Message>> answers = new HashMap<>();
    private final Map<Person, Link> links = new HashMap<>();
    private final TestProxy proxy;

    private Server(TestProxy proxy) {
      this.proxy = proxy;
      answer(Message.Check.class, c -> new Message.CheckResult(c.question(), c.who().isEmpty()));
    }

    /** Answers every message of this kind at once. A null answer means silence. */
    public <Q extends Message> Server answer(Class<Q> question, Function<Q, Message> answer) {
      answers.put(question, asked -> answer.apply(question.cast(asked)));
      return this;
    }

    /** Says something to the proxy over the connection of one of this server's players. */
    public void say(Person carrier, Message message) {
      links.get(carrier).send(message, frame -> proxy.core.received(carrier, frame));
    }

    /** Reports how one of this server's players looks. */
    public void show(Person player, boolean shown, String skin, String label) {
      say(player, new Message.State(shown, skin, label, "<", ">"));
    }

    /** What was heard of one kind, oldest first. */
    public <M extends Message> List<M> heard(Class<M> kind) {
      return heard.stream().filter(kind::isInstance).map(kind::cast).toList();
    }

    private void receive(Person player, byte[] frame) {
      if (Link.isGreeting(frame)) {
        var greeting = Link.greeted(Link.key(SECRET), frame, null);
        links.put(player, assertInstanceOf(Link.Greeting.Readable.class, greeting).link());
        show(player, true, "", "");
        return;
      }
      Message message;
      try {
        message = links.get(player).open(frame);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      heard.add(message);
      var answer = answers.getOrDefault(message.getClass(), asked -> null).apply(message);
      if (answer != null) say(player, answer);
    }
  }

  /** What ran on the proxy as a player, such as {@code Ann: server survival}. */
  public final List<String> ran = new ArrayList<>();

  /** What ran on the proxy as its console. */
  public final List<String> console = new ArrayList<>();

  public final List<String> log = new ArrayList<>();

  /** Servers that no player can join and no ping reaches. */
  public final Set<String> down = new HashSet<>();

  /** What the proxy suggests for a line. */
  public Function<String, List<String>> completions = line -> List.of();

  /** What happens to a message on its way to the server under test. */
  UnaryOperator<byte[]> toHere = UnaryOperator.identity();

  final NetworkCore<Person> core;
  private final CommandPrompter plugin;
  private final ProxyLink link;
  private final Path folder;
  private final Map<UUID, Person> people = new LinkedHashMap<>();
  private final Map<String, Server> servers = new LinkedHashMap<>();
  private final Map<String, BiConsumer<Person, String>> commands = new HashMap<>();

  /**
   * Starts the link of the mocked plugin and makes it {@code plugin.network()}.
   *
   * @param folder an empty one. {@code proxy} in it holds the proxy's files, {@code server} is the
   *     plugin's data folder unless the test has given it another one.
   */
  public TestProxy(CommandPrompter plugin, Path folder) throws IOException {
    this.plugin = plugin;
    this.folder = Files.createDirectories(folder.resolve("proxy"));
    if (plugin.getDataFolder() == null) {
      when(plugin.getDataFolder()).thenReturn(folder.resolve("server").toFile());
    }
    var data = Files.createDirectories(plugin.getDataFolder().toPath());
    if (Files.notExists(data.resolve("network.key"))) {
      Files.writeString(data.resolve("network.key"), SECRET);
    }
    if (plugin.getConfigLoader().getPromptConfig().skullNameFormat() == null) {
      when(plugin.getConfigLoader().getPromptConfig().skullNameFormat()).thenReturn("%s");
    }
    core = new NetworkCore<>(this, this.folder, SECRET);
    link = new ProxyLink(plugin);
    link.start();
    when(plugin.network()).thenReturn(link);
    when(plugin.getProxyLink()).thenReturn(link);
  }

  /** The link under test. */
  public ProxyLink link() {
    return link;
  }

  // ---- Players and servers ------------------------------------------------------------------

  /** Connects a player who is on the server under test. */
  public Person join(Player player) {
    var person = new Person(player.getUniqueId(), player.getName());
    people.put(person.id, person);
    arrive(person, (TestPlayerMock) player);
    return person;
  }

  /** Connects a new player to a simulated server. */
  public Person join(String name, String server) {
    var person = new Person(UUID.randomUUID(), name);
    people.put(person.id, person);
    arrive(person, server);
    return person;
  }

  /** The one who is, or was, this player. */
  public Person person(Player player) {
    return people.get(player.getUniqueId());
  }

  /** Moves a player to another server. One who comes back here has a new {@code player()}. */
  public void move(Person person, String server) {
    leave(person);
    if (server.equals(HERE)) {
      var mock = (ServerMock) Bukkit.getServer();
      var player = new TestPlayerMock(mock, person.name, person.id);
      mock.addPlayer(player);
      arrive(person, player);
    } else {
      arrive(person, server);
    }
  }

  public void quit(Person person) {
    leave(person);
    people.remove(person.id);
    core.quit(person);
  }

  /** A simulated server. The proxy knows it from the first time it is mentioned. */
  public Server server(String name) {
    if (name.equals(HERE)) throw new IllegalArgumentException("this one is not simulated");
    return servers.computeIfAbsent(name, n -> new Server(this));
  }

  private void arrive(Person person, String server) {
    var there = server(server);
    person.server = server;
    core.joined(person, server, frame -> there.receive(person, frame));
  }

  private void arrive(Person person, TestPlayerMock player) {
    person.player = player;
    person.server = HERE;
    player.onPluginMessage(frame -> core.received(person, frame));
    core.joined(person, HERE, frame -> deliver(player, toHere.apply(frame)));
  }

  /** As Paper does it, except that an error in the plugin fails the test. */
  static void deliver(Player player, byte[] frame) {
    var messenger = Bukkit.getMessenger();
    for (var registration : messenger.getIncomingChannelRegistrations(Link.CHANNEL)) {
      registration.getListener().onPluginMessageReceived(Link.CHANNEL, player, frame);
    }
  }

  private static void leave(Person person) {
    if (person.player != null) person.player.disconnect();
    person.player = null;
  }

  // ---- The proxy ----------------------------------------------------------------------------

  /** Gives the proxy a command that only notes in {@link #ran} that it ran. */
  public void command(String label) {
    command(label, (person, line) -> {});
  }

  /** Gives the proxy a command that does something as well. */
  public void command(String label, BiConsumer<Person, String> action) {
    commands.put(label, action);
  }

  /**
   * Types a command, without a slash, as this player.
   *
   * @return false if the proxy lets it through to the player's server
   */
  public boolean type(Player player, String line) {
    var person = person(player);
    if (core.prompt(person, line)) return true;
    if (!owns(person, line.split(" ", 2)[0])) return false;
    run(person, line);
    return true;
  }

  /** Writes {@code config.yml} or {@code presets.json} of the proxy part and reloads it. */
  public List<String> write(String file, String text) throws IOException {
    Files.writeString(folder.resolve(file), text);
    return core.admin(new String[] {"reload"});
  }

  /** What {@code /cmdpproxy status} says about one server. */
  public String status(String server) {
    return core.admin(new String[] {"status"}).stream()
        .filter(line -> line.startsWith(server + ": "))
        .map(line -> line.substring(server.length() + 2))
        .findFirst()
        .orElseThrow();
  }

  @Override
  public UUID id(Person person) {
    return person.id;
  }

  @Override
  public String name(Person person) {
    return person.name;
  }

  @Override
  public Person byId(UUID id) {
    return people.get(id);
  }

  @Override
  public boolean online(Person person) {
    return people.get(person.id) == person;
  }

  @Override
  public boolean allowed(Person person, String permission) {
    return person.permissions.contains(permission);
  }

  @Override
  public Collection<String> servers() {
    var names = new ArrayList<>(servers.keySet());
    names.add(HERE);
    return names;
  }

  @Override
  public Collection<String> servers(Person person) {
    return servers();
  }

  @Override
  public CompletionStage<Boolean> ping(String server) {
    return CompletableFuture.completedFuture(!down.contains(server));
  }

  @Override
  public CompletionStage<List<String>> complete(Person person, String line) {
    return CompletableFuture.completedFuture(completions.apply(line));
  }

  @Override
  public boolean owns(Person person, String label) {
    return commands.containsKey(label);
  }

  @Override
  public CompletionStage<Boolean> run(Person person, String line) {
    ran.add(person.name + ": " + line);
    commands.get(line.split(" ", 2)[0]).accept(person, line);
    return CompletableFuture.completedFuture(true);
  }

  @Override
  public CompletionStage<Boolean> runAsConsole(String line) {
    console.add(line);
    return CompletableFuture.completedFuture(true);
  }

  @Override
  public CompletionStage<Boolean> connect(Person person, String server) {
    if (down.contains(server)) return CompletableFuture.completedFuture(false);
    move(person, server);
    return CompletableFuture.completedFuture(true);
  }

  @Override
  public void later(Runnable task, long millis) {
    Bukkit.getScheduler().runTaskLater(plugin, task, Math.max(1, (millis + 49) / 50));
  }

  @Override
  public long nanoTime() {
    return Bukkit.getCurrentTick() * 50_000_000L;
  }

  @Override
  public void log(String message) {
    log.add(message);
  }
}

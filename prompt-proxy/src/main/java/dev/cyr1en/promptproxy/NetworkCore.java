package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Holes;
import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Decision;
import dev.cyr1en.promptnetwork.Message.FollowResult;
import dev.cyr1en.promptnetwork.Message.ListResult;
import dev.cyr1en.promptnetwork.Message.Order;
import dev.cyr1en.promptnetwork.Message.Orders;
import dev.cyr1en.promptnetwork.Message.Outcome;
import dev.cyr1en.promptnetwork.Message.ServersResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * The part of the proxy that is the same on Velocity and BungeeCord. What differs is behind {@link
 * ProxyPlatform}.
 */
public final class NetworkCore<P> {
  public static final String ADMIN = "promptproxy.admin";

  private static final long REPLY_MILLIS = 750;
  private static final long ARRIVAL_MILLIS = 10_000;
  private static final long JOINING_NANOS = TimeUnit.SECONDS.toNanos(5);
  private static final long MATCHES_NANOS = TimeUnit.SECONDS.toNanos(5);
  private static final long PING_NANOS = TimeUnit.SECONDS.toNanos(10);
  private static final int LABEL = 150;

  private enum Contact {
    SILENT("no answer (plugin missing?)"),
    WRONG_KEY("wrong or missing key"),
    OTHER_VERSION("different version"),
    OTHER_ID("player forwarding is off, so UUIDs differ"),
    SWITCHED_OFF("switched off in its config.yml"),
    LINKED("linked");

    final String text;

    Contact(String text) {
      this.text = text;
    }
  }

  /** A player's place on one server. A new one starts at every server change. */
  private static final class Seat {
    final Object owner;
    final UUID player;
    final String name;
    final String server;
    final Consumer<byte[]> connection;
    final Link link;
    final long since = System.nanoTime();
    volatile Contact contact = Contact.SILENT;
    volatile boolean shown;
    volatile String skin = "";
    volatile String label = "";
    volatile String open = "<";
    volatile String close = ">";

    /** Why this server does not use the network's presets.json, or empty. */
    volatile String presets = "";

    /** The last line with a tag that the player really typed. */
    volatile Typed typed;

    volatile Matches matches;

    Seat(
        Object owner,
        UUID player,
        String name,
        String server,
        Consumer<byte[]> connection,
        Link link) {
      this.owner = owner;
      this.player = player;
      this.name = name;
      this.server = server;
      this.connection = connection;
      this.link = link;
    }

    boolean linked() {
      return contact == Contact.LINKED;
    }

    boolean joining() {
      return contact == Contact.SILENT && System.nanoTime() - since < JOINING_NANOS;
    }
  }

  /** What a typed line fixes: the words before its first tag and after its last one. */
  private record Typed(List<String> before, List<String> after) {
    /** {@code open} is where the first tag starts, {@code end} is where the last one ends. */
    static Typed of(String line, int open, int end) {
      var before = words(line.substring(0, open));
      var after = words(line.substring(end));
      // A word that touches a tag changes with the answer, as in minecraft:<Which?>.
      if (open > 0 && line.charAt(open - 1) != ' ') before.remove(before.size() - 1);
      if (end < line.length() && line.charAt(end) != ' ') after.remove(0);
      return new Typed(before, after);
    }

    /** Whether this is the typed command with only its tags filled in. */
    boolean fits(String line) {
      var words = words(line);
      int last = words.size() - after.size();
      return last >= before.size()
          && words.subList(0, before.size()).equals(before)
          && words.subList(last, words.size()).equals(after);
    }

    /** Without backslashes, because the server removes the ones that escape a character. */
    private static List<String> words(String text) {
      var words = new ArrayList<>(List.of(text.replace("\\", "").split("\\s+")));
      words.removeIf(String::isEmpty);
      return words;
    }
  }

  /** A question sent over one connection. Only that connection may answer it, once. */
  private record Question(Seat carrier, Class<? extends Message> kind, Consumer<Message> answer) {}

  /** Who passed a filter, as each server said about its own players. */
  private record Matches(
      String who,
      Set<String> servers,
      Map<String, Set<UUID>> byServer,
      List<String> silent,
      long at) {
    boolean has(Seat seat) {
      return byServer.getOrDefault(seat.server, Set.of()).contains(seat.player);
    }
  }

  private record Arrival(String server, String line, List<Order> orders, AtomicBoolean told) {}

  private record Ping(boolean up, long at) {}

  private static final class Ask {
    final long id;
    final Seat asker;
    final long request;
    final UUID target;
    final String text;
    final long until;
    volatile Seat shownOn;

    Ask(long id, Seat asker, long request, UUID target, String text, int seconds) {
      this.id = id;
      this.asker = asker;
      this.request = request;
      this.target = target;
      this.text = text;
      this.until = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
    }
  }

  private final ProxyPlatform<P> proxy;
  private final Path data;
  private final byte[] key;
  private volatile ProxyConfig config;
  private volatile SharedPresets presets;
  private volatile String problem;
  private final Map<UUID, Seat> seats = new ConcurrentHashMap<>();
  private final Map<Long, Question> questions = new ConcurrentHashMap<>();
  private final Map<Long, Ask> asks = new ConcurrentHashMap<>();
  private final Map<UUID, Arrival> arrivals = new ConcurrentHashMap<>();
  private final Map<String, Ping> pings = new ConcurrentHashMap<>();
  private final AtomicLong ids = new AtomicLong();

  /**
   * @param forwardingSecret the secret the servers already share with this proxy, or null
   */
  public NetworkCore(ProxyPlatform<P> proxy, Path data, String forwardingSecret)
      throws IOException {
    this.proxy = proxy;
    this.data = data;
    this.key = key(data.resolve("network.key"), forwardingSecret);
    this.config = ProxyConfig.read(data.resolve("absent"));
    this.presets = new SharedPresets(new byte[0]);
    try {
      load();
    } catch (IOException | RuntimeException e) {
      problem = "Using the defaults: " + e.getMessage();
      proxy.log(problem);
    }
  }

  private byte[] key(Path file, String forwardingSecret) throws IOException {
    if (!Files.exists(file)) {
      if (forwardingSecret != null) return Link.key(forwardingSecret);
      var random = new byte[32];
      new SecureRandom().nextBytes(random);
      Files.createDirectories(data);
      Files.writeString(file, HexFormat.of().formatHex(random));
      proxy.log("Copy " + file + " to plugins/CommandPrompterPaper/ on every server");
    }
    return Link.key(Files.readString(file).strip());
  }

  private void load() throws IOException {
    var next = ProxyConfig.read(data.resolve("config.yml"));
    var file = data.resolve("presets.json");
    presets = new SharedPresets(Files.exists(file) ? Files.readAllBytes(file) : new byte[0]);
    config = next;
    problem = null;
  }

  /** Reads both files again and greets every server again, which hands out the new presets. */
  private void reload() throws IOException {
    load();
    for (var seat : seats.values()) {
      var player = proxy.byId(seat.player);
      // Not one who changed servers since the loop read this seat.
      if (player != null && seats.get(seat.player) == seat) {
        joined(player, seat.server, seat.connection);
      }
    }
  }

  /** /cmdpproxy status or reload. A broken file keeps the settings that worked. */
  public List<String> admin(String[] args) {
    if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
      try {
        reload();
        return List.of("Reloaded.");
      } catch (IOException | RuntimeException e) {
        return List.of("Nothing changed: " + e.getMessage());
      }
    }
    return status();
  }

  private List<String> status() {
    var lines = new ArrayList<String>();
    if (problem != null) lines.add(problem);
    for (var name : new TreeSet<>(proxy.servers())) {
      var best =
          seats.values().stream()
              .filter(s -> s.server.equals(name))
              .max(Comparator.comparing(s -> s.contact));
      lines.add(
          name
              + ": "
              + best.map(s -> s.contact.text).orElse("nobody there, cannot check")
              + best.filter(s -> !s.presets.isEmpty()).map(s -> ", " + s.presets).orElse(""));
    }
    return lines;
  }

  /**
   * Starts a conversation over one connection to one server. The proxy always speaks first, so a
   * backend stays silent when the proxy side is not installed. Call this once the player is in game
   * there: Paper has no player to attach an earlier message to.
   */
  public void joined(P player, String server, Consumer<byte[]> connection) {
    var id = proxy.id(player);
    var seat = new Seat(player, id, proxy.name(player), server, connection, Link.fromProxy(key));
    var old = seats.put(id, seat);
    if (old != null) {
      withdraw(ask -> ask.asker == old);
      // A reload greets the same server again. A prompt that is open there can still finish.
      if (old.owner == player && old.server.equals(server)) seat.typed = old.typed;
    }
    try {
      connection.accept(
          seat.link.hello(
              new Message.Hello(server, id, presets.hash, List.copyOf(config.menuCommands()))));
    } catch (IOException e) {
      proxy.log("Could not greet " + server + ": " + e.getMessage());
    }
  }

  public void quit(P player) {
    var id = proxy.id(player);
    var seat = seats.get(id);
    // The same account may already be back on a new connection.
    if (seat == null || seat.owner != player || !seats.remove(id, seat)) return;
    arrivals.remove(id);
    withdraw(ask -> ask.asker == seat);
    for (var ask : asks.values()) if (ask.target.equals(id)) finish(ask, Decision.NOT_THERE);
  }

  /** Whether a typed line should go to the backend's prompts instead of the proxy command. */
  public boolean wantsPrompt(P player, String line) {
    var seat = seats.get(proxy.id(player));
    if (seat == null || !seat.linked()) return false;
    int open = line.indexOf(seat.open);
    int close = line.lastIndexOf(seat.close);
    if (open < 0 || close < open + seat.open.length()) return false;
    var typed = Typed.of(line, open, close + seat.close.length());
    if (typed.before().isEmpty()) return false;
    seat.typed = typed;
    return proxy.owns(player, label(line));
  }

  private static String label(String line) {
    return line.split(" ", 2)[0].toLowerCase(Locale.ROOT);
  }

  /** A server may only finish what the player typed, or what the operator lets menus start. */
  private boolean allowed(Seat seat, String line) {
    if (config.menuCommands().contains(label(line))) return true;
    var typed = seat.typed;
    if (typed == null || !typed.fits(line)) return false;
    seat.typed = null;
    return true;
  }

  public void prompt(P player, String line) {
    send(seats.get(proxy.id(player)), new Message.Prompt(line));
  }

  public void received(P carrier, byte[] frame) {
    var seat = seats.get(proxy.id(carrier));
    if (seat == null) return;
    if (Link.isNoKey(frame)) {
      if (!seat.linked()) seat.contact = Contact.WRONG_KEY;
      return;
    }
    try {
      var message = seat.link.open(frame);
      if (message != null) handle(carrier, seat, message);
      else proxy.log("Dropped a network message that was not signed for " + seat.name);
    } catch (IOException e) {
      proxy.log("Dropped a malformed network message for " + seat.name);
    } catch (RuntimeException e) {
      proxy.log("Could not handle a network message for " + seat.name + ": " + e);
    }
  }

  private void handle(P carrier, Seat seat, Message message) {
    if (message instanceof Message.State state) {
      state(carrier, seat, state);
      return;
    }
    if (message instanceof Message.Refuse refuse) {
      seat.contact =
          switch (refuse.reason()) {
            case OTHER_VERSION -> Contact.OTHER_VERSION;
            case OTHER_ID -> Contact.OTHER_ID;
            case SWITCHED_OFF -> Contact.SWITCHED_OFF;
          };
      return;
    }
    if (!seat.linked()) return;
    if (message instanceof Message.ListPlayers list) list(carrier, seat, list);
    else if (message instanceof Message.Confirm confirm) confirm(carrier, seat, confirm);
    else if (message instanceof Message.CheckResult r) answered(seat, r.question(), r);
    else if (message instanceof Message.QueryResult r) answered(seat, r.question(), r);
    else if (message instanceof Message.Run run) run(carrier, seat, run);
    else if (message instanceof Message.Follow follow) follow(carrier, seat, follow);
    else if (message instanceof Message.RanHere ran) arrived(seat, ran.succeeded());
    else if (message instanceof Message.Actions actions) actions(seat, actions);
    else if (message instanceof Message.Ask ask) ask(carrier, seat, ask);
    else if (message instanceof Message.Answer answer) decided(seat, answer);
    else if (message instanceof Message.AskCancel cancel) cancelled(seat, cancel.number());
    else if (message instanceof Message.ListServers servers) servers(carrier, seat, servers);
    else if (message instanceof Message.Complete complete) complete(carrier, seat, complete);
    else if (message instanceof Message.Presets) presets(seat);
    else if (message instanceof Message.PresetsResult result) seat.presets = result.problem();
    else
      proxy.log(
          "A server sent " + message.getClass().getSimpleName() + ", which is not its to send");
  }

  // ---- What a server says about its player --------------------------------------------------

  private void state(P player, Seat seat, Message.State state) {
    seat.shown = state.shown();
    seat.skin = state.skin();
    // Longer ones could push a full page over the size limit. The plain name is shown instead.
    seat.label = state.label().length() > LABEL ? "" : state.label();
    if (delimiter(state.open()) && delimiter(state.close())) {
      seat.open = state.open();
      seat.close = state.close();
    }
    boolean first = !seat.linked();
    seat.contact = Contact.LINKED;
    if (!first) return;
    var arrival = arrivals.get(seat.player);
    if (arrival != null && arrival.server().equals(seat.server)) runHere(seat, arrival);
    for (var ask : asks.values()) if (ask.target.equals(seat.player)) show(ask, seat);
  }

  /**
   * Has to contain a symbol. With letters or spaces alone, a server could make nearly every command
   * its players type count as one with a tag.
   */
  private static boolean delimiter(String text) {
    return text.chars().anyMatch(c -> !Character.isLetterOrDigit(c) && !Character.isWhitespace(c));
  }

  /**
   * The servers this player may know about: their own, and every one that is not hidden, not behind
   * a permission they lack and, on BungeeCord, not restricted for them. Its /glist skips those too.
   */
  private Set<String> known(P viewer, Seat from) {
    var names = new HashSet<String>();
    names.add(from.server);
    for (var name : proxy.servers(viewer)) {
      var listed = config.server(name);
      if (listed.hidden()) continue;
      var permission = listed.permission();
      if (permission.isEmpty() || proxy.allowed(viewer, permission)) names.add(name);
    }
    return names;
  }

  /** Whether someone who knows about these servers may know that the target is there. */
  private boolean visible(Set<String> known, Seat target) {
    if (!known.contains(target.server)) return false;
    return target.linked() ? target.shown : config.showUnreported() && !target.joining();
  }

  private Seat find(String nameOrId) {
    try {
      return seats.get(UUID.fromString(nameOrId));
    } catch (IllegalArgumentException e) {
      return seats.values().stream()
          .filter(s -> s.name.equalsIgnoreCase(nameOrId))
          .findFirst()
          .orElse(null);
    }
  }

  // ---- Questions to one server --------------------------------------------------------------

  private <M extends Message> void question(
      Seat carrier,
      LongFunction<Message> question,
      Class<M> kind,
      Consumer<M> answer,
      Runnable silence) {
    long id = ids.incrementAndGet();
    questions.put(id, new Question(carrier, kind, reply -> answer.accept(kind.cast(reply))));
    send(carrier, question.apply(id));
    proxy.later(
        () -> {
          if (questions.remove(id) != null) silence.run();
        },
        REPLY_MILLIS);
  }

  private void answered(Seat seat, long id, Message answer) {
    var question = questions.get(id);
    if (question == null || question.carrier() != seat || !question.kind().isInstance(answer)) {
      return;
    }
    if (questions.remove(id, question)) question.answer().accept(answer);
  }

  // ---- Players ------------------------------------------------------------------------------

  private void list(P viewer, Seat seat, Message.ListPlayers wanted) {
    var servers = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    for (var name : wanted.servers()) {
      var meant = config.expand(name, proxy.servers());
      if (meant.isEmpty()) {
        send(seat, ListResult.unknown(wanted.request(), name));
        return;
      }
      servers.addAll(meant);
    }
    var known = known(viewer, seat);
    Predicate<Seat> candidate =
        s ->
            (wanted.servers().isEmpty() || servers.contains(s.server))
                && !(wanted.withoutViewer() && s.player.equals(seat.player))
                && visible(known, s);
    if (wanted.who().isEmpty()) {
      page(seat, wanted, candidate, List.of());
      return;
    }
    var asked =
        seats.values().stream().filter(candidate).map(s -> s.server).collect(Collectors.toSet());
    matching(seat, wanted.who(), asked, wanted.fresh())
        .thenAccept(m -> page(seat, wanted, candidate.and(m::has), m.silent()));
  }

  /** Asks each server which of its own players pass the filter. Pages reuse the answer briefly. */
  private CompletableFuture<Matches> matching(
      Seat viewer, String who, Set<String> servers, boolean fresh) {
    var last = viewer.matches;
    if (!fresh
        && last != null
        && last.who().equals(who)
        && last.servers().equals(servers)
        && System.nanoTime() - last.at() < MATCHES_NANOS) {
      return CompletableFuture.completedFuture(last);
    }
    var replies = new ConcurrentHashMap<String, Set<UUID>>();
    var all =
        servers.stream()
            .map(
                server -> {
                  var done = new CompletableFuture<Void>();
                  var carrier =
                      seats.values().stream()
                          .filter(s -> s.server.equals(server) && s.linked())
                          .findAny();
                  if (carrier.isEmpty()) return CompletableFuture.<Void>completedFuture(null);
                  question(
                      carrier.get(),
                      id -> new Message.Query(id, viewer.player, viewer.name, who),
                      Message.QueryResult.class,
                      result -> {
                        replies.put(server, Set.copyOf(result.passing()));
                        done.complete(null);
                      },
                      () -> done.complete(null));
                  return done;
                })
            .toArray(CompletableFuture[]::new);
    return CompletableFuture.allOf(all)
        .thenApply(
            x -> {
              var silent = servers.stream().filter(s -> !replies.containsKey(s)).sorted().toList();
              var matches = new Matches(who, servers, replies, silent, System.nanoTime());
              viewer.matches = matches;
              return matches;
            });
  }

  private void page(
      Seat to, Message.ListPlayers asked, Predicate<Seat> wanted, List<String> silent) {
    var text = asked.text().toLowerCase(Locale.ROOT);
    var all =
        seats.values().stream()
            .filter(wanted)
            .filter(s -> contains(s.name, text) || contains(s.server, text))
            .sorted(Comparator.comparing(s -> s.name, String.CASE_INSENSITIVE_ORDER))
            .toList();
    var rows =
        all.stream()
            .skip(asked.offset())
            .limit(Math.min(asked.limit(), Message.PAGE))
            .map(s -> new ListResult.Row(s.player, s.name, s.server, s.skin, s.label))
            .toList();
    send(to, new ListResult(asked.request(), null, all.size(), silent, rows));
  }

  private static boolean contains(String value, String text) {
    return value.toLowerCase(Locale.ROOT).contains(text);
  }

  /** Finds one player, then asks their own server whether the pick still stands. */
  private void confirm(P viewer, Seat seat, Message.Confirm asked) {
    var target = find(asked.target());
    if (target == null || !on(target, asked.servers()) || !visible(known(viewer, seat), target)) {
      confirmed(seat, asked, null);
    } else if (!target.linked()) {
      // Only listed because the owner allows unreported players. Nobody there can check a filter.
      confirmed(seat, asked, asked.who().isEmpty() ? target : null);
    } else {
      question(
          target,
          id -> new Message.Check(id, seat.player, seat.name, asked.who()),
          Message.CheckResult.class,
          result -> confirmed(seat, asked, result.passes() ? target : null),
          () -> confirmed(seat, asked, null));
    }
  }

  /** Whether the target is on one of these servers or groups. No names means anywhere. */
  private boolean on(Seat target, List<String> where) {
    var here = List.of(target.server);
    return where.isEmpty() || where.stream().anyMatch(n -> !config.expand(n, here).isEmpty());
  }

  private void confirmed(Seat to, Message.Confirm asked, Seat target) {
    var found =
        target == null
            ? null
            : new Message.ConfirmResult.Found(target.player, target.name, target.server);
    send(to, new Message.ConfirmResult(asked.request(), found));
  }

  // ---- Commands -----------------------------------------------------------------------------

  private void run(P player, Seat seat, Message.Run asked) {
    var line = asked.line();
    if (!proxy.owns(player, label(line))) {
      send(seat, new Message.RunResult(asked.request(), Outcome.NOT_MINE, ""));
      return;
    }
    var problem = problem(seat, line, asked.orders());
    // Reply before running: the command may move the player off this server.
    send(seat, new Message.RunResult(asked.request(), outcome(problem), text(problem)));
    if (problem != null) return;
    proxy
        .run(player, line)
        .thenAccept(
            ran -> {
              if (ran) perform(seat, asked.orders().list());
            });
  }

  private static Outcome outcome(String problem) {
    return problem == null ? Outcome.ACCEPTED : Outcome.REFUSED;
  }

  private static String text(String problem) {
    return problem == null ? "" : problem;
  }

  private String problem(Seat seat, String line, Orders orders) {
    var problem = problem(orders);
    if (problem != null || allowed(seat, line)) return problem;
    return "the player did not type this, and " + label(line) + " is not on menu-commands";
  }

  private void actions(Seat seat, Message.Actions asked) {
    var problem = problem(asked.orders());
    send(seat, new Message.ActionsResult(asked.request(), outcome(problem), text(problem)));
    if (problem == null) perform(seat, asked.orders().list());
  }

  /** Why nothing in this list may run, or null. The commands are the proxy's own copies. */
  private String problem(Orders orders) {
    if (!orders.isEmpty() && !orders.presets().equals(presets.hash)) {
      return "this server has an older presets.json";
    }
    for (var order : orders.list()) {
      var problem = presets.problem(order.path(), order.values());
      if (problem != null) return problem;
    }
    return null;
  }

  /** Runs shared commands in order. Each waits for the delays before it, then for its own. */
  private void perform(Seat by, List<Order> orders) {
    long wait = 0;
    for (var order : orders) {
      var action = presets.actions.get(order.path());
      if (action == null) continue;
      long own = action.delayTicks() * 50L;
      // The other server waits out the action's own delay itself, since it has the same file.
      Runnable task = action.onProxy() ? () -> onProxy(by, action, order) : () -> there(by, order);
      long start = action.onProxy() ? wait + own : wait;
      if (start == 0) task.run();
      else proxy.later(task, start);
      wait += own;
    }
  }

  private void onProxy(Seat by, SharedPresets.Action action, Order order) {
    var line = Holes.fill(action.parts(), order.values());
    if (action.console()) {
      proxy.runAsConsole(line);
      return;
    }
    var player = proxy.byId(by.player);
    if (player != null) proxy.run(player, line);
  }

  /** Hands a command to the server where the picked player is now. */
  private void there(Seat by, Order order) {
    var seat = order.picked() == null ? null : seats.get(order.picked());
    if (seat == null || !seat.linked()) {
      proxy.log(order.path() + " did not run: the picked player is on no linked server");
      return;
    }
    send(seat, new Message.ActionsHere(presets.hash, by.name, order.path(), order.values()));
  }

  private void follow(P player, Seat seat, Message.Follow asked) {
    var target = seats.get(asked.target());
    // Also stops a move to a restricted server: BungeeCord's connect() does not look at that.
    if (target == null || !target.linked() || !visible(known(player, seat), target)) {
      stayed(seat, asked, FollowResult.Stayed.GONE, "");
      return;
    }
    var problem = problem(seat, asked.line(), asked.orders());
    if (problem != null) {
      stayed(seat, asked, FollowResult.Stayed.REFUSED, problem);
      return;
    }
    var arrival =
        new Arrival(target.server, asked.line(), asked.orders().list(), new AtomicBoolean());
    arrivals.put(seat.player, arrival);
    proxy.later(() -> arrivals.remove(seat.player, arrival), ARRIVAL_MILLIS);
    if (target.server.equals(seat.server)) {
      runHere(seat, arrival);
      return;
    }
    proxy
        .connect(player, target.server)
        .thenAccept(
            connected -> {
              if (!connected && arrivals.remove(seat.player, arrival)) {
                stayed(seat, asked, FollowResult.Stayed.CANNOT_JOIN, "");
              }
            });
  }

  private void stayed(Seat to, Message.Follow asked, FollowResult.Stayed why, String reason) {
    send(to, new FollowResult(asked.request(), why, reason));
  }

  /** Sent once. A reload greets the server again, and the command must not run twice. */
  private void runHere(Seat seat, Arrival arrival) {
    if (!arrival.told().compareAndSet(false, true)) return;
    send(seat, new Message.RunHere(arrival.line()));
  }

  /** The command ran, or failed, on the server the player followed someone to. */
  private void arrived(Seat seat, boolean ran) {
    var arrival = arrivals.get(seat.player);
    if (arrival == null || !arrival.server().equals(seat.server)) return;
    if (arrivals.remove(seat.player, arrival) && ran) perform(seat, arrival.orders());
  }

  private void complete(P player, Seat seat, Message.Complete asked) {
    proxy
        .complete(player, asked.line())
        .thenAccept(
            found ->
                send(
                    seat,
                    new Message.CompleteResult(
                        asked.request(),
                        found.stream().limit(Message.CompleteResult.LIMIT).toList())));
  }

  // ---- Approvals ----------------------------------------------------------------------------

  private void ask(P asker, Seat seat, Message.Ask asked) {
    var target = find(asked.target());
    int seconds = Math.max(1, Math.min(3600, asked.seconds()));
    withdraw(open -> open.asker == seat);
    if (target == null
        || !(target.linked()
            ? visible(known(asker, seat), target)
            : asked.justLeft() && target.joining())) {
      send(seat, new Message.AskResult(asked.request(), Decision.NOT_THERE));
      return;
    }
    var ask =
        new Ask(ids.incrementAndGet(), seat, asked.request(), target.player, asked.text(), seconds);
    asks.put(ask.id, ask);
    if (target.linked()) show(ask, target);
    proxy.later(
        () -> {
          tellCancelled(ask);
          finish(ask, Decision.TIMED_OUT);
        },
        TimeUnit.SECONDS.toMillis(seconds));
  }

  /** Shows the question on the server where the target is now, with the time that is left. */
  private void show(Ask ask, Seat target) {
    var asker = proxy.byId(ask.asker.player);
    if (asker == null || !visible(known(asker, ask.asker), target)) {
      finish(ask, Decision.NOT_THERE);
      return;
    }
    // Rounded up, or a one-second question would never be shown.
    long left = TimeUnit.NANOSECONDS.toSeconds(ask.until - System.nanoTime() + 999_999_999);
    if (left < 1) return;
    ask.shownOn = target;
    var viewer = proxy.byId(target.player);
    boolean named = viewer != null && known(viewer, target).contains(ask.asker.server);
    send(
        target,
        new Message.AskTarget(
            ask.id,
            ask.asker.player,
            ask.asker.name,
            named ? ask.asker.server : "",
            ask.text,
            (int) left));
  }

  private void decided(Seat seat, Message.Answer answer) {
    var ask = asks.get(answer.question());
    if (ask != null && ask.shownOn == seat) finish(ask, answer.decision());
  }

  private void cancelled(Seat seat, long request) {
    withdraw(ask -> ask.asker == seat && ask.request == request);
  }

  /** Takes questions back: their buttons stop working and nobody waits for an answer. */
  private void withdraw(Predicate<Ask> which) {
    for (var ask : asks.values()) {
      if (which.test(ask)) {
        tellCancelled(ask);
        asks.remove(ask.id);
      }
    }
  }

  private void tellCancelled(Ask ask) {
    if (asks.containsKey(ask.id) && ask.shownOn != null) {
      send(ask.shownOn, new Message.AskCancel(ask.id));
    }
  }

  private void finish(Ask ask, Decision decision) {
    if (asks.remove(ask.id) != null) {
      send(ask.asker, new Message.AskResult(ask.request, decision));
    }
  }

  // ---- Servers and presets ------------------------------------------------------------------

  /** Counts only players this viewer may see, so a vanished one does not show up as a number. */
  private void servers(P player, Seat seat, Message.ListServers asked) {
    var known = known(player, seat);
    var all = known.stream().sorted(config.order()).toList();
    var names =
        all.stream().skip(asked.offset()).limit(Math.min(asked.limit(), Message.PAGE)).toList();
    var up = names.stream().map(this::up).toList();
    CompletableFuture.allOf(up.toArray(CompletableFuture[]::new))
        .thenRun(
            () -> {
              var rows = new ArrayList<ServersResult.Row>();
              for (int i = 0; i < names.size(); i++) {
                rows.add(row(names.get(i), up.get(i).join(), known));
              }
              send(seat, new ServersResult(asked.request(), all.size(), rows));
            });
  }

  private ServersResult.Row row(String name, boolean up, Set<String> known) {
    var listed = config.server(name);
    long players =
        seats.values().stream().filter(s -> s.server.equals(name) && visible(known, s)).count();
    return new ServersResult.Row(name, listed.title(), listed.icon(), up, (int) players);
  }

  /** A server with players on it is up. Any other one is pinged, at most every ten seconds. */
  private CompletableFuture<Boolean> up(String server) {
    if (seats.values().stream().anyMatch(s -> s.server.equals(server))) {
      return CompletableFuture.completedFuture(true);
    }
    var last = pings.get(server);
    if (last != null && System.nanoTime() - last.at() < PING_NANOS) {
      return CompletableFuture.completedFuture(last.up());
    }
    var done = new CompletableFuture<Boolean>();
    proxy.ping(server).whenComplete((ok, error) -> done.complete(error == null && ok));
    proxy.later(() -> done.complete(false), REPLY_MILLIS);
    return done.whenComplete((ok, error) -> pings.put(server, new Ping(ok, System.nanoTime())));
  }

  private void presets(Seat seat) {
    var file = presets.file;
    int size = Message.PresetsPart.SIZE;
    int parts = Math.max(1, (file.length + size - 1) / size);
    for (int i = 0; i < parts; i++) {
      var bytes = Arrays.copyOfRange(file, i * size, Math.min((i + 1) * size, file.length));
      send(seat, new Message.PresetsPart(i, parts, bytes));
    }
  }

  // ---- Sending ------------------------------------------------------------------------------

  private void send(Seat seat, Message message) {
    if (seat == null || seats.get(seat.player) != seat) return;
    // Losing one only makes the question time out. Sending it would get the player disconnected.
    if (!seat.link.send(message, seat.connection)) {
      proxy.log("A " + message.getClass().getSimpleName() + " message is too large to send");
    }
  }
}

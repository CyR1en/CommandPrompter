package dev.cyr1en.promptpaper.network;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Link.Greeting;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Decision;
import dev.cyr1en.promptnetwork.Message.Refuse;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.LongFunction;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerUnregisterChannelEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * The link to a proxy that has the proxy part. Each player's connection carries its own signed
 * conversation. The proxy starts it, and before its greeting this server sends nothing at all.
 *
 * <p>Messages are read and handled on the scheduler of the player they came with. The lock of a
 * {@link Connection} covers what other threads can reach. It is never held while a question is
 * completed, because the code behind it may use the connection of another player.
 */
public final class ProxyLink implements Network, PluginMessageListener, Listener {

  /** How this server and the proxy stand, seen from here. A later one is a better one. */
  public enum Contact {
    /** Messages travel over players' connections, and nobody is online. */
    NOBODY,
    /** The proxy has greeted nobody here. */
    SILENT,
    WRONG_KEY,
    OTHER_VERSION,
    OTHER_ID,
    SWITCHED_OFF,
    LINKED
  }

  /** With longer names, a full page of players could be too large to send. */
  private static final int LABEL = 150;

  private static final int JOINING_TICKS = 5 * 20;
  private static final int REFRESH_TICKS = 60 * 20;
  private static final int VANISH_TICKS = 20;

  private static final class Connection {
    final Player player;
    volatile Contact contact = Contact.SILENT;

    /** Null unless linked. */
    volatile Message.Hello hello;

    volatile boolean justJoined;

    // Only for the player's scheduler.
    byte[] greeting;
    boolean refreshing;

    // Only with the lock.
    /** Stays when the link goes off. Its numbers go on if the same greeting is answered again. */
    Link link;

    Message.State said;
    final Map<Long, Question<?>> questions = new LinkedHashMap<>();

    Connection(Player player) {
      this.player = player;
    }
  }

  private static final class Question<R extends Message.Reply> {
    final long id;
    final Class<R> kind;
    final LongFunction<? extends Message> message;
    final CompletableFuture<Optional<R>> result = new CompletableFuture<>();
    boolean sent;

    Question(long id, Class<R> kind, LongFunction<? extends Message> message) {
      this.id = id;
      this.kind = kind;
      this.message = message;
    }

    void answer(Message.Reply reply) {
      result.complete(Optional.of(kind.cast(reply)));
    }

    void silence() {
      result.complete(Optional.empty());
    }
  }

  private final CommandPrompter plugin;
  private final Map<UUID, Connection> connections = new ConcurrentHashMap<>();
  private final Map<Class<?>, BiConsumer<Player, Message>> handlers = new ConcurrentHashMap<>();
  private final AtomicLong numbers = new AtomicLong();

  /** What the log has already explained since the last reload. */
  private final Set<Contact> explained = ConcurrentHashMap.newKeySet();

  /** Null when this server has no secret. */
  private volatile byte[] key;

  private volatile boolean linkedBefore;

  /** Whether the log has said that this version of Paper does not let {@link #keepOpen} work. */
  private final AtomicBoolean cannotOpen = new AtomicBoolean();

  public ProxyLink(CommandPrompter plugin) {
    this.plugin = plugin;
    offerNothing();
  }

  private void go(Player player, long run) {
    ask(player, GO, Message.RunResult.class, id -> new Message.Go(id, run))
        .thenRun(() -> tell(player, new Message.MayLeave(run)));
  }

  /** Answers as a server that has nothing to offer, until {@link #on} says who does. */
  private void offerNothing() {
    // Back to the proxy as it came, so that the command does what it does without prompts.
    on(
        Message.Prompt.class,
        (player, prompt) ->
            ask(
                    player,
                    COMMAND,
                    Message.RunResult.class,
                    id -> new Message.Run(id, prompt.line(), Message.Orders.NONE))
                .thenAccept(
                    result ->
                        result
                            .filter(r -> r.outcome() == Message.Outcome.ACCEPTED)
                            .ifPresent(r -> go(player, r.request()))));
    on(
        Message.Check.class,
        (player, check) -> {
          var asked = Bukkit.getPlayer(check.player());
          boolean passes = asked != null && check.who().isEmpty() && shown(asked);
          tell(player, new Message.CheckResult(check.question(), passes));
        });
    on(
        Message.Query.class,
        (player, query) -> {
          var passing = new ArrayList<UUID>();
          if (query.who().isEmpty()) {
            for (var one : Bukkit.getOnlinePlayers()) {
              if (shown(one)) passing.add(one.getUniqueId());
            }
          }
          tell(player, new Message.QueryResult(query.question(), passing));
        });
    on(Message.RunHere.class, (player, run) -> tell(player, new Message.RanHere(false)));
    on(
        Message.AskTarget.class,
        (player, ask) -> tell(player, new Message.Answer(ask.question(), Decision.BUSY)));
  }

  /** Listens for a proxy. Call this once vanish plugins are hooked. */
  public void start() {
    key = readKey();
    var messenger = plugin.getServer().getMessenger();
    messenger.registerOutgoingPluginChannel(plugin, Link.CHANNEL);
    messenger.registerIncomingPluginChannel(plugin, Link.CHANNEL, this);
    plugin.getServer().getPluginManager().registerEvents(this, plugin);
    Bukkit.getOnlinePlayers().forEach(this::connection);
  }

  public void stop() {
    var messenger = plugin.getServer().getMessenger();
    messenger.unregisterIncomingPluginChannel(plugin, Link.CHANNEL, this);
    messenger.unregisterOutgoingPluginChannel(plugin, Link.CHANNEL);
    HandlerList.unregisterAll(this);
    connections.values().forEach(ProxyLink::close);
    connections.clear();
  }

  /**
   * Reads the key again and answers the last greeting of every connection again, so that a new key
   * or setting takes effect without the proxy's help.
   */
  public void reload() {
    key = readKey();
    explained.clear();
    for (var c : connections.values()) {
      onPlayer(
          c.player,
          () -> {
            try {
              if (c.greeting != null) answer(c, true);
            } catch (RuntimeException e) {
              // This may run in here at once, and the other players still need their answer.
              plugin
                  .getLogger()
                  .log(Level.SEVERE, "Could not link " + c.player.getName() + " again", e);
            }
          },
          () -> {});
    }
  }

  /** How this server stands with the proxy: as well as its best connection. */
  public Contact contact() {
    if (!enabled()) return Contact.SWITCHED_OFF;
    return connections.values().stream()
        .map(c -> c.contact)
        .max(Comparator.naturalOrder())
        .orElse(Contact.NOBODY);
  }

  private boolean enabled() {
    return plugin.getConfigLoader().getConfig().networkEnabled();
  }

  private byte[] readKey() {
    try {
      return NetworkKey.read(
          plugin.getDataFolder().toPath().resolve("network.key"),
          System.getenv("PAPER_VELOCITY_SECRET"),
          Path.of("config", "paper-global.yml"));
    } catch (IOException e) {
      plugin.getPluginLogger().warn(e.getMessage());
      return null;
    }
  }

  private void onPlayer(Player player, Runnable task, Runnable retired) {
    PlayerExecutor.forPlayer(plugin, player).execute(task, retired);
  }

  // ---- Players come and go ------------------------------------------------------------------

  @EventHandler(priority = EventPriority.LOWEST)
  public void onJoin(PlayerJoinEvent event) {
    var c = connection(event.getPlayer());
    c.justJoined = true;
    c.player.getScheduler().runDelayed(plugin, task -> c.justJoined = false, null, JOINING_TICKS);
  }

  /**
   * After {@link CommandPrompter#onPlayerQuit}: a question that ended before the session was gone
   * would make a waiting command fail and run its on_cancel commands.
   */
  @EventHandler(priority = EventPriority.MONITOR)
  public void onQuit(PlayerQuitEvent event) {
    var c = known(event.getPlayer());
    if (c != null) {
      connections.remove(c.player.getUniqueId(), c);
      close(c);
    }
  }

  /**
   * The proxy believes the last thing it was told, so it would go on showing players who vanish
   * after this. {@link #stop} comes too late to tell it, because Bukkit refuses messages by then.
   */
  @EventHandler(priority = EventPriority.MONITOR)
  public void onDisable(PluginDisableEvent event) {
    if (!plugin.equals(event.getPlugin())) return;
    for (var c : connections.values()) {
      synchronized (c) {
        if (c.hello != null) refuse(c, Refuse.Reason.SWITCHED_OFF);
      }
    }
  }

  /** Any client may say this at any time. An unmodified one never does. */
  @EventHandler
  public void onUnregister(PlayerUnregisterChannelEvent event) {
    if (!event.getChannel().equals(Link.CHANNEL)) return;
    var c = known(event.getPlayer());
    if (c != null && c.hello != null) keepOpen(c.player);
  }

  /**
   * Has Paper send what this server says even if the client does not listen to the channel, or it
   * could keep its player out of every list and menu of the network. The client has no say in this:
   * only the proxy hears the channel, and its greeting has shown that it is there.
   */
  private void keepOpen(Player player) {
    if (player.getListeningPluginChannels().contains(Link.CHANNEL)) return;
    try {
      // The set behind that method. Paper has no other way to change it, and it belongs to the
      // player's thread, which every caller is on.
      @SuppressWarnings("unchecked")
      var channels = (Set<String>) player.getClass().getMethod("channels").invoke(player);
      channels.add(Link.CHANNEL);
    } catch (ReflectiveOperationException | RuntimeException e) {
      // Once is enough: it is the same for every player, and a client can repeat it.
      if (cannotOpen.getAndSet(true)) return;
      plugin
          .getPluginLogger()
          .warn(
              "The client of %s has closed the channel to the proxy, and the plugin cannot open it"
                  + " again on this version of Paper. Whoever does this is missing in the lists of"
                  + " the network. Please report this: %s",
              player.getName(), e);
    }
  }

  /** Null for someone who has left, even if they are back already as another player object. */
  private Connection known(Player player) {
    var c = connections.get(player.getUniqueId());
    return c != null && c.player == player ? c : null;
  }

  private Connection connection(Player player) {
    return connections.compute(
        player.getUniqueId(),
        (id, known) -> known != null && known.player == player ? known : new Connection(player));
  }

  private static void close(Connection c) {
    List<Question<?>> open;
    synchronized (c) {
      c.hello = null;
      open = List.copyOf(c.questions.values());
      c.questions.clear();
    }
    open.forEach(Question::silence);
  }

  // ---- What the proxy says ------------------------------------------------------------------

  @Override
  public void onPluginMessageReceived(String channel, Player player, byte[] frame) {
    onPlayer(player, () -> received(player, frame), () -> {});
  }

  private void received(Player player, byte[] frame) {
    if (!player.isOnline()) return;
    var c = connection(player);
    if (Link.isGreeting(frame)) {
      greeted(c, frame);
      return;
    }
    // Without a link there is nothing to check a message against, and nothing to say.
    if (c.hello == null) return;
    Message message;
    try {
      message = c.link.open(frame);
    } catch (IOException e) {
      plugin.getPluginLogger().warn("Dropped a malformed network message for " + player.getName());
      return;
    }
    if (message == null) dropped(player);
    else if (message instanceof Message.Reply reply) answered(c, reply);
    else handle(player, message);
  }

  private void dropped(Player player) {
    plugin
        .getPluginLogger()
        .warn("Dropped a network message that was not signed for " + player.getName());
  }

  private void handle(Player player, Message message) {
    var handler = handlers.get(message.getClass());
    if (handler != null) handler.accept(player, message);
  }

  private void greeted(Connection c, byte[] frame) {
    if (Arrays.equals(frame, c.greeting)) return;
    if (c.hello != null && read(c, key, frame) instanceof Greeting.Unreadable) {
      dropped(c.player);
      return;
    }
    c.greeting = frame;
    answer(c, false);
  }

  private static Greeting read(Connection c, byte[] key, byte[] frame) {
    return key == null ? new Greeting.Unreadable() : Link.greeted(key, frame, c.link);
  }

  /**
   * Answers the last greeting.
   *
   * @param again whether it was answered before. Then the conversation goes on, and the proxy can
   *     still answer what it was asked.
   */
  private void answer(Connection c, boolean again) {
    // A reload on another thread may change either one meanwhile.
    var key = this.key;
    boolean on = enabled();
    // Only for a greeting that will be linked. A client can send any number of others, and this
    // runs other plugins' placeholders, which is also why it does not happen with the lock.
    var state =
        on
                && read(c, key, c.greeting) instanceof Greeting.Readable(var link, var hello)
                && hello.player().equals(c.player.getUniqueId())
            ? look(c.player)
            : null;
    if (state != null) keepOpen(c.player);
    var unanswered = new ArrayList<Question<?>>();
    synchronized (c) {
      // Numbers are taken over from the earlier link here, so nothing may be sent meanwhile.
      switch (read(c, key, c.greeting)) {
        case Greeting.Unreadable unreadable -> {
          // The proxy believes the last signed word. This one makes it forget the player, who
          // could otherwise vanish without the proxy hearing of it.
          if (c.hello != null) refuse(c, Refuse.Reason.SWITCHED_OFF);
          c.player.sendPluginMessage(plugin, Link.CHANNEL, Link.noKey());
          c.hello = null;
          c.contact = Contact.WRONG_KEY;
        }
        case Greeting.OtherVersion(var link, var version) -> {
          c.link = link;
          refuse(c, Refuse.Reason.OTHER_VERSION);
          c.contact = Contact.OTHER_VERSION;
        }
        case Greeting.Readable(var link, var hello) -> {
          c.link = link;
          if (!on) {
            refuse(c, Refuse.Reason.SWITCHED_OFF);
            c.contact = Contact.SWITCHED_OFF;
          } else if (state == null) {
            refuse(c, Refuse.Reason.OTHER_ID);
            c.contact = Contact.OTHER_ID;
          } else {
            // The proxy ignores everything that comes before the state, and may reply to that.
            c.hello = hello;
            c.contact = Contact.LINKED;
            c.said = state;
            send(c, state);
          }
        }
      }
      for (var question : List.copyOf(c.questions.values())) {
        boolean open = c.hello != null && (question.sent ? again : send(c, question));
        if (!open) {
          c.questions.remove(question.id);
          unanswered.add(question);
        }
      }
    }
    unanswered.forEach(Question::silence);
    if (c.hello == null) {
      explain(c.contact);
      return;
    }
    linkedBefore = true;
    keepFresh(c);
    reported(c.player, state);
    handle(c.player, c.hello);
  }

  private void refuse(Connection c, Refuse.Reason reason) {
    c.hello = null;
    send(c, new Refuse(Link.VERSION, reason));
  }

  private void explain(Contact contact) {
    if (!enabled() || contact == Contact.SWITCHED_OFF || !explained.add(contact)) return;
    plugin
        .getPluginLogger()
        .warn(
            switch (contact) {
              case WRONG_KEY ->
                  "The proxy greeted this server, but "
                      + (key == null ? "there is no network key here" : "the network key differs")
                      + ". Copy network.key from the proxy's plugin folder to"
                      + " plugins/CommandPrompterPaper/ and run /cmdp reload. With Velocity's modern"
                      + " forwarding there is no such file: use the same forwarding secret on both"
                      + " sides, and delete any network.key on both."
                      + (key == null
                          ? " Without a proxy, ignore this: a modified client can send a greeting too."
                          : "");
              case OTHER_VERSION ->
                  "The proxy has another version of CommandPrompter. Update the older side. Until"
                      + " then this server works on its own.";
              case OTHER_ID ->
                  "The proxy knows a player here by another UUID, because player forwarding is off."
                      + " Turn it on for the proxy and for this server. Until then this server works"
                      + " on its own.";
              default -> throw new IllegalArgumentException(contact.name());
            });
  }

  private void answered(Connection c, Message.Reply reply) {
    Question<?> question;
    synchronized (c) {
      question = c.questions.get(reply.request());
      if (question == null || !question.kind.isInstance(reply)) return;
      c.questions.remove(question.id);
    }
    question.answer(reply);
  }

  // ---- How a player looks -------------------------------------------------------------------

  /** Names change without an event. Every player has their own moment within the minute. */
  private void keepFresh(Connection c) {
    if (c.refreshing) return;
    c.refreshing = true;
    int first = 1 + Math.floorMod(c.player.getUniqueId().hashCode(), REFRESH_TICKS);
    var scheduler = c.player.getScheduler();
    scheduler.runAtFixedRate(plugin, task -> report(c), null, first, REFRESH_TICKS);
    int soon = 1 + first % VANISH_TICKS;
    scheduler.runAtFixedRate(plugin, task -> reportVanish(c), null, soon, VANISH_TICKS);
  }

  /** Not every vanish plugin has an event, and nobody should be seen for up to a minute. */
  private void reportVanish(Connection c) {
    boolean shown = shown(c.player);
    synchronized (c) {
      if (c.hello == null || c.said.shown() == shown) return;
    }
    report(c);
  }

  @Override
  public void refresh(Player player) {
    var c = known(player);
    if (c == null || c.hello == null) return;
    // SuperVanish announces a change before it makes it, and another plugin can still refuse it.
    c.player.getScheduler().runDelayed(plugin, task -> report(c), null, 1);
  }

  private void report(Connection c) {
    if (c.hello == null) return;
    var state = look(c.player);
    synchronized (c) {
      if (c.hello == null || state.equals(c.said)) return;
      send(c, state);
      c.said = state;
    }
    reported(c.player, state);
  }

  /** What the proxy hides from now on must not show here either. Call this without the lock. */
  private void reported(Player player, Message.State state) {
    var approvals = plugin.getApprovalCoordinator();
    if (!state.shown() && approvals != null) approvals.onTargetVanished(player);
  }

  private Message.State look(Player player) {
    var format = plugin.getConfigLoader().getPromptConfig().skullNameFormat();
    var name = HeadCache.formatName(format, player.getName());
    var label = PapiTextUtil.expandForPlayer(plugin, player, name);
    var tag = plugin.getConfigLoader().getConfig().parserConfig();
    return new Message.State(
        shown(player),
        skin(player),
        label.length() > LABEL ? "" : label,
        tag.opening(),
        tag.closing());
  }

  private boolean shown(Player player) {
    return !plugin.hooks().vanish().isVanished(player);
  }

  /** The last part of the skin's address on Mojang's texture server, or empty without a skin. */
  private static String skin(Player player) {
    var skin = player.getPlayerProfile().getTextures().getSkin();
    return skin == null ? "" : skin.getPath().substring(skin.getPath().lastIndexOf('/') + 1);
  }

  // ---- What this server says ----------------------------------------------------------------

  /** Call this with the connection's lock, which keeps the order of the numbers. */
  private boolean send(Connection c, Message message) {
    boolean sent =
        c.link.send(message, frame -> c.player.sendPluginMessage(plugin, Link.CHANNEL, frame));
    if (!sent) {
      plugin
          .getPluginLogger()
          .warn("A " + message.getClass().getSimpleName() + " message is too large to send");
    }
    return sent;
  }

  private boolean send(Connection c, Question<?> question) {
    question.sent = true;
    return send(c, question.message.apply(question.id));
  }

  @Override
  public boolean tell(Player player, Message message) {
    var c = known(player);
    if (c == null) return false;
    synchronized (c) {
      return standing(c) == Standing.LINKED && send(c, message);
    }
  }

  @Override
  public <R extends Message.Reply> CompletableFuture<Optional<R>> ask(
      Player player, Duration limit, Class<R> answer, LongFunction<? extends Message> question) {
    var asked = new Question<>(numbers.incrementAndGet(), answer, question);
    var c = known(player);
    boolean waiting = false;
    if (c != null) {
      synchronized (c) {
        var standing = standing(c);
        if (standing != Standing.ABSENT) {
          c.questions.put(asked.id, asked);
          waiting = standing == Standing.JOINING || send(c, asked);
        }
      }
    }
    Runnable silence =
        () -> {
          if (c != null) {
            synchronized (c) {
              c.questions.remove(asked.id);
            }
          }
          asked.silence();
        };
    if (!waiting) onPlayer(player, silence, silence);
    else if (!asked.result.isDone()) after(limit, player, silence);
    return asked.result;
  }

  /** Runs the task when the time is up, or as soon as the player is gone. */
  private void after(Duration limit, Player player, Runnable task) {
    long ticks = Math.max(1, (limit.toMillis() + 49) / 50);
    var timer = player.getScheduler().runDelayed(plugin, scheduled -> task.run(), task, ticks);
    if (timer == null) task.run();
  }

  @Override
  public <M extends Message> void on(Class<M> kind, BiConsumer<Player, M> handler) {
    handlers.put(kind, (player, message) -> handler.accept(player, kind.cast(message)));
  }

  @Override
  public Standing standing(UUID player) {
    var c = connections.get(player);
    return c == null ? Standing.ABSENT : standing(c);
  }

  private Standing standing(Connection c) {
    // Bukkit refuses messages and tasks of a plugin that is being disabled.
    if (!plugin.isEnabled()) return Standing.ABSENT;
    if (c.hello != null) return Standing.LINKED;
    boolean expected = linkedBefore && c.justJoined && c.contact == Contact.SILENT && enabled();
    return expected ? Standing.JOINING : Standing.ABSENT;
  }

  @Override
  public Optional<Message.Hello> greeting(UUID player) {
    var c = connections.get(player);
    return c == null ? Optional.empty() : Optional.ofNullable(c.hello);
  }
}

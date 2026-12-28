package dev.cyr1en.promptproxy;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * A player's place on one server, with the conversation their connection carries. A new one starts
 * at every server change and every reload.
 */
final class Seat {
  /** What the server made of the greeting. Later ones say more about the server. */
  enum Contact {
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

  /** What became of the last question asked over a connection. The best comes first. */
  enum Answer {
    CAME,
    NOT_ASKED,
    MISSING
  }

  private static final Message.State UNKNOWN = new Message.State(false, "", "", "<", ">");

  /** The proxy's player object. The same account on a new connection is another one. */
  final Object owner;

  final UUID player;
  final String name;
  final String server;

  /** The server they came from, or null. */
  final String from;

  final Consumer<byte[]> connection;

  /** When this seat was taken, on the proxy's clock. */
  final long since;

  final Link link;

  volatile Contact contact = Contact.SILENT;

  /** How the server describes its player. Checked before it gets here. */
  volatile Message.State look = UNKNOWN;

  /**
   * True while {@link #contact} and {@link #look} are from before a reload. The server's answer to
   * the new greeting is the first word on both.
   */
  volatile boolean carriedOver;

  /** Goes on after a reload, so that a prompt that is open there can still finish. */
  final TypedLines typed;

  /** Goes on after a reload too, because the server goes on with what it has to do. */
  final Leaving leaving;

  /** The accepted commands that wait for the server to say go, by the number of the request. */
  final Map<Long, CompletableFuture<Message.Go>> accepted = new ConcurrentHashMap<>();

  /** If a client stops reading, the proxy stops reading what its server says to it. */
  volatile Answer lastAnswer = Answer.NOT_ASKED;

  /** The number of the last question asked over this connection. Later ones are higher. */
  volatile long lastQuestion;

  /** Who passed the filter this player looked at last. */
  volatile Players.Matches matches;

  /** How many things this server started and that are not over yet. */
  final AtomicInteger open = new AtomicInteger();

  final AtomicInteger presetTransfers = new AtomicInteger();

  /** How often this server made others go through their players within the last second. */
  final AtomicInteger searches = new AtomicInteger();

  /** How many commands this server started elsewhere within the last second. */
  final AtomicInteger commands = new AtomicInteger();

  final AtomicInteger complaints = new AtomicInteger();

  /**
   * @param earlier the seat that this one replaces after a reload, or null
   */
  Seat(
      Object owner,
      UUID player,
      String name,
      String server,
      String from,
      Consumer<byte[]> connection,
      Link link,
      long since,
      Seat earlier) {
    this.owner = owner;
    this.player = player;
    this.name = name;
    this.server = server;
    this.from = from;
    this.connection = connection;
    this.link = link;
    this.since = since;
    this.typed = earlier == null ? new TypedLines() : earlier.typed;
    this.leaving = earlier == null ? new Leaving() : earlier.leaving;
  }

  /** Takes a linked server for linked until it answers, as it can read what follows a greeting. */
  void goOnFrom(Seat earlier) {
    if (!earlier.linked()) return;
    look = earlier.look;
    carriedOver = true;
    contact = Contact.LINKED;
  }

  boolean linked() {
    return contact == Contact.LINKED;
  }

  /** Returns false if the message is too large for the server. Then nothing was sent. */
  boolean send(Message message) {
    return link.send(message, this::write);
  }

  /** For a greeting. Everything else goes through {@link #send}. */
  void write(byte[] frame) {
    try {
      connection.accept(frame);
    } catch (RuntimeException e) {
      // Velocity throws when the connection has just closed. Whoever is told next must not suffer.
    }
  }
}

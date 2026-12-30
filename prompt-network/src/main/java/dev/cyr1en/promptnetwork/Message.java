package dev.cyr1en.promptnetwork;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Everything the proxy and a server say to each other.
 *
 * <p>Both sides write and read a message with the code here, so they cannot disagree about its
 * shape. A change to a shape needs a new {@link Link#VERSION}, except that {@link Refuse} and the
 * first two fields of a greeting stay as they are for good.
 */
public sealed interface Message {
  byte HELLO = 1;
  byte STATE = 2;
  // 3 is Link.NO_KEY, the only message without a signature.
  byte REFUSE = 4;
  byte LIST = 16;
  byte LIST_RESULT = 17;
  byte CONFIRM = 18;
  byte CHECK = 19;
  byte CHECK_RESULT = 20;
  byte CONFIRM_RESULT = 21;
  byte QUERY = 22;
  byte QUERY_RESULT = 23;
  byte RUN = 32;
  byte RUN_RESULT = 33;
  byte PROMPT = 34;
  byte GO = 35;
  byte ACTIONS = 36;
  byte ACTIONS_RESULT = 37;
  byte ACTIONS_HERE = 38;
  byte MAY_LEAVE = 39;
  byte FOLLOW = 48;
  byte RUN_HERE = 49;
  byte FOLLOW_RESULT = 50;
  byte RAN_HERE = 51;
  byte ASK = 64;
  byte ASK_TARGET = 65;
  byte ANSWER = 66;
  byte ASK_RESULT = 67;
  byte ASK_CANCEL = 68;
  byte SERVERS = 72;
  byte SERVERS_RESULT = 73;
  byte COMPLETE = 74;
  byte COMPLETE_RESULT = 75;
  byte PRESETS = 80;
  byte PRESETS_PART = 81;
  byte PRESETS_RESULT = 82;

  /** The hash of a {@code presets.json} that is empty, which means the network shares none. */
  String NO_PRESETS = presetsHash(new byte[0]);

  /** At most this many players or servers fit on one page. */
  int PAGE = 45;

  /**
   * What both sides call this content of the network's {@code presets.json}: its SHA-256 in hex.
   */
  static String presetsHash(byte[] file) {
    return sha256(file);
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  /** The number of the kind, which is the first byte of the message. */
  byte type();

  /** Writes the fields in the order {@link #read} takes them. */
  void write(DataOutputStream out) throws IOException;

  /** The proxy's answer to something a server asked, with the number the server gave it. */
  sealed interface Reply extends Message {
    long request();
  }

  // ---- Starting a conversation --------------------------------------------------------------

  /**
   * From the proxy, once a player is in game on a server. {@link Link} adds the version and the
   * session in front.
   *
   * @param server what the proxy calls this server
   * @param presets the SHA-256 of the shared {@code presets.json}, as 64 lower-case hex digits
   * @param menuCommands labels, in lower case, that the proxy runs even if the player did not type
   *     them
   */
  record Hello(String server, UUID player, String presets, List<String> menuCommands)
      implements Message {
    public Hello {
      menuCommands = List.copyOf(menuCommands);
    }

    @Override
    public byte type() {
      return HELLO;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeUTF(server);
      id(out, player);
      hash(out, presets);
      texts(out, menuCommands);
    }
  }

  /**
   * From the server: the link is on, and this is how its player looks. Sent again when any of it
   * changes.
   *
   * @param shown false while the player is vanished
   * @param skin the skin id for a player head, or empty
   * @param label the name as this server formats it, or empty
   * @param open how a prompt tag starts here
   * @param close how a prompt tag ends here
   */
  record State(boolean shown, String skin, String label, String open, String close)
      implements Message {
    @Override
    public byte type() {
      return STATE;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeBoolean(shown);
      out.writeUTF(skin);
      out.writeUTF(label);
      out.writeUTF(open);
      out.writeUTF(close);
    }
  }

  /** From the server, instead of a {@link State}: it cannot or may not link. */
  record Refuse(int version, Reason reason) implements Message {
    @Override
    public byte type() {
      return REFUSE;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeByte(version);
      out.writeByte(reason.ordinal() + 1);
    }

    /** Numbered from 1. An unknown one comes from another version, whatever else it means there. */
    public enum Reason {
      OTHER_VERSION,
      OTHER_ID,
      SWITCHED_OFF
    }
  }

  // ---- Players ------------------------------------------------------------------------------

  /**
   * From the server: one page of players for the player this connection belongs to.
   *
   * @param text what the player searched for, or empty
   * @param withoutViewer leave out the player who asks
   * @param fresh ask the servers again instead of using an answer from a moment ago
   * @param servers the server and group names a filter gave, or none for the whole network
   * @param who the rest of the filter, which each server checks for its own players, or empty
   */
  record ListPlayers(
      long request,
      String text,
      int offset,
      int limit,
      boolean withoutViewer,
      boolean fresh,
      List<String> servers,
      String who)
      implements Message {
    public ListPlayers {
      servers = List.copyOf(servers);
    }

    @Override
    public byte type() {
      return LIST;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeUTF(text);
      out.writeInt(offset);
      out.writeInt(limit);
      out.writeBoolean(withoutViewer);
      out.writeBoolean(fresh);
      texts(out, servers);
      out.writeUTF(who);
    }
  }

  /**
   * @param unknownServer the first name in the filter that is neither a server nor a group. Then
   *     the rest is empty. Null when there is a page.
   * @param total how many players match on all pages together
   * @param silent servers that did not say in time who of their players matches. Whoever they did
   *     not answer for is left out.
   */
  record ListResult(
      long request, String unknownServer, int total, List<String> silent, List<Row> rows)
      implements Reply {
    public ListResult {
      silent = List.copyOf(silent);
      rows = List.copyOf(rows);
    }

    public static ListResult unknown(long request, String server) {
      return new ListResult(request, server, 0, List.of(), List.of());
    }

    @Override
    public byte type() {
      return LIST_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeByte(unknownServer == null ? 0 : 1);
      if (unknownServer != null) {
        out.writeUTF(unknownServer);
        return;
      }
      out.writeInt(total);
      texts(out, silent);
      out.writeInt(rows.size());
      for (var row : rows) {
        id(out, row.id());
        out.writeUTF(row.name());
        out.writeUTF(row.server());
        out.writeUTF(row.skin());
        out.writeUTF(row.label());
      }
    }

    private static ListResult read(DataInputStream in) throws IOException {
      long request = in.readLong();
      if (in.readByte() != 0) return unknown(request, in.readUTF());
      int total = in.readInt();
      var silent = texts(in);
      var rows = new ArrayList<Row>();
      for (int n = count(in); n > 0; n--) {
        rows.add(new Row(id(in), in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF()));
      }
      return new ListResult(request, null, total, silent, rows);
    }

    /** One player. {@code skin} and {@code label} are as in {@link State}. */
    public record Row(UUID id, String name, String server, String skin, String label) {}
  }

  /** From the server: is this player, by name or UUID, still there and still a match? */
  record Confirm(long request, String target, List<String> servers, String who) implements Message {
    public Confirm {
      servers = List.copyOf(servers);
    }

    @Override
    public byte type() {
      return CONFIRM;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeUTF(target);
      texts(out, servers);
      out.writeUTF(who);
    }
  }

  /**
   * @param found the player, or null when the answer is no
   * @param silent whether nobody knows, because that player's server did not answer in time. Then
   *     there is no player either. Only said about someone the viewer may see.
   */
  record ConfirmResult(long request, Found found, boolean silent) implements Reply {
    private static final int NO = 0;
    private static final int YES = 1;
    private static final int SILENT = 2;

    public ConfirmResult(long request, Found found) {
      this(request, found, false);
    }

    public static ConfirmResult noAnswer(long request) {
      return new ConfirmResult(request, null, true);
    }

    @Override
    public byte type() {
      return CONFIRM_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeByte(silent ? SILENT : found == null ? NO : YES);
      if (found == null) return;
      id(out, found.id());
      out.writeUTF(found.name());
      out.writeUTF(found.server());
    }

    private static ConfirmResult read(DataInputStream in) throws IOException {
      long request = in.readLong();
      int answer = in.readByte();
      return switch (answer) {
        case NO -> new ConfirmResult(request, null);
        case YES -> new ConfirmResult(request, new Found(id(in), in.readUTF(), in.readUTF()));
        case SILENT -> noAnswer(request);
        default -> throw new IOException("unknown answer " + answer);
      };
    }

    public record Found(UUID id, String name, String server) {}
  }

  /** From the proxy: does this one of your players pass the filter for that viewer? */
  record Check(long question, UUID player, UUID viewer, String viewerName, String who)
      implements Message {
    @Override
    public byte type() {
      return CHECK;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(question);
      id(out, player);
      id(out, viewer);
      out.writeUTF(viewerName);
      out.writeUTF(who);
    }
  }

  record CheckResult(long question, boolean passes) implements Message {
    @Override
    public byte type() {
      return CHECK_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(question);
      out.writeBoolean(passes);
    }
  }

  /** From the proxy: which of your players pass this filter for that viewer? */
  record Query(long question, UUID viewer, String viewerName, String who) implements Message {
    @Override
    public byte type() {
      return QUERY;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(question);
      id(out, viewer);
      out.writeUTF(viewerName);
      out.writeUTF(who);
    }
  }

  /**
   * @param complete whether the server could ask everyone in time. Folia has a thread for each
   *     region, and one can hang while the others go on.
   */
  record QueryResult(long question, boolean complete, List<UUID> passing) implements Message {
    public QueryResult {
      passing = List.copyOf(passing);
    }

    @Override
    public byte type() {
      return QUERY_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(question);
      out.writeBoolean(complete);
      out.writeInt(passing.size());
      for (var id : passing) id(out, id);
    }

    private static QueryResult read(DataInputStream in) throws IOException {
      long question = in.readLong();
      boolean complete = in.readBoolean();
      var passing = new ArrayList<UUID>();
      for (int n = count(in); n > 0; n--) passing.add(id(in));
      return new QueryResult(question, complete, passing);
    }
  }

  // ---- Commands -----------------------------------------------------------------------------

  /**
   * One command of a shared preset that runs away from the server that prompted. The command itself
   * never travels: the side that runs it has its own copy of the file.
   *
   * @param path where the command is in the file, such as {@code post_commands/log_send} or {@code
   *     approval_gates/ask/on_deny}
   * @param hash the {@link #hashOf} of the command. A side whose copy says something else there
   *     does not run it, because one of the two files is older.
   * @param picked the player whose server runs it, or null when the proxy does
   * @param values one value for each gap in the command, in order
   */
  record Order(String path, String hash, UUID picked, List<String> values) {
    public Order {
      values = List.copyOf(values);
    }

    /**
     * What both sides call everything that matters about a command: its SHA-256 in hex. The rest of
     * the file may differ, so that a mistake in one preset does not stop the others.
     *
     * @param runOn where it runs, as it is written in the file
     * @param console whether it runs as the console there, or else as the player
     * @param guarded whether each answer has to be a single argument
     */
    public static String hashOf(
        String runOn, boolean console, boolean guarded, int delayTicks, String command) {
      var all = runOn + "\n" + console + "\n" + guarded + "\n" + delayTicks + "\n" + command;
      return sha256(all.getBytes(StandardCharsets.UTF_8));
    }
  }

  /** The orders that belong to one command. */
  record Orders(List<Order> list) {
    public static final Orders NONE = new Orders(List.of());

    /** The number of orders is one byte. */
    public static final int LIMIT = 255;

    public Orders {
      list = List.copyOf(list);
      if (list.size() > LIMIT) throw new IllegalArgumentException("too many orders");
    }

    public boolean isEmpty() {
      return list.isEmpty();
    }

    private void write(DataOutputStream out) throws IOException {
      out.writeByte(list.size());
      for (var order : list) {
        out.writeUTF(order.path());
        Message.hash(out, order.hash());
        out.writeBoolean(order.picked() != null);
        if (order.picked() != null) id(out, order.picked());
        texts(out, order.values());
      }
    }

    private static Orders read(DataInputStream in) throws IOException {
      var list = new ArrayList<Order>();
      for (int count = in.readUnsignedByte(); count > 0; count--) {
        list.add(new Order(in.readUTF(), hash(in), in.readBoolean() ? id(in) : null, texts(in)));
      }
      return new Orders(list);
    }
  }

  /**
   * From the server: would the proxy run this as the player? It is without a slash. The proxy keeps
   * a command it accepts until the server says {@link Go}.
   */
  record Run(long request, String line, Orders orders) implements Message {
    @Override
    public byte type() {
      return RUN;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeUTF(line);
      orders.write(out);
    }
  }

  /** What the proxy does with a command or with orders. Numbered from 0. */
  enum Outcome {
    /**
     * The proxy has no such command. The server may run it itself, unless it has said {@link Go}.
     * Then another plugin on the proxy has made the command into one that is not there, or left it
     * to the server.
     */
    NOT_MINE,
    /**
     * A command waits for the server to say {@link Go}. As the answer to that, it has run. Orders
     * run at once.
     */
    ACCEPTED,
    REFUSED,
    /**
     * The command has failed, another plugin on the proxy did not let it run, or the player may not
     * use it there. They have been told.
     */
    CANCELLED
  }

  /**
   * From the proxy: its answer to a {@link Run}, and then to the {@link Go}.
   *
   * @param reason why it is refused, for the console, or empty
   */
  record RunResult(long request, Outcome outcome, String reason) implements Reply {
    @Override
    public byte type() {
      return RUN_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeByte(outcome.ordinal());
      out.writeUTF(reason);
    }
  }

  /**
   * From the server: it still waits for a command the proxy has accepted, so the proxy may run it.
   * Without this it never runs. The proxy asks its other plugins about the command, runs it, and
   * then says how it went. If this comes too late, it refuses.
   *
   * @param run the number of the {@link Run}
   */
  record Go(long request, long run) implements Message {
    @Override
    public byte type() {
      return GO;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeLong(run);
    }
  }

  /**
   * From the server: it knows how the command went, and what belongs to it has run here as well.
   * The proxy keeps the player on this server until then. A server never reads what still waited
   * for it when a connection closed, and drops the commands of a player who has left.
   *
   * @param run the number of the {@link Run}
   */
  record MayLeave(long run) implements Message {
    @Override
    public byte type() {
      return MAY_LEAVE;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(run);
    }
  }

  /** From the proxy: the player typed this line, and it has a tag in it. */
  record Prompt(String line) implements Message {
    @Override
    public byte type() {
      return PROMPT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeUTF(line);
    }
  }

  /** From the server: orders whose command already ran here. */
  record Actions(long request, Orders orders) implements Message {
    @Override
    public byte type() {
      return ACTIONS;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      orders.write(out);
    }
  }

  record ActionsResult(long request, Outcome outcome, String reason) implements Reply {
    @Override
    public byte type() {
      return ACTIONS_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeByte(outcome.ordinal());
      out.writeUTF(reason);
    }
  }

  /**
   * From the proxy: run this one command of the shared presets here, now, as the console.
   *
   * @param path where it is in the file, as in the {@link Order}
   * @param hash of the command, as in the {@link Order}
   * @param startedBy the name of the player whose prompt it belongs to
   */
  record ActionsHere(String path, String hash, String startedBy, List<String> values)
      implements Message {
    public ActionsHere {
      values = List.copyOf(values);
    }

    @Override
    public byte type() {
      return ACTIONS_HERE;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeUTF(path);
      Message.hash(out, hash);
      out.writeUTF(startedBy);
      texts(out, values);
    }
  }

  // ---- Following ----------------------------------------------------------------------------

  /**
   * From the server: move the player to where the target is, then run the line there as them.
   *
   * @param sensitive the line contains an answer that must not be shown when the command has run
   */
  record Follow(long request, UUID target, String line, boolean sensitive, Orders orders)
      implements Message {
    @Override
    public byte type() {
      return FOLLOW;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      id(out, target);
      out.writeUTF(line);
      out.writeBoolean(sensitive);
      orders.write(out);
    }
  }

  /**
   * From the proxy: the player is where the target is, so run this. Sent once.
   *
   * @param number the proxy's own, for the {@link RanHere}
   * @param request the {@link Follow} that this answers, because the target came to the player's
   *     server. 0 if the player came to the target's
   * @param sensitive as in {@link Follow}
   */
  record RunHere(long number, long request, UUID target, String line, boolean sensitive)
      implements Message {
    @Override
    public byte type() {
      return RUN_HERE;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(number);
      out.writeLong(request);
      id(out, target);
      out.writeUTF(line);
      out.writeBoolean(sensitive);
    }
  }

  /** Only when the player stays, because after a move nobody is left here to be told. */
  record FollowResult(long request, Stayed why, String reason) implements Reply {
    @Override
    public byte type() {
      return FOLLOW_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeByte(why.ordinal() + 1);
      out.writeUTF(reason);
    }

    /** Numbered from 1. */
    public enum Stayed {
      GONE,
      REFUSED,
      CANNOT_JOIN
    }
  }

  /** From the server: whether the line of the {@link RunHere} with this number succeeded. */
  record RanHere(long number, boolean succeeded) implements Message {
    @Override
    public byte type() {
      return RAN_HERE;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(number);
      out.writeBoolean(succeeded);
    }
  }

  // ---- Approvals ----------------------------------------------------------------------------

  /** What became of a question. Numbered from 0. An {@link Answer} is one of the first three. */
  enum Decision {
    NO,
    YES,
    /** The target is answering something else, so they were not asked. */
    BUSY,
    NOT_THERE,
    TIMED_OUT
  }

  /**
   * From the server: ask this player, by name or UUID, wherever they are.
   *
   * @param text the finished question, shown as plain text
   * @param millis how long the target has to answer, or what is left of it
   * @param justLeft the target was asked on this server and has only just left it, so the proxy
   *     waits for them to arrive somewhere
   */
  record Ask(long request, String target, String text, int millis, boolean justLeft)
      implements Message {
    @Override
    public byte type() {
      return ASK;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeUTF(target);
      out.writeUTF(text);
      out.writeInt(millis);
      out.writeBoolean(justLeft);
    }
  }

  /**
   * From the proxy, over the target's connection. The same question again replaces the first.
   *
   * @param askerServer where the asker is, or empty if the target may not know about that server
   * @param millis how long the target has left to answer
   */
  record AskTarget(
      long question, UUID asker, String askerName, String askerServer, String text, int millis)
      implements Message {
    @Override
    public byte type() {
      return ASK_TARGET;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(question);
      id(out, asker);
      out.writeUTF(askerName);
      out.writeUTF(askerServer);
      out.writeUTF(text);
      out.writeInt(millis);
    }
  }

  /** From the target's server. */
  record Answer(long question, Decision decision) implements Message {
    public Answer {
      if (decision.ordinal() > Decision.BUSY.ordinal()) {
        throw new IllegalArgumentException("only the proxy decides " + decision);
      }
    }

    @Override
    public byte type() {
      return ANSWER;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(question);
      out.writeByte(decision.ordinal());
    }

    private static Answer read(DataInputStream in) throws IOException {
      long question = in.readLong();
      var decision = one(Decision.values(), in.readByte());
      if (decision.ordinal() > Decision.BUSY.ordinal()) throw new IOException("not an answer");
      return new Answer(question, decision);
    }
  }

  record AskResult(long request, Decision decision) implements Reply {
    @Override
    public byte type() {
      return ASK_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeByte(decision.ordinal());
      out.writeUTF("");
    }

    private static AskResult read(DataInputStream in) throws IOException {
      var result = new AskResult(in.readLong(), one(Decision.values(), in.readByte()));
      in.readUTF(); // always empty
      return result;
    }
  }

  /**
   * From the asking server with the number of its request, or from the proxy with the number of its
   * question: nobody waits for the answer any more.
   */
  record AskCancel(long number) implements Message {
    @Override
    public byte type() {
      return ASK_CANCEL;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(number);
    }
  }

  // ---- Servers, completions and presets -----------------------------------------------------

  /** From the server: one page of the servers this player may know about. */
  record ListServers(long request, int offset, int limit) implements Message {
    @Override
    public byte type() {
      return SERVERS;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeInt(offset);
      out.writeInt(limit);
    }
  }

  record ServersResult(long request, int total, List<Row> rows) implements Reply {
    public ServersResult {
      rows = List.copyOf(rows);
    }

    @Override
    public byte type() {
      return SERVERS_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeInt(total);
      out.writeInt(rows.size());
      for (var row : rows) {
        out.writeUTF(row.name());
        out.writeUTF(row.title());
        out.writeUTF(row.icon());
        out.writeBoolean(row.up());
        out.writeInt(row.players());
      }
    }

    private static ServersResult read(DataInputStream in) throws IOException {
      long request = in.readLong();
      int total = in.readInt();
      var rows = new ArrayList<Row>();
      for (int n = count(in); n > 0; n--) {
        rows.add(new Row(in.readUTF(), in.readUTF(), in.readUTF(), in.readBoolean(), in.readInt()));
      }
      return new ServersResult(request, total, rows);
    }

    /**
     * @param title the name to show, formatted
     * @param icon a material, or empty for the default
     * @param players how many of its players this viewer may see
     */
    public record Row(String name, String title, String icon, boolean up, int players) {}
  }

  /** From the server: what could come next in this line, without a slash. */
  record Complete(long request, String line) implements Message {
    @Override
    public byte type() {
      return COMPLETE;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      out.writeUTF(line);
    }
  }

  record CompleteResult(long request, List<String> suggestions) implements Reply {
    /** At most this many are sent. */
    public static final int LIMIT = 100;

    public CompleteResult {
      suggestions = List.copyOf(suggestions);
    }

    @Override
    public byte type() {
      return COMPLETE_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeLong(request);
      texts(out, suggestions);
    }
  }

  /** From the server: send the shared {@code presets.json}. */
  record Presets() implements Message {
    @Override
    public byte type() {
      return PRESETS;
    }

    @Override
    public void write(DataOutputStream out) {}
  }

  /** One of {@code parts} pieces of the file, counted from 0. */
  record PresetsPart(int part, int parts, byte[] bytes) implements Message {
    /** Small enough to stay below {@link Link#TO_SERVER} with everything around it. */
    public static final int SIZE = 30_000;

    @Override
    public byte type() {
      return PRESETS_PART;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      out.writeInt(part);
      out.writeInt(parts);
      out.write(bytes);
    }
  }

  /**
   * From the server, once it uses the shared presets or knows why it does not.
   *
   * @param presets which ones, as in {@link Hello}. After a reload, the proxy may have newer ones
   *     by the time it hears this.
   * @param problem empty when it uses them
   */
  record PresetsResult(String presets, String problem) implements Message {
    @Override
    public byte type() {
      return PRESETS_RESULT;
    }

    @Override
    public void write(DataOutputStream out) throws IOException {
      hash(out, presets);
      out.writeUTF(problem);
    }
  }

  // ---- Reading ------------------------------------------------------------------------------

  /**
   * Reads the body of a message.
   *
   * @throws IOException if it is not a message of this kind, or there is no such kind
   */
  static Message read(byte type, DataInputStream in) throws IOException {
    // Arguments are evaluated from left to right, which is the order they are written in.
    Message message =
        switch (type) {
          case HELLO -> new Hello(in.readUTF(), id(in), hash(in), texts(in));
          case STATE ->
              new State(in.readBoolean(), in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF());
          case REFUSE -> {
            int version = in.readByte();
            int reason = in.readByte() - 1;
            var known = Refuse.Reason.values();
            boolean mine = reason >= 0 && reason < known.length;
            yield new Refuse(version, mine ? known[reason] : Refuse.Reason.OTHER_VERSION);
          }
          case LIST ->
              new ListPlayers(
                  in.readLong(),
                  in.readUTF(),
                  in.readInt(),
                  in.readInt(),
                  in.readBoolean(),
                  in.readBoolean(),
                  texts(in),
                  in.readUTF());
          case LIST_RESULT -> ListResult.read(in);
          case CONFIRM -> new Confirm(in.readLong(), in.readUTF(), texts(in), in.readUTF());
          case CONFIRM_RESULT -> ConfirmResult.read(in);
          case CHECK -> new Check(in.readLong(), id(in), id(in), in.readUTF(), in.readUTF());
          case CHECK_RESULT -> new CheckResult(in.readLong(), in.readBoolean());
          case QUERY -> new Query(in.readLong(), id(in), in.readUTF(), in.readUTF());
          case QUERY_RESULT -> QueryResult.read(in);
          case RUN -> new Run(in.readLong(), in.readUTF(), Orders.read(in));
          case RUN_RESULT ->
              new RunResult(in.readLong(), one(Outcome.values(), in.readByte()), in.readUTF());
          case PROMPT -> new Prompt(in.readUTF());
          case GO -> new Go(in.readLong(), in.readLong());
          case MAY_LEAVE -> new MayLeave(in.readLong());
          case ACTIONS -> new Actions(in.readLong(), Orders.read(in));
          case ACTIONS_RESULT ->
              new ActionsResult(in.readLong(), one(Outcome.values(), in.readByte()), in.readUTF());
          case ACTIONS_HERE -> new ActionsHere(in.readUTF(), hash(in), in.readUTF(), texts(in));
          case FOLLOW ->
              new Follow(in.readLong(), id(in), in.readUTF(), in.readBoolean(), Orders.read(in));
          case RUN_HERE ->
              new RunHere(in.readLong(), in.readLong(), id(in), in.readUTF(), in.readBoolean());
          case FOLLOW_RESULT ->
              new FollowResult(
                  in.readLong(),
                  one(FollowResult.Stayed.values(), in.readByte() - 1),
                  in.readUTF());
          case RAN_HERE -> new RanHere(in.readLong(), in.readBoolean());
          case ASK ->
              new Ask(in.readLong(), in.readUTF(), in.readUTF(), in.readInt(), in.readBoolean());
          case ASK_TARGET ->
              new AskTarget(
                  in.readLong(), id(in), in.readUTF(), in.readUTF(), in.readUTF(), in.readInt());
          case ANSWER -> Answer.read(in);
          case ASK_RESULT -> AskResult.read(in);
          case ASK_CANCEL -> new AskCancel(in.readLong());
          case SERVERS -> new ListServers(in.readLong(), in.readInt(), in.readInt());
          case SERVERS_RESULT -> ServersResult.read(in);
          case COMPLETE -> new Complete(in.readLong(), in.readUTF());
          case COMPLETE_RESULT -> new CompleteResult(in.readLong(), texts(in));
          case PRESETS -> new Presets();
          case PRESETS_PART -> new PresetsPart(in.readInt(), in.readInt(), in.readAllBytes());
          case PRESETS_RESULT -> new PresetsResult(hash(in), in.readUTF());
          default -> throw new IOException("unknown message " + type);
        };
    if (in.read() >= 0) throw new IOException("message " + type + " is longer than it should be");
    return message;
  }

  private static void id(DataOutputStream out, UUID id) throws IOException {
    out.writeLong(id.getMostSignificantBits());
    out.writeLong(id.getLeastSignificantBits());
  }

  private static UUID id(DataInputStream in) throws IOException {
    return new UUID(in.readLong(), in.readLong());
  }

  private static void hash(DataOutputStream out, String hash) throws IOException {
    out.write(HexFormat.of().parseHex(hash));
  }

  private static String hash(DataInputStream in) throws IOException {
    var bytes = new byte[32];
    in.readFully(bytes);
    return HexFormat.of().formatHex(bytes);
  }

  private static void texts(DataOutputStream out, Collection<String> texts) throws IOException {
    if (texts.size() > 0xFFFF) throw new IllegalArgumentException("too many texts");
    out.writeShort(texts.size());
    for (var text : texts) out.writeUTF(text);
  }

  private static List<String> texts(DataInputStream in) throws IOException {
    var texts = new ArrayList<String>();
    for (int n = in.readUnsignedShort(); n > 0; n--) texts.add(in.readUTF());
    return texts;
  }

  private static int count(DataInputStream in) throws IOException {
    int count = in.readInt();
    if (count < 0) throw new IOException("negative count");
    return count;
  }

  private static <E> E one(E[] values, int code) throws IOException {
    if (code < 0 || code >= values.length) throw new IOException("unknown code " + code);
    return values[code];
  }
}

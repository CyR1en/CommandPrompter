package dev.cyr1en.promptnetwork;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MessageTest {
  private static final UUID ANN = UUID.fromString("0b9bd2ae-3b27-4f4a-8a1a-5d2f0a6c1b11");
  private static final UUID BOB = UUID.fromString("6f0f7f43-8ad0-4a39-9e3b-0a1f7f1c2d22");
  private static final String HASH = "ab".repeat(32);
  private static final Message.Orders ORDERS =
      new Message.Orders(
          List.of(
              new Message.Order("post_commands/log", HASH, null, List.of("Bob", "")),
              new Message.Order("approval_gates/ask/on_deny", HASH, BOB, List.of())));

  /** At least one of every kind, and both shapes of the kinds that have two. */
  static final List<Message> SAMPLES =
      List.of(
          new Message.Hello("survival", ANN, HASH, List.of("server", "send")),
          new Message.State(true, "skin", "<gold>Ann", "<", ">"),
          new Message.Refuse(7, Message.Refuse.Reason.SWITCHED_OFF),
          new Message.ListPlayers(1, "bo", 90, 45, true, false, List.of("a", "b"), "lpgvip;"),
          new Message.ListResult(
              2,
              null,
              9,
              List.of("creative"),
              List.of(new Message.ListResult.Row(BOB, "Bob", "survival", "skin", "Bob é 日"))),
          Message.ListResult.unknown(3, "nowhere"),
          new Message.Confirm(4, "Bob", List.of("survival"), "tt"),
          new Message.ConfirmResult(5, new Message.ConfirmResult.Found(BOB, "Bob", "survival")),
          new Message.ConfirmResult(6, null),
          Message.ConfirmResult.noAnswer(6),
          new Message.Check(7, BOB, ANN, "Ann", "lpgvip;"),
          new Message.CheckResult(8, true),
          new Message.Query(9, ANN, "Ann", "tn"),
          new Message.QueryResult(10, true, List.of(ANN, BOB)),
          new Message.QueryResult(11, false, List.of()),
          new Message.Run(11, "server survival", ORDERS),
          new Message.Run(12, "server survival", Message.Orders.NONE),
          new Message.RunResult(13, Message.Outcome.REFUSED, "why"),
          new Message.RunResult(14, Message.Outcome.CANCELLED, ""),
          new Message.Go(14, 13),
          new Message.MayLeave(13),
          new Message.Prompt("server <srv:Where?>"),
          new Message.Actions(14, ORDERS),
          new Message.ActionsResult(15, Message.Outcome.ACCEPTED, ""),
          new Message.ActionsHere("post_commands/log", HASH, "Ann", List.of("x y", "é")),
          new Message.Follow(16, BOB, "tpa Bob", true, ORDERS),
          new Message.RunHere(16, 7, BOB, "tpa Bob", true),
          new Message.FollowResult(17, Message.FollowResult.Stayed.CANNOT_JOIN, ""),
          new Message.RanHere(16, false),
          new Message.Ask(18, "Bob", "Trade with Ann?", 30_000, true),
          new Message.AskTarget(19, ANN, "Ann", "", "Trade with Ann?", 12_345),
          new Message.Answer(20, Message.Decision.BUSY),
          new Message.AskResult(21, Message.Decision.TIMED_OUT),
          new Message.AskCancel(22),
          new Message.ListServers(23, 0, 45),
          new Message.ServersResult(
              24,
              1,
              List.of(new Message.ServersResult.Row("survival", "<green>S", "STONE", true, 3))),
          new Message.Complete(25, "msg B"),
          new Message.CompleteResult(26, List.of("Bob", "Bill")),
          new Message.Presets(),
          new Message.PresetsResult(HASH, "Syntax.Template differs"));

  /** Not one of the samples, because an array has no equals of its own. */
  private static final Message.PresetsPart PART =
      new Message.PresetsPart(1, 3, new byte[] {1, 2, 3});

  private static byte[] body(Message message) throws IOException {
    var bytes = new ByteArrayOutputStream();
    message.write(new DataOutputStream(bytes));
    return bytes.toByteArray();
  }

  private static Message read(byte type, byte[] body) throws IOException {
    return Message.read(type, new DataInputStream(new ByteArrayInputStream(body)));
  }

  @Test
  void everyKindIsReadAsItWasWritten() throws IOException {
    for (var message : SAMPLES) assertEquals(message, read(message.type(), body(message)));

    var again = (Message.PresetsPart) read(PART.type(), body(PART));
    assertEquals(PART.part(), again.part());
    assertEquals(PART.parts(), again.parts());
    assertArrayEquals(PART.bytes(), again.bytes());
  }

  /** Two builds with the same version would misread each other. */
  @Test
  void aNewShapeNeedsANewVersion() throws Exception {
    var all = new ArrayList<>(SAMPLES);
    all.add(PART);
    var shapes = MessageDigest.getInstance("SHA-256");
    for (var message : all) {
      shapes.update(message.type());
      shapes.update(body(message));
    }
    assertEquals(
        "2 with f6a124c7617e2074",
        Link.VERSION + " with " + HexFormat.of().formatHex(shapes.digest(), 0, 8),
        "Has a message changed its shape? Then raise Link.VERSION, also in scripts/proxy_smoke.py."
            + " Put the new hash here in any case.");
  }

  @Test
  void theSamplesCoverEveryKindAndEveryNumber() {
    var kinds = new HashSet<Class<?>>(Set.of(Message.PresetsPart.class));
    var numbers = new HashSet<Byte>();
    for (var message : SAMPLES) {
      kinds.add(message.getClass());
      numbers.add(message.type());
    }
    assertEquals(kinds(Message.class), kinds);
    assertEquals(kinds.size(), numbers.size() + 1, "two kinds share a number");
  }

  private static Set<Class<?>> kinds(Class<?> sealed) {
    var found = new HashSet<Class<?>>();
    for (var kind : sealed.getPermittedSubclasses()) {
      if (kind.isInterface()) found.addAll(kinds(kind));
      else found.add(kind);
    }
    return found;
  }

  @Test
  void aBodyThatIsCutShortOrTooLongIsNotAMessage() throws IOException {
    for (var message : SAMPLES) {
      var body = body(message);
      for (int length = 0; length < body.length; length++) {
        var cut = Arrays.copyOf(body, length);
        assertThrows(EOFException.class, () -> read(message.type(), cut), message::toString);
      }
      var longer = Arrays.copyOf(body, body.length + 1);
      assertThrows(IOException.class, () -> read(message.type(), longer), message::toString);
    }
  }

  @Test
  void anUnknownKindOrCodeIsNotAMessage() {
    assertThrows(IOException.class, () -> read((byte) 99, new byte[0]));
    assertThrows(IOException.class, () -> read(Message.CONFIRM_RESULT, longAnd(3)));
    assertThrows(IOException.class, () -> read(Message.ANSWER, longAnd(3)));
    assertThrows(IOException.class, () -> read(Message.ANSWER, longAnd(-1)));
    assertThrows(IOException.class, () -> read(Message.RUN_RESULT, longAnd(4, 0, 0)));
    assertThrows(IOException.class, () -> read(Message.FOLLOW_RESULT, longAnd(0, 0, 0)));
    assertThrows(IOException.class, () -> read(Message.QUERY_RESULT, longAnd(-1, -1, -1, -1)));
  }

  private static byte[] longAnd(int... rest) {
    var bytes = new byte[Long.BYTES + rest.length];
    for (int i = 0; i < rest.length; i++) bytes[Long.BYTES + i] = (byte) rest[i];
    return bytes;
  }

  @Test
  void anUnknownRefusalCountsAsAnotherVersion() throws IOException {
    assertEquals(
        new Message.Refuse(9, Message.Refuse.Reason.OTHER_VERSION),
        read(Message.REFUSE, new byte[] {9, 42}));
  }

  @Test
  void aCommandIsAnotherOneAsSoonAsAnythingAboutItChanges() {
    var hashes =
        List.of(
            Message.Order.hashOf("proxy", true, true, 0, "say {0}"),
            Message.Order.hashOf("{0.server}", true, true, 0, "say {0}"),
            Message.Order.hashOf("proxy", false, true, 0, "say {0}"),
            Message.Order.hashOf("proxy", true, false, 0, "say {0}"),
            Message.Order.hashOf("proxy", true, true, 1, "say {0}"),
            Message.Order.hashOf("proxy", true, true, 0, "say {1}"));
    assertEquals(hashes.size(), new HashSet<>(hashes).size());
    assertEquals(hashes.get(0), Message.Order.hashOf("proxy", true, true, 0, "say {0}"));
  }

  @Test
  void aFullPageOfTheLongestRowsFitsInOneMessage() {
    var rows = new ArrayList<Message.ListResult.Row>();
    for (int i = 0; i < Message.PAGE; i++) {
      rows.add(
          new Message.ListResult.Row(
              UUID.randomUUID(), "N".repeat(16), "s".repeat(32), "f".repeat(64), "日".repeat(150)));
    }
    var sent = new ArrayList<byte[]>();
    var link = Link.fromProxy(Link.key("secret"));
    assertTrue(link.send(new Message.ListResult(1, null, 500, List.of(), rows), sent::add));
    assertTrue(sent.get(0).length <= Link.TO_SERVER);
  }
}

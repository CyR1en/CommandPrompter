package dev.cyr1en.promptnetwork;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LinkTest {
  private static final byte[] KEY = Link.key("secret");
  private static final UUID BOB = UUID.randomUUID();
  private static final Message.Hello HELLO =
      new Message.Hello("survival", UUID.randomUUID(), Message.NO_PRESETS, List.of("server"));

  private Link proxy;
  private Link server;
  private byte[] greeting;

  @BeforeEach
  void greet() throws IOException {
    proxy = Link.fromProxy(KEY);
    greeting = proxy.hello(HELLO);
    server = readable(Link.greeted(KEY, greeting, null)).link();
  }

  private static Link.Greeting.Readable readable(Link.Greeting greeting) {
    return assertInstanceOf(Link.Greeting.Readable.class, greeting);
  }

  private static byte[] frame(Link from, Message message) {
    var sent = new ArrayList<byte[]>();
    assertTrue(from.send(message, sent::add));
    return sent.get(0);
  }

  @Test
  void bothSidesUnderstandEachOther() throws IOException {
    assertTrue(Link.isGreeting(greeting));
    assertEquals(HELLO, readable(Link.greeted(KEY, greeting, null)).hello());
    for (var message : MessageTest.SAMPLES) {
      assertEquals(message, server.open(frame(proxy, message)));
      assertEquals(message, proxy.open(frame(server, message)));
    }
  }

  @Test
  void aRepeatedFrameIsDropped() throws IOException {
    var first = frame(proxy, new Message.RunHere(1, 0, BOB, "one", false));
    var second = frame(proxy, new Message.RunHere(1, 0, BOB, "two", false));
    assertEquals(new Message.RunHere(1, 0, BOB, "two", false), server.open(second));
    assertNull(server.open(second));
    assertNull(server.open(first), "an older one has been overtaken");
  }

  @Test
  void aFrameThatComesBackToItsSenderIsDropped() throws IOException {
    assertNull(proxy.open(frame(proxy, new Message.AskCancel(1))));
    assertNull(server.open(frame(server, new Message.AskCancel(1))));
    assertNull(proxy.open(greeting));
  }

  @Test
  void aFrameFromAnotherConversationIsDropped() throws IOException {
    var other = Link.fromProxy(KEY);
    var there = readable(Link.greeted(KEY, other.hello(HELLO), null)).link();
    assertNull(server.open(frame(other, new Message.RunHere(1, 0, BOB, "stop", false))));
    assertNull(proxy.open(frame(there, new Message.Presets())));
  }

  @Test
  void aFrameWithAnyByteChangedIsDropped() throws IOException {
    var frame = frame(proxy, new Message.RunHere(1, 0, BOB, "tpa Bob", false));
    for (int i = 0; i < frame.length; i++) {
      var changed = frame.clone();
      changed[i] ^= 1;
      assertNull(server.open(changed), "byte " + i);
    }
    for (int length = 0; length < frame.length; length++) {
      assertNull(server.open(Arrays.copyOf(frame, length)));
    }
    assertEquals(
        new Message.RunHere(1, 0, BOB, "tpa Bob", false),
        server.open(frame),
        "the real one still counts");
  }

  @Test
  void aGreetingWithAnyByteChangedIsUnreadable() {
    for (int i = 0; i < greeting.length; i++) {
      var changed = greeting.clone();
      changed[i] ^= 1;
      assertInstanceOf(Link.Greeting.Unreadable.class, Link.greeted(KEY, changed, null));
    }
    for (int length = 0; length < greeting.length; length++) {
      var cut = Arrays.copyOf(greeting, length);
      assertInstanceOf(Link.Greeting.Unreadable.class, Link.greeted(KEY, cut, null));
    }
  }

  @Test
  void anotherKeyMakesTheGreetingUnreadable() {
    var unreadable = Link.greeted(Link.key("other"), greeting, null);
    assertInstanceOf(Link.Greeting.Unreadable.class, unreadable);
    assertTrue(Link.isNoKey(Link.noKey()));
    assertFalse(Link.isNoKey(greeting));
  }

  @Test
  void anotherVersionCanStillBeRefused() throws Exception {
    // What a later version sends: the first two fields as today, the rest in a new shape.
    var body = ByteBuffer.allocate(1 + Long.BYTES + 1 + 16 + 3);
    body.put(Message.HELLO).putLong(0).put((byte) 9).put(new byte[16]).put(new byte[] {1, 2, 3});
    var mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
    mac.update((byte) 'P');
    mac.update(new byte[16]);
    var signature = Arrays.copyOf(mac.doFinal(body.array()), 16);
    var frame = ByteBuffer.allocate(body.capacity() + 16).put(body.array()).put(signature).array();

    var other = assertInstanceOf(Link.Greeting.OtherVersion.class, Link.greeted(KEY, frame, null));
    assertEquals(9, other.version());
    var refusal = new Message.Refuse(Link.VERSION, Message.Refuse.Reason.OTHER_VERSION);
    var sent = frame(other.link(), refusal);
    assertEquals(Message.REFUSE, sent[0]);
    assertEquals(Link.VERSION, sent[1 + Long.BYTES]);
  }

  @Test
  void answeringTheSameGreetingAgainGoesOnCounting() throws IOException {
    var before = frame(server, new Message.Presets());
    assertEquals(new Message.Presets(), proxy.open(before));
    var heard = frame(proxy, new Message.RunHere(1, 0, BOB, "once", false));
    assertEquals(new Message.RunHere(1, 0, BOB, "once", false), server.open(heard));

    var again = readable(Link.greeted(KEY, greeting, server)).link();
    assertNull(again.open(heard), "the numbers it has seen still count");
    assertEquals(new Message.Presets(), proxy.open(frame(again, new Message.Presets())));

    // A new greeting starts from the beginning.
    var next = Link.fromProxy(KEY);
    var fresh = readable(Link.greeted(KEY, next.hello(HELLO), again)).link();
    assertEquals(new Message.Presets(), next.open(frame(fresh, new Message.Presets())));
  }

  @Test
  void whatIsTooLargeIsNotSentAndTakesNoNumber() throws IOException {
    var sent = new ArrayList<byte[]>();
    assertFalse(
        proxy.send(new Message.RunHere(1, 0, BOB, "x".repeat(Link.TO_SERVER), false), sent::add));
    assertFalse(proxy.send(new Message.RunHere(1, 0, BOB, "日".repeat(30_000), false), sent::add));
    assertTrue(server.send(new Message.QueryResult(1, true, ids(2_100)), sent::add), "over 32,767");
    assertFalse(server.send(new Message.QueryResult(1, true, ids(65_600)), sent::add));
    assertEquals(1, sent.size());

    var frame = frame(proxy, new Message.RunHere(1, 0, BOB, "fits", false));
    assertArrayEquals(ByteBuffer.allocate(8).putLong(1).array(), Arrays.copyOfRange(frame, 1, 9));
    assertEquals(new Message.RunHere(1, 0, BOB, "fits", false), server.open(frame));
  }

  private static List<UUID> ids(int count) {
    return java.util.stream.Stream.generate(UUID::randomUUID).limit(count).toList();
  }

  @Test
  void aSignedMessageThatMakesNoSenseIsReported() throws Exception {
    var good = frame(proxy, new Message.RanHere(1, true));
    // The right key and session, but a kind that does not exist.
    var bad = Arrays.copyOf(good, good.length);
    bad[0] = 99;
    var mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
    mac.update((byte) 'P');
    mac.update(Arrays.copyOfRange(greeting, 10, 26));
    mac.update(bad, 0, bad.length - 16);
    System.arraycopy(mac.doFinal(), 0, bad, bad.length - 16, 16);
    assertThrows(IOException.class, () -> server.open(bad));
  }

  @Test
  void theKeyIsTheDocumentedOne() throws Exception {
    var mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec("secret".getBytes("UTF-8"), "HmacSHA256"));
    assertArrayEquals(mac.doFinal("commandprompter:net".getBytes("UTF-8")), Link.key("secret"));
  }
}

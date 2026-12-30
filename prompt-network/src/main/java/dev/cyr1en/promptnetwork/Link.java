package dev.cyr1en.promptnetwork;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UTFDataFormatException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.function.Consumer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * One side of a signed conversation between the proxy and one server, carried by one player's
 * connection.
 *
 * <p>A frame is {@code type | number | body | signature}. The signature covers who sent it, the
 * session the proxy chose, the number and the body, so a frame cannot be forged, sent back, sent
 * twice or moved to another player's connection.
 */
public final class Link {
  public static final String CHANNEL = "commandprompter:net";

  /** Changes whenever a message changes shape. The link stays off unless both sides agree. */
  public static final byte VERSION = 2;

  /** A server disconnects the player if one message from the proxy is larger than this. */
  public static final int TO_SERVER = 32_767;

  /** Paper refuses to send more than this. */
  public static final int TO_PROXY = 1_048_576;

  /** The one unsigned message: "you greeted me, but I cannot check your signature". */
  private static final byte NO_KEY = 3;

  private static final int SESSION = 16;
  private static final int SIGNATURE = 16;
  private static final int HEAD = 1 + Long.BYTES;
  private static final byte[] NO_SESSION = new byte[SESSION];
  private static final SecureRandom RANDOM = new SecureRandom();

  private enum Side {
    PROXY('P', TO_SERVER),
    SERVER('B', TO_PROXY);

    final byte mark;
    final int limit;

    Side(char mark, int limit) {
      this.mark = (byte) mark;
      this.limit = limit;
    }

    Side other() {
      return this == PROXY ? SERVER : PROXY;
    }
  }

  private final Side side;
  private final byte[] key;
  private final byte[] session;
  private long sent;
  private long received;

  private Link(Side side, byte[] key, byte[] session) {
    this.side = side;
    this.key = key.clone();
    this.session = session;
  }

  /** Turns the text both sides share (a forwarding secret or network.key) into the link's key. */
  public static byte[] key(String shared) {
    return hmac(shared.getBytes(StandardCharsets.UTF_8), CHANNEL.getBytes(StandardCharsets.UTF_8));
  }

  // ---- The proxy's side ---------------------------------------------------------------------

  /** Starts a conversation. The first frame to send is {@link #hello}. */
  public static Link fromProxy(byte[] key) {
    var session = new byte[SESSION];
    RANDOM.nextBytes(session);
    return new Link(Side.PROXY, key, session);
  }

  /** The greeting. Its first two fields never change, so any two versions can refuse politely. */
  public byte[] hello(Message.Hello hello) throws IOException {
    return seal(
        Message.HELLO,
        NO_SESSION,
        0,
        out -> {
          out.writeByte(VERSION);
          out.write(session);
          hello.write(out);
        });
  }

  /** Whether a server says that it could not check the greeting. */
  public static boolean isNoKey(byte[] frame) {
    return frame.length == 1 && frame[0] == NO_KEY;
  }

  // ---- The server's side --------------------------------------------------------------------

  /** What a server makes of a greeting. */
  public sealed interface Greeting {
    /** Signed with another key, or not a greeting. The answer is {@link Link#noKey()}. */
    record Unreadable() implements Greeting {}

    /** The proxy part is another version. The link can carry a {@link Message.Refuse} only. */
    record OtherVersion(Link link, int version) implements Greeting {}

    record Readable(Link link, Message.Hello hello) implements Greeting {}
  }

  public static boolean isGreeting(byte[] frame) {
    return frame.length > 0 && frame[0] == Message.HELLO;
  }

  /**
   * Takes up the conversation a greeting starts.
   *
   * @param earlier the link this server already made from the same greeting, or null. Its numbers
   *     go on, because the proxy ignores a number it has seen.
   */
  public static Greeting greeted(byte[] key, byte[] frame, Link earlier) {
    int body = HEAD + 1 + SESSION;
    if (!isGreeting(frame) || frame.length < body + SIGNATURE) return new Greeting.Unreadable();
    if (number(frame) != 0 || !signed(key, Side.PROXY, NO_SESSION, frame)) {
      return new Greeting.Unreadable();
    }
    var link = new Link(Side.SERVER, key, Arrays.copyOfRange(frame, HEAD + 1, body));
    if (earlier != null && Arrays.equals(earlier.session, link.session)) {
      synchronized (earlier) {
        link.sent = earlier.sent;
        link.received = earlier.received;
      }
    }
    int version = frame[HEAD];
    if (version != VERSION) return new Greeting.OtherVersion(link, version);
    try {
      var hello = (Message.Hello) Message.read(Message.HELLO, body(frame, body));
      return new Greeting.Readable(link, hello);
    } catch (IOException e) {
      return new Greeting.Unreadable();
    }
  }

  /** The answer to an unreadable greeting. */
  public static byte[] noKey() {
    return new byte[] {NO_KEY};
  }

  // ---- Both sides ---------------------------------------------------------------------------

  /**
   * Numbers, signs and sends a message in one step, or two threads could send theirs out of order.
   *
   * @return false if it is too large for the other side. Then nothing was sent.
   */
  public synchronized boolean send(Message message, Consumer<byte[]> connection) {
    byte[] frame;
    try {
      frame = seal(message.type(), session, sent + 1, message::write);
    } catch (UTFDataFormatException e) {
      return false; // one text alone is over 65,535 bytes
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    if (frame.length > side.limit) return false;
    sent++;
    connection.accept(frame);
    return true;
  }

  /**
   * Opens a frame from the other side.
   *
   * @return the message, or null when it was not written for this conversation, or was read before
   * @throws IOException if it is signed as it should be but makes no sense
   */
  public synchronized Message open(byte[] frame) throws IOException {
    if (frame.length < HEAD + SIGNATURE || !signed(key, side.other(), session, frame)) return null;
    long number = number(frame);
    if (number <= received) return null;
    received = number;
    return Message.read(frame[0], body(frame, HEAD));
  }

  @FunctionalInterface
  private interface Body {
    void write(DataOutputStream out) throws IOException;
  }

  private byte[] seal(byte type, byte[] scope, long number, Body body) throws IOException {
    var bytes = new ByteArrayOutputStream();
    var out = new DataOutputStream(bytes);
    out.writeByte(type);
    out.writeLong(number);
    body.write(out);
    out.write(signature(key, side, scope, bytes.toByteArray(), bytes.size()));
    return bytes.toByteArray();
  }

  private static long number(byte[] frame) {
    return ByteBuffer.wrap(frame, 1, Long.BYTES).getLong();
  }

  private static DataInputStream body(byte[] frame, int from) {
    return new DataInputStream(
        new ByteArrayInputStream(frame, from, frame.length - SIGNATURE - from));
  }

  private static boolean signed(byte[] key, Side from, byte[] scope, byte[] frame) {
    int end = frame.length - SIGNATURE;
    return MessageDigest.isEqual(
        signature(key, from, scope, frame, end), Arrays.copyOfRange(frame, end, frame.length));
  }

  private static byte[] signature(byte[] key, Side from, byte[] scope, byte[] data, int length) {
    var signed = ByteBuffer.allocate(1 + SESSION + length);
    signed.put(from.mark).put(scope).put(data, 0, length);
    return Arrays.copyOf(hmac(key, signed.array()), SIGNATURE);
  }

  private static byte[] hmac(byte[] key, byte[] data) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(data);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}

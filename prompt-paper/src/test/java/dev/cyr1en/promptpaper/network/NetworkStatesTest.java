package dev.cyr1en.promptpaper.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.Network.Standing;
import dev.cyr1en.promptpaper.network.ProxyLink.Contact;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** Both real halves together: what each says about the other, and what they refuse. */
class NetworkStatesTest extends MockBukkitTest {
  @TempDir Path folder;
  private TestProxy proxy;

  @BeforeEach
  void startProxy() throws Exception {
    proxy = new TestProxy(plugin, folder);
  }

  private void assertState(Contact here, String there) {
    assertEquals(here, proxy.link().contact());
    assertEquals(there, proxy.status(TestProxy.HERE));
  }

  private void key(String text) throws Exception {
    Files.writeString(folder.resolve("server/network.key"), text);
    proxy.link().reload();
  }

  @Test
  void nobodyThereThenLinked() {
    assertState(Contact.NOBODY, "nobody there, cannot check");
    var ann = proxy.join(createPlayer("Ann"));
    assertState(Contact.LINKED, "linked");
    proxy.quit(ann);
    assertState(Contact.NOBODY, "nobody there, cannot check");
  }

  @Test
  void noAnswerIsWhatEachSideSaysWithoutTheOther() {
    createPlayer("Ann");
    assertEquals(Contact.SILENT, proxy.link().contact(), "no proxy part");
    proxy.link().stop();
    proxy.join(createPlayer("Bob"));
    assertEquals("no answer (plugin missing?)", proxy.status(TestProxy.HERE));
  }

  @Test
  void aWrongKeyThatIsFixed() throws Exception {
    key("other");
    proxy.join(createPlayer("Ann"));
    assertState(Contact.WRONG_KEY, "wrong or missing key");
    key(TestProxy.SECRET);
    assertState(Contact.LINKED, "linked");
    key("other");
    assertState(Contact.WRONG_KEY, "wrong or missing key");
  }

  @Test
  void switchedOffAndOnAgain() {
    when(config.networkEnabled()).thenReturn(false);
    proxy.join(createPlayer("Ann"));
    assertState(Contact.SWITCHED_OFF, "switched off in its config.yml");
    when(config.networkEnabled()).thenReturn(true);
    proxy.link().reload();
    assertState(Contact.LINKED, "linked");
  }

  /** The proxy's hello in the words of another version, or with another player's UUID. */
  private byte[] change(byte[] hello, int at, int length) {
    var changed = hello.clone();
    for (int i = at; i < at + length; i++) changed[i] ^= 1;
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(Link.key(TestProxy.SECRET), "HmacSHA256"));
      mac.update((byte) 'P');
      mac.update(new byte[16]);
      mac.update(changed, 0, changed.length - 16);
      System.arraycopy(mac.doFinal(), 0, changed, changed.length - 16, 16);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
    return changed;
  }

  @Test
  void anotherVersion() {
    proxy.toHere = frame -> Link.isGreeting(frame) ? change(frame, 9, 1) : frame;
    proxy.join(createPlayer("Ann"));
    assertState(Contact.OTHER_VERSION, "different version");
  }

  @Test
  void anotherUuidBecauseForwardingIsOff() {
    // Type, number, version, session, then "here" with its two bytes of length.
    int id = 1 + 8 + 1 + 16 + 2 + TestProxy.HERE.length();
    proxy.toHere = frame -> Link.isGreeting(frame) ? change(frame, id, 16) : frame;
    var ann = createPlayer("Ann");
    proxy.join(ann);
    assertState(Contact.OTHER_ID, "player forwarding is off, so UUIDs differ");
    assertEquals(Standing.ABSENT, proxy.link().standing(ann.getUniqueId()));
  }

  @Test
  void theProxyRefusesForgedRepeatedAndReflectedMessages() {
    var ann = (TestPlayerMock) createPlayer("Ann");
    var person = proxy.join(ann);
    proxy.command("msg");
    assertTrue(proxy.type(ann, "msg <red>Hi"));
    assertEquals(List.of("Ann: msg <red>Hi"), proxy.ran, "handed back and run once");

    var frames = new ArrayList<byte[]>();
    ann.onPluginMessage(frames::add);
    proxy.type(ann, "msg <red>Hi");
    var run = frames.getLast();
    var forged = run.clone();
    forged[12] ^= 1;
    proxy.core.received(person, forged);
    assertEquals(1, proxy.ran.size());
    proxy.core.received(person, run);
    proxy.core.received(person, run);
    assertEquals(2, proxy.ran.size());

    proxy.toHere =
        frame -> {
          proxy.core.received(person, frame);
          return frame;
        };
    int dropped = proxy.log.size();
    proxy.type(ann, "msg <red>Hi");
    assertEquals(dropped + 1, proxy.log.size(), "its own words, brought back");
  }

  @Test
  void aReloadOfTheProxyGreetsEveryoneAgain() throws Exception {
    var ann = createPlayer("Ann");
    proxy.join(ann);
    assertEquals(
        List.of("server"), proxy.link().greeting(ann.getUniqueId()).orElseThrow().menuCommands());
    proxy.write("config.yml", "menu-commands: [spawn]");
    assertState(Contact.LINKED, "linked");
    assertEquals(
        List.of("spawn"), proxy.link().greeting(ann.getUniqueId()).orElseThrow().menuCommands());
  }

  // ---- The fixture --------------------------------------------------------------------------

  private Message.ListResult list(PlayerMock viewer, String who) {
    return proxy
        .link()
        .ask(
            viewer,
            Network.REPLY,
            Message.ListResult.class,
            id -> new Message.ListPlayers(id, "", 0, 45, true, true, List.of(), who))
        .getNow(Optional.empty())
        .orElse(null);
  }

  private static List<String> names(Message.ListResult result) {
    return result.rows().stream().map(row -> row.name() + "@" + row.server()).toList();
  }

  @Test
  void playersOnASimulatedServerAnswerAndMove() {
    var ann = createPlayer("Ann");
    proxy.join(ann);
    var bob = proxy.join("Bob", "survival");
    assertEquals(List.of("Bob@survival"), names(list(ann, "")));

    proxy.server("survival").show(bob, false, "", "");
    assertEquals(List.of(), names(list(ann, "")));
    proxy.move(bob, "creative");
    assertEquals(List.of("Bob@creative"), names(list(ann, "")));

    proxy.move(bob, TestProxy.HERE);
    assertNotNull(server.getPlayer(bob.id));
    assertEquals(Standing.LINKED, proxy.link().standing(bob.id));
    assertEquals(List.of("Bob@here"), names(list(ann, "")));
    proxy.move(proxy.person(ann), "creative");
    assertFalse(ann.isOnline());
    assertEquals(Standing.ABSENT, proxy.link().standing(ann.getUniqueId()));
  }

  @Test
  void aSimulatedServerCanStaySilentUntilTheProxyGivesUp() {
    var ann = createPlayer("Ann");
    proxy.join(ann);
    var bob = proxy.join("Bob", "survival");
    var asked =
        proxy
            .link()
            .ask(
                ann,
                Network.REPLY,
                Message.ListResult.class,
                id -> new Message.ListPlayers(id, "", 0, 45, true, true, List.of(), "lpgvip;"));
    assertEquals(1, proxy.server("survival").heard(Message.Query.class).size());
    performTicks(14);
    assertFalse(asked.isDone());
    performTicks(1);
    assertEquals(List.of("survival"), asked.getNow(Optional.empty()).orElseThrow().silent());

    proxy
        .server("survival")
        .answer(Message.Query.class, q -> new Message.QueryResult(q.question(), List.of(bob.id)));
    assertEquals(List.of("Bob@survival"), names(list(ann, "lpgvip;")));
  }

  @Test
  void aVanishedPlayerHereIsGoneForEveryoneElse() {
    var hidden = new HashSet<UUID>();
    hooks.replace(VanishProvider.class, player -> hidden.contains(player.getUniqueId()));
    var ann = createPlayer("Ann");
    var cleo = createPlayer("Cleo");
    proxy.join(ann);
    proxy.join(cleo);
    assertEquals(List.of("Cleo@here"), names(list(ann, "")));
    hidden.add(cleo.getUniqueId());
    plugin.network().refresh(cleo);
    performTicks(1);
    assertEquals(List.of(), names(list(ann, "")));
    assertNull(
        proxy
            .link()
            .ask(
                ann,
                Network.REPLY,
                Message.ConfirmResult.class,
                id -> new Message.Confirm(id, "Cleo", List.of(), ""))
            .getNow(Optional.empty())
            .orElseThrow()
            .found());
  }
}

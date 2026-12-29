package dev.cyr1en.promptpaper.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Decision;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.Network.Standing;
import dev.cyr1en.promptpaper.network.ProxyLink.Contact;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import java.io.IOException;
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
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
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
    var link = proxy.link();
    link.on(
        Message.Prompt.class,
        (player, prompt) ->
            link.ask(
                    player,
                    Network.COMMAND,
                    Message.RunResult.class,
                    id -> new Message.Run(id, prompt.line(), Message.Orders.NONE))
                .thenAccept(
                    result ->
                        link.ask(
                            player,
                            Network.GO,
                            Message.RunResult.class,
                            id -> new Message.Go(id, result.orElseThrow().request()))));
    assertTrue(proxy.type(ann, "msg <red>Hi"));
    assertEquals(List.of("Ann: msg <red>Hi"), proxy.ran, "handed back and run once");

    var frames = new ArrayList<byte[]>();
    ann.onPluginMessage(frames::add);
    proxy.type(ann, "msg <red>Hi");
    proxy.received(person, frames.getLast());
    assertEquals(2, frames.size(), "accepted");
    var go = frames.getLast();
    var forged = go.clone();
    forged[12] ^= 1;
    proxy.received(person, forged);
    assertEquals(1, proxy.ran.size());
    int logged = proxy.log.size();
    proxy.received(person, go);
    proxy.received(person, go);
    assertEquals(2, proxy.ran.size());
    assertEquals(logged + 1, proxy.log.size(), "the second one is dropped");

    proxy.toHere =
        frame -> {
          proxy.received(person, frame);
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
        .answer(
            Message.Query.class, q -> new Message.QueryResult(q.question(), true, List.of(bob.id)));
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

  private List<String> ranHere() {
    var lines = new ArrayList<String>();
    proxy
        .link()
        .on(
            Message.RunHere.class,
            (player, run) -> {
              lines.add(player.getName() + ": " + run.line());
              proxy.link().tell(player, new Message.RanHere(1, true));
            });
    return lines;
  }

  /** Bob follows Ann, who is here, from another server. */
  private void bobFollows(PlayerMock ann) throws IOException {
    proxy.write("config.yml", "menu-commands: [tpa]");
    var bob = proxy.join("Bob", "survival");
    proxy
        .server("survival")
        .say(bob, new Message.Follow(1, ann.getUniqueId(), "tpa Ann", false, Message.Orders.NONE));
    assertEquals(TestProxy.HERE, bob.server());
  }

  @Test
  void aCommandArrivesWithThePlayerWhoFollowsSomeoneHere() throws IOException {
    var lines = ranHere();
    var ann = createPlayer("Ann");
    proxy.join(ann);
    proxy
        .link()
        .on(Message.Hello.class, (player, hello) -> lines.add(player.getName() + " is greeted"));
    bobFollows(ann);
    // The settings are written first, and that greets Ann again.
    assertEquals(List.of("Ann is greeted", "Bob is greeted", "Bob: tpa Ann"), lines);
    assertEquals(List.of(), proxy.log);
  }

  @Test
  void aCommandThatWaitsForTheLinkArrivesWhenAReloadMakesIt() throws Exception {
    var lines = ranHere();
    var ann = createPlayer("Ann");
    proxy.join(ann);
    server
        .getPluginManager()
        .registerEvent(
            PlayerJoinEvent.class,
            new Listener() {},
            EventPriority.NORMAL,
            (listener, event) -> when(config.networkEnabled()).thenReturn(false),
            plugin);
    bobFollows(ann);
    assertEquals(List.of(), lines);

    when(config.networkEnabled()).thenReturn(true);
    proxy.link().reload();
    assertEquals(List.of("Bob: tpa Ann"), lines);
  }

  @Test
  void aQuestionMovesHereWithThePlayerWhoIsAsked() {
    var asked = new ArrayList<Message.AskTarget>();
    proxy
        .link()
        .on(
            Message.AskTarget.class,
            (player, ask) -> {
              asked.add(ask);
              proxy.link().tell(player, new Message.Answer(ask.question(), Decision.YES));
            });
    var bob = proxy.join("Bob", "survival");
    var cleo = proxy.join("Cleo", "creative");
    proxy.server("creative").say(cleo, new Message.Ask(5, "Bob", "Trade?", 30_000, false));
    assertEquals(1, proxy.server("survival").heard(Message.AskTarget.class).size());

    proxy.move(bob, TestProxy.HERE);
    assertEquals(List.of("Trade?"), asked.stream().map(Message.AskTarget::text).toList());
    assertEquals(
        List.of(new Message.AskResult(5, Decision.YES)),
        proxy.server("creative").heard(Message.AskResult.class));
  }

  @Test
  void anErrorInAHandlerFailsTheTest() {
    var ann = createPlayer("Ann");
    proxy.join(ann);
    proxy.command("msg");
    proxy
        .link()
        .on(
            Message.Prompt.class,
            (player, prompt) -> {
              throw new IllegalStateException("broken");
            });
    assertThrows(IllegalStateException.class, () -> proxy.type(ann, "msg <Who?>"));

    var bob = proxy.join("Bob", "survival");
    proxy
        .link()
        .on(
            Message.Hello.class,
            (player, hello) -> {
              throw new IllegalStateException("broken");
            });
    assertThrows(IllegalStateException.class, () -> proxy.move(bob, TestProxy.HERE));
    assertEquals(List.of(), proxy.log);
  }

  @Test
  void onlyKnownCommandsRunInEitherCase() {
    var ann = createPlayer("Ann");
    proxy.join(ann);
    var person = proxy.person(ann);
    proxy.command("Msg");
    assertTrue(proxy.type(ann, "MSG Bob hi"));
    assertFalse(proxy.type(ann, "tell Bob hi"));
    assertFalse(proxy.run(person, "tell Bob hi").toCompletableFuture().getNow(true));
    assertEquals(List.of("Ann: MSG Bob hi"), proxy.ran);
  }
}

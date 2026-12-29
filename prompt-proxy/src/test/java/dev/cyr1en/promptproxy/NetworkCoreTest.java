package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Order;
import dev.cyr1en.promptnetwork.Message.Outcome;
import dev.cyr1en.promptnetwork.Message.Refuse.Reason;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Greeting servers, whom to trust, the owner's files and {@code /cmdpproxy}. */
class NetworkCoreTest {
  private static final String PRESETS = CommandsTest.PRESETS;

  @TempDir Path folder;
  private FakeProxy proxy;

  @BeforeEach
  void prepare() {
    proxy = new FakeProxy(folder);
  }

  private String status(String server) {
    return proxy.admin("status").stream()
        .filter(line -> line.startsWith(server + ": "))
        .findFirst()
        .orElseThrow()
        .substring(server.length() + 2);
  }

  // ---- Status -------------------------------------------------------------------------------

  @Test
  void theGreetingSaysWhatTheServerNeedsToKnow() {
    proxy.start("menu-commands: [send]", PRESETS);
    var ann = proxy.join("Ann", "lobby");
    assertEquals("lobby", ann.greeting.server());
    assertEquals(ann.player.id, ann.greeting.player());
    assertEquals(List.of("send"), ann.greeting.menuCommands());
    assertNotEquals(Message.NO_PRESETS, ann.greeting.presets());
  }

  @Test
  void statusNamesEveryStateAsThePlanDoes() {
    proxy.start(null, null);
    assertEquals("nobody there, cannot check", status("lobby"));
    var lobby = proxy.servers.get("lobby");
    lobby.plugin = false;
    var ann = proxy.join("Ann", "lobby");
    assertEquals("no answer (plugin missing?)", status("lobby"));
    lobby.plugin = true;
    lobby.secret = "another one";
    ann.greeted(ann.frames.get(0));
    assertEquals("wrong or missing key", status("lobby"));
    lobby.secret = FakeProxy.SECRET;
    lobby.refuses = Reason.OTHER_VERSION;
    ann.greeted(ann.frames.get(0));
    assertEquals("different version", status("lobby"));
    lobby.refuses = Reason.OTHER_ID;
    ann.greeted(ann.frames.get(0));
    assertEquals("player forwarding is off, so UUIDs differ", status("lobby"));
    lobby.refuses = Reason.SWITCHED_OFF;
    ann.greeted(ann.frames.get(0));
    assertEquals("switched off in its config.yml", status("lobby"));
    lobby.refuses = null;
    ann.greeted(ann.frames.get(0));
    assertEquals("linked", status("lobby"));
    ann.player.quit();
    assertEquals("nobody there, cannot check", status("lobby"));
  }

  @Test
  void onePlayerWhoIsLinkedSaysMoreThanOneWhoHasJustJoined() {
    proxy.start(null, null);
    proxy.join("Ann", "lobby");
    proxy.servers.get("lobby").reports = false;
    proxy.join("Bob", "lobby");
    assertEquals("linked", status("lobby"));
  }

  @Test
  void statusSaysWhyAServerRefusedTheSharedPresetsUntilItTakesThem() {
    proxy.start(null, PRESETS);
    var ann = proxy.join("Ann", "lobby");
    var bob = proxy.join("Bob", "lobby");
    ann.usesPresets("Syntax.Template\n\u001b[31m differs§c" + "!".repeat(999));
    for (int i = 0; i < 3; i++) proxy.join("P" + i, "lobby");
    assertTrue(status("lobby").startsWith("linked, Syntax.Template[31m differsc!!"));
    assertTrue(status("lobby").length() < 250);
    bob.usesPresets("");
    assertEquals("linked", status("lobby"));
  }

  /** Or the owner would only see it in the status. */
  @Test
  void theConsoleSaysOnceWhyAServerCannotUseTheFile() {
    proxy.start(null, PRESETS);
    var ann = proxy.join("Ann", "lobby");
    var said = "lobby cannot use the shared presets: prompts/x: type is missing (Ann on lobby)";
    for (var player : List.of(ann, proxy.join("Bob", "lobby"), ann)) {
      player.usesPresets("prompts/x: type is missing");
    }
    assertEquals(List.of(said), proxy.log);
    proxy.reload();
    ann.usesPresets("prompts/x: type is missing");
    assertEquals(List.of(said, said), proxy.log, "again for whoever has just tried to fix it");
  }

  @Test
  void aServerThatIsNotLinkedIsNotListenedTo() {
    proxy.start("menu-commands: [send]", null);
    proxy.servers.get("lobby").refuses = Reason.OTHER_ID;
    var ann = proxy.join("Ann", "lobby");
    ann.say(new Message.Run(1, "send Bob pvp", Message.Orders.NONE));
    ann.say(new Message.ListPlayers(1, "", 0, 45, false, false, List.of(), ""));
    assertEquals(List.of(), ann.inbox);
    assertEquals(List.of(), proxy.ran);
  }

  // ---- Whom to trust ------------------------------------------------------------------------

  @Test
  void forgedRepeatedReflectedAndForeignMessagesAreDropped() {
    proxy.start("menu-commands: [send]", null);
    var ann = proxy.join("Ann", "lobby");
    var bob = proxy.join("Bob", "pvp");
    var sent = new ArrayList<byte[]>();
    ann.link.send(new Message.Run(1, "send Bob pvp", Message.Orders.NONE), sent::add);
    var frame = sent.get(0);

    var forged = frame.clone();
    forged[12] ^= 1;
    proxy.core.received(ann.player, forged);
    proxy.core.received(ann.player, new byte[0]);
    proxy.core.received(ann.player, ann.frames.get(0));
    proxy.core.received(bob.player, frame);
    assertFalse(ann.heard(Message.RunResult.class));
    proxy.core.received(ann.player, frame);
    proxy.core.received(ann.player, frame);
    assertEquals(Message.Outcome.ACCEPTED, ann.next(Message.RunResult.class).outcome());
    assertFalse(ann.heard(Message.RunResult.class));
  }

  @Test
  void aServerCannotSendWhatOnlyTheProxySays() {
    proxy.start(null, null);
    var ann = proxy.join("Ann", "lobby");
    ann.say(new Message.RunHere(1, 0, ann.player.id, "stop", false));
    ann.say(new Message.Prompt("stop"));
    assertEquals(List.of(), ann.inbox);
    assertTrue(proxy.log.get(0).contains("not a server's to send"));
  }

  @Test
  void nobodyCanFillTheConsole() {
    proxy.start(null, null);
    var ann = proxy.join("Ann\n\u001b[2J", "lobby");
    for (int i = 0; i < 1_000; i++) {
      proxy.core.clientSpoke(ann.player);
      proxy.core.received(ann.player, new byte[] {1, 2, 3});
    }
    assertEquals(5, proxy.log.size());
    assertTrue(proxy.log.get(4).contains("Nothing more is logged about them for a minute"));
    // Or whoever tries out a file would hear nothing about their next mistake.
    proxy.advance(60_000);
    for (int i = 0; i < 1_000; i++) proxy.core.received(ann.player, new byte[] {1, 2, 3});
    assertEquals(10, proxy.log.size());
    for (var line : proxy.log) assertTrue(line.chars().noneMatch(Character::isISOControl), line);
  }

  @Test
  void aFloodOfRequestsLeavesOnlySoMuchOpen() {
    proxy.start("menu-commands: [send]", PRESETS);
    var bob = proxy.join("Bob", "pvp");
    proxy.servers.get("pvp").answers = false;
    var ann = proxy.join("Ann", "lobby");
    for (int i = 0; i < 5_000; i++) {
      ann.say(new Message.ListPlayers(i, "", 0, 45, true, true, List.of(), "tt"));
      ann.say(new Message.Ask(i, "Bob", "Trade?", 3_600_000, false));
      ann.say(new Message.Actions(i, new Message.Orders(List.of(CommandsTest.order("slow")))));
    }
    assertEquals(
        200 + 50 + 50 + 5, proxy.waiting(), "open ones, searches, commands and lines in the log");
    assertTrue(bob.inbox.size() < 500);
    assertEquals(5, proxy.log.size(), "logged, but not every one");
    proxy.advance(3_600_000);
    assertEquals(0, proxy.waiting());
    proxy.servers.get("pvp").answers = true;
    ann.inbox.clear();
    assertEquals(0, ann.names("tt").size(), "afterwards it is answered again");
  }

  @Test
  void requestsThatAreAnsweredDoNotAddUp() {
    proxy.start("menu-commands: [send]", PRESETS);
    proxy.join("Bob", "pvp");
    var ann = proxy.join("Ann", "lobby");
    for (int i = 0; i < 1_000; i++) {
      ann.names("tt");
      ann.confirm("Bob", "");
      ann.run("send Bob");
      ann.act(CommandsTest.order("tell", "x"));
      ann.say(new Message.AskCancel(1));
      proxy.slow.put("send", CompletableFuture.failedFuture(new IllegalStateException()));
      proxy.advance(40); // or there would be too many searches within a second
    }
    assertEquals(2_000, proxy.ran.size());
  }

  @Test
  void aMessageThatIsTooLargeIsLoggedAndNotSent() {
    proxy.start(null, null);
    proxy.join("Bob", "pvp");
    var ann = proxy.join("Ann", "lobby");
    ann.say(new Message.Ask(1, "Bob", "x".repeat(40_000), 5_000, false));
    assertTrue(proxy.log.get(0).contains("too large to send"));
    proxy.advance(5_000);
    assertEquals(Message.Decision.TIMED_OUT, ann.next(Message.AskResult.class).decision());
  }

  // ---- Coming and going ---------------------------------------------------------------------

  @Test
  void aPlayerWhoLeftBeforeTheirJoinWasHandledIsNotKept() {
    proxy.start(null, null);
    var ann = proxy.join("Ann", "lobby");
    var bob = proxy.join("Bob", "pvp");
    bob.player.quit();
    bob.player.moveTo("games");
    assertEquals(List.of(), ann.names(""));
    assertEquals("nobody there, cannot check", status("games"));
  }

  @Test
  void aLateQuitDoesNotRemoveTheNextConnectionOfTheSameAccount() {
    proxy.start(null, null);
    var ann = proxy.join("Ann", "lobby");
    var first = proxy.join("Bob", "pvp").player;
    proxy.join("Bob", "games");
    proxy.core.quit(first);
    assertEquals("games", ann.confirm("Bob", ""));
  }

  @Test
  void aLateJoinDoesNotReplaceTheNextConnectionOfTheSameAccount() {
    proxy.start(null, null);
    var before = proxy.join("Ann", "lobby").player;
    before.quit();
    var now = proxy.join("Ann", "pvp");
    var late = new ArrayList<byte[]>();
    proxy.core.joined(before, "lobby", late::add);
    assertEquals(List.of(), late, "nobody is greeted over a connection that is gone");
    assertEquals("pvp", now.confirm("Ann", ""));
  }

  @Test
  void repliesDoNotReachTheServerAPlayerHasLeft() {
    proxy.start(null, null);
    proxy.join("Bob", "pvp");
    proxy.servers.get("pvp").answers = false;
    var ann = proxy.join("Ann", "lobby");
    ann.say(new Message.Confirm(1, "Bob", List.of(), ""));
    var there = ann.player.moveTo("games");
    proxy.advance(750);
    assertEquals(List.of(), ann.inbox);
    assertEquals(List.of(), there.inbox);
  }

  // ---- The owner's files --------------------------------------------------------------------

  @Test
  void aSharedPresetsFileArrivesWholeAndNotWithoutEnd() throws IOException {
    var big = PRESETS + " ".repeat(100_000);
    proxy.start(null, big);
    var ann = proxy.join("Ann", "lobby");
    for (int i = 0; i < 50; i++) ann.say(new Message.Presets());
    assertEquals(5 * 4, ann.inbox.size());
    var whole = new ByteArrayOutputStream();
    for (int i = 0; i < 4; i++) whole.write(ann.next(Message.PresetsPart.class).bytes());
    assertEquals(big, whole.toString(StandardCharsets.UTF_8));
    ann.inbox.clear();
    proxy.advance(10_000);
    ann.say(new Message.Presets());
    assertEquals(4, ann.inbox.size());
  }

  @Test
  void aReloadGreetsEveryServerWithWhatIsNewAndSaysSo() {
    proxy.start(null, null);
    var ann = proxy.join("Ann", "lobby");
    assertEquals(Message.NO_PRESETS, ann.greeting.presets());
    proxy.write("presets.json", PRESETS);
    proxy.write(
        "config.yml",
        "menu-commands: [send]\nservers: { pvp: { hidden: true }, typo: {}, games: { permission: x } }");
    assertEquals(
        List.of(
            "Reloaded.",
            "presets.json shares 4 presets and is new. Every server gets it now, and /cmdpproxy"
                + " status names those that cannot use it.",
            "Menus may start: send",
            "Hidden servers: pvp, games (needs a permission)",
            "config.yml names servers this proxy does not have: typo"),
        proxy.admin("reload"));
    assertNotEquals(Message.NO_PRESETS, ann.greeting.presets());
    assertEquals(List.of("send"), ann.greeting.menuCommands());
    assertTrue(
        proxy.admin("RELOAD").contains("presets.json shares 4 presets and has not changed."));

    proxy.write("config.yml", "menu-commands: []");
    proxy.write("presets.json", "");
    assertEquals(
        List.of(
            "Reloaded.",
            "No presets are shared: presets.json is missing, or there are none in it.",
            "Menus may not start a proxy command."),
        proxy.admin("reload"));
  }

  @Test
  void aBrokenFileChangesNothingAndIsNamed() {
    proxy.start("menu-commands: [send]", PRESETS);
    var ann = proxy.join("Ann", "lobby");
    var greeted = ann.greeting;
    proxy.write("config.yml", "menu-commands: []");
    proxy.write("presets.json", "{\"post_commands\":[{\"id\":\"x\",\"run_on\":\"proxy\"}]}");
    var said = proxy.admin("reload");
    assertEquals(1, said.size());
    assertTrue(said.get(0).startsWith("Nothing changed: post_commands/x: execute_as is missing"));
    assertTrue(said.get(0).contains(folder.resolve("presets.json").toString()));
    assertEquals(greeted, ann.greeting);
    assertEquals(Outcome.ACCEPTED, ann.run("send Bob").outcome(), "config.yml waits for the other");
    assertEquals(Outcome.ACCEPTED, ann.act(CommandsTest.order("tell", "x")).outcome());
    assertTrue(proxy.admin("status").get(0).contains("still in use: post_commands/x"));

    proxy.write("presets.json", PRESETS);
    proxy.write("config.yml", "groups: [");
    assertTrue(proxy.admin("reload").get(0).contains(folder.resolve("config.yml").toString()));
    proxy.write("config.yml", "");
    proxy.reload();
    assertEquals("games: nobody there, cannot check", proxy.admin("status").get(0));
  }

  @Test
  void withABrokenFileFromTheStartNobodyIsGreetedUntilItIsFixed() {
    proxy.start("servers: { pvp: { hiden: true } }", null);
    assertTrue(proxy.log.get(0).contains("hiden"));
    var ann = proxy.join("Ann", "lobby");
    assertNull(ann.greeting);
    assertTrue(proxy.admin("status").get(0).startsWith("Prompts across servers are off"));
    assertTrue(proxy.admin("reload").get(0).startsWith("Nothing changed: servers.pvp"));
    assertNull(ann.greeting);
    proxy.write("config.yml", "servers: { pvp: { hidden: true } }");
    proxy.reload();
    assertEquals("linked", status("lobby"));
  }

  @Test
  void aBrokenPresetsFileAtTheStartLeavesTheLastGoodOneInUse() {
    proxy.start("menu-commands: [send]", PRESETS);
    var before = proxy.join("Ann", "lobby");
    var hash = before.greeting.presets();
    var newer = PRESETS.replace("alert", "msg");
    proxy.write("presets.json", newer);
    proxy.reload();
    before.usesPresets("");

    var next = new FakeProxy(folder).start("menu-commands: [msg]", "{ broken");
    assertTrue(next.log.get(0).startsWith("The last presets.json that worked is shared until"));
    assertTrue(next.log.get(0).contains(folder.resolve("presets.json").toString()));
    assertEquals(next.log.get(0), next.admin("status").get(0));
    var ann = next.join("Ann", "lobby");
    assertNotEquals(hash, ann.greeting.presets());
    assertEquals(List.of("msg"), ann.greeting.menuCommands(), "config.yml is as it is now");
    var tell = Order.hashOf("proxy", true, true, 0, "msg {0}");
    ann.act(new Order("post_commands/tell", tell, null, List.of("x")));
    assertEquals(List.of("console: msg x"), next.ran);
    ann.say(new Message.Presets());
    var sent = ann.next(Message.PresetsPart.class).bytes();
    assertEquals(newer, new String(sent, StandardCharsets.UTF_8));

    assertTrue(next.admin("reload").get(0).startsWith("Nothing changed: not valid JSON"));
    next.write("presets.json", PRESETS);
    next.reload();
    assertEquals(hash, ann.greeting.presets());
    assertFalse(next.admin("status").get(0).contains("until"));
  }

  /** The proxy reads less of the file than a server does. */
  @Test
  void aFileThatNoServerCouldUseDoesNotReplaceTheLastGoodOne() {
    proxy.start(null, PRESETS);
    var first = proxy.join("Ann", "lobby");
    first.usesPresets("");
    var hash = first.greeting.presets();
    var newer = PRESETS.replace("alert", "msg");
    for (var problem : List.of("prompts/x: type is missing", "")) {
      var next = new FakeProxy(folder).start(null, newer);
      var ann = next.join("Ann", "lobby");
      assertNotEquals(hash, ann.greeting.presets(), "the others may be able to use it");
      ann.usesPresets(problem);
      var shared = new FakeProxy(folder).start(null, "{ broken").join("Ann", "lobby").greeting;
      assertEquals(problem.isEmpty(), !hash.equals(shared.presets()), problem);
    }
  }

  /** Two reloads in a row: what a server says about the first file can come after the second. */
  @Test
  void whatAServerSaysAboutTheFileBeforeDoesNotCountForTheNewOne() {
    proxy.start(null, PRESETS);
    var ann = proxy.join("Ann", "lobby");
    ann.usesPresets("");
    var first = ann.greeting.presets();
    var second = reloaded(ann, "msg");
    var third = reloaded(ann, "send");

    ann.say(new Message.PresetsResult(second, "prompts/x: type is missing"));
    assertEquals("linked", status("lobby"));
    assertEquals(first, keptPresets());
    // The server goes on with the second one if it cannot use the third.
    ann.say(new Message.PresetsResult(second, ""));
    assertEquals(second, keptPresets());
    ann.say(new Message.PresetsResult(first, ""));
    assertEquals(second, keptPresets(), "the first one is over");
    ann.say(new Message.PresetsResult(third, ""));
    ann.say(new Message.PresetsResult(second, ""));
    assertEquals(third, keptPresets(), "and so is the second");
  }

  /** The hash of the shared file after a reload with another command in it. */
  private String reloaded(FakeProxy.Connection server, String command) {
    proxy.write("presets.json", PRESETS.replace("alert", command));
    proxy.reload();
    return server.greeting.presets();
  }

  /** The hash of what a proxy goes on with if it starts with a broken file. */
  private String keptPresets() {
    return new FakeProxy(folder).start(null, "{ broken").join("Eve", "lobby").greeting.presets();
  }

  @Test
  void aBrokenConfigAtTheStartIsNotSavedByGoodPresets() {
    proxy.start(null, PRESETS);
    var next = new FakeProxy(folder).start("servers: { pvp: { hidden: maybe } }", PRESETS);
    assertNull(next.join("Ann", "lobby").greeting);
    next = new FakeProxy(folder).start("servers: { pvp: { hidden: maybe } }", "{ broken");
    assertNull(next.join("Ann", "lobby").greeting);
  }

  @Test
  void withoutAPresetsFileNothingIsSharedWhateverTheCopySays() throws IOException {
    proxy.start(null, PRESETS);
    Files.delete(folder.resolve("presets.json"));
    var next = new FakeProxy(folder).start(null, null);
    assertEquals(Message.NO_PRESETS, next.join("Ann", "lobby").greeting.presets());
    // That was the last good state, so an older copy may not come back.
    next = new FakeProxy(folder).start(null, "{ broken");
    assertNull(next.join("Ann", "lobby").greeting);
    assertTrue(next.log.get(0).startsWith("Prompts across servers are off"));
  }

  @Test
  void anythingElseShowsTheUsage() {
    proxy.start(null, null);
    for (var args : new String[][] {{}, {"help"}, {"status", "now"}, {"reload", "now"}}) {
      assertEquals(List.of("Usage: /cmdpproxy <status|reload>"), proxy.admin(args));
    }
  }

  @Test
  void completesItsTwoWords() {
    assertEquals(List.of("status", "reload"), NetworkCore.suggest(new String[0]));
    assertEquals(List.of("status", "reload"), NetworkCore.suggest(new String[] {""}));
    assertEquals(List.of("reload"), NetworkCore.suggest(new String[] {"RE"}));
    assertEquals(List.of(), NetworkCore.suggest(new String[] {"x"}));
    assertEquals(List.of(), NetworkCore.suggest(new String[] {"status", ""}));
  }

  // ---- The first start ----------------------------------------------------------------------

  @Test
  void writesAKeyAndSaysWhatToDoWithIt() throws IOException {
    var data = folder.resolve("new/folder");
    new NetworkCore<>(proxy, data, null);
    var key = Files.readString(data.resolve("network.key"));
    assertTrue(key.matches("[0-9a-f]{64}"));
    assertTrue(proxy.log.get(0).contains("network.key to plugins/CommandPrompterPaper/"));
    assertTrue(proxy.log.get(0).contains("/cmdp reload"));
    assertFalse(proxy.log.get(0).contains(key));

    proxy.log.clear();
    proxy.core = new NetworkCore<>(proxy, data, null);
    assertEquals(key, Files.readString(data.resolve("network.key")));
    assertEquals(List.of(), proxy.log, "only once");
    proxy.servers.get("lobby").secret = key;
    proxy.join("Ann", "lobby");
    assertEquals("linked", status("lobby"));
  }

  @Test
  void aForwardingSecretNeedsNoKeyFileButTheFileWins() throws IOException {
    proxy.start(null, null);
    assertFalse(Files.exists(folder.resolve("network.key")));
    assertEquals(List.of(), proxy.log);
    proxy.write("network.key", "  from the owner\n");
    proxy.start(null, null);
    assertTrue(proxy.log.get(0).contains("network.key instead of the forwarding secret"));
    proxy.servers.get("lobby").secret = "from the owner";
    proxy.join("Ann", "lobby");
    assertEquals("linked", status("lobby"));
  }

  @Test
  void anEmptyKeyFileIsNotAKey() {
    proxy.write("network.key", " \n");
    var e = assertThrows(IOException.class, () -> new NetworkCore<>(proxy, folder, "secret"));
    assertTrue(e.getMessage().contains("network.key is empty"));
  }

  @Test
  void writesAnExampleConfigOnlyWhereThereIsNone() throws IOException {
    new NetworkCore<>(proxy, folder, "secret");
    var file = folder.resolve("config.yml");
    assertTrue(Files.readString(file).contains("#menu-commands: [server, tpa]"));
    proxy.write("config.yml", "groups: {}");
    new NetworkCore<>(proxy, folder, "secret");
    assertEquals("groups: {}", Files.readString(file));
  }

  @Test
  void onlyTheOwnerOfTheProxyCanReadTheKey() throws IOException {
    assumeTrue(folder.getFileSystem().supportedFileAttributeViews().contains("posix"));
    new NetworkCore<>(proxy, folder, null);
    var allowed = Files.getPosixFilePermissions(folder.resolve("network.key"));
    assertEquals("rw-------", PosixFilePermissions.toString(allowed));
  }

  @Test
  void aServerInTheConfigThatDoesNotExistIsNamedAtTheStartAndInTheStatus() {
    proxy.start("{ servers: { staf: { hidden: true }, PVP: {} }, groups: { a: [gone] } }", null);
    proxy.core.checkFiles();
    var mistake = "config.yml names servers this proxy does not have: gone, staf";
    assertEquals(List.of(mistake), proxy.log);
    assertEquals(mistake, last(proxy.admin("status")));
  }

  /** The new name is not hidden, and the old one was right when config.yml was read. */
  @Test
  void aHiddenServerThatIsRenamedIsNamedAsSoonAsTheProxyKnowsTheNewName() {
    proxy.start("servers: { pvp: { hidden: true } }", null);
    proxy.core.checkFiles();
    assertEquals(List.of(), proxy.log);
    proxy.servers.put("arena", proxy.servers.remove("pvp"));
    proxy.core.checkFiles();
    var mistake = "config.yml names servers this proxy does not have: pvp";
    assertEquals(List.of(mistake), proxy.log);
    assertEquals(mistake, last(proxy.admin("status")));
  }

  @Test
  void aFieldInThePresetsThatMeansNothingIsNamedEverywhere() {
    var typo = PRESETS.replaceFirst("\"run_on\"", "\"runon\"");
    proxy.start(null, typo);
    proxy.core.checkFiles();
    assertEquals(1, proxy.log.size());
    var mistake = proxy.log.get(0);
    assertTrue(mistake.matches("presets.json has fields that mean nothing: \\S+/runon"), mistake);
    assertEquals(mistake, last(proxy.admin("status")));
    assertEquals(mistake, last(proxy.admin("reload")));
    proxy.write("presets.json", PRESETS);
    assertFalse(proxy.admin("reload").contains(mistake));
    assertFalse(proxy.admin("status").contains(mistake));
  }

  private static String last(List<String> lines) {
    return lines.get(lines.size() - 1);
  }

  @Test
  void aFileThatMayNotBeReadIsNamedWithTheReason() throws IOException {
    assumeTrue(folder.getFileSystem().supportedFileAttributeViews().contains("posix"));
    proxy.start(null, null);
    var file = folder.resolve("config.yml");
    Files.setPosixFilePermissions(file, Set.of());
    assumeFalse(Files.isReadable(file), "root may read everything");
    assertEquals(
        List.of("Nothing changed: not allowed to read the file (in " + file + ")"),
        proxy.admin("reload"));
  }

  @Test
  void requestsThatBreakAreNotCountedAsOpen() {
    proxy.start("menu-commands: [send]", PRESETS);
    var ann = proxy.join("Ann", "lobby");
    proxy.broken.add("odd");
    for (int i = 0; i < 300; i++) {
      ann.say(new Message.Run(i, "odd one", Message.Orders.NONE));
    }
    assertTrue(proxy.log.stream().anyMatch(line -> line.contains("broken plugin")));
    assertEquals(Outcome.ACCEPTED, ann.run("send Bob").outcome());
  }

  /** Neither the quit of the old connection nor the join of the new one was handled yet. */
  @Test
  void aReloadLeavesAnOldConnectionAloneWhenTheAccountIsBack() {
    proxy.start(null, null);
    var old = proxy.join("Ann", "lobby");
    var again = proxy.new Player("Ann");
    proxy.players.put(again.id, again);
    int greeted = old.frames.size();
    proxy.reload();
    assertEquals(greeted, old.frames.size());
    proxy.core.quit(old.player);
    assertEquals("nobody there, cannot check", status("lobby"));
  }

  // ---- Between a reload and the servers' answers --------------------------------------------

  @Test
  void aTagTypedRightAfterAReloadIsPrompted() {
    proxy.start(null, null);
    var lobby = proxy.servers.get("lobby");
    lobby.open = "[";
    lobby.close = "]";
    var ann = proxy.join("Ann", "lobby");
    lobby.reports = false;
    proxy.reload();
    assertFalse(ann.player.types("server <Where?>"), "not the tags of that server");
    assertTrue(ann.player.types("server [Where?]"));
    assertEquals("server [Where?]", ann.next(Message.Prompt.class).line());
    ann.report();
    assertEquals(Outcome.ACCEPTED, ann.run("server pvp").outcome());
  }

  @Test
  void statusFollowsWhatAServerSaysToTheNewGreeting() {
    proxy.start(null, null);
    var lobby = proxy.servers.get("lobby");
    var ann = proxy.join("Ann", "lobby");
    proxy.reload();
    proxy.core.received(ann.player, Link.noKey());
    assertEquals("linked", status("lobby"), "its answer to the greeting was signed");
    lobby.refuses = Reason.SWITCHED_OFF;
    proxy.reload();
    assertEquals("switched off in its config.yml", status("lobby"));
    assertFalse(ann.player.types("server <Where?>"));

    lobby.refuses = null;
    ann.greeted(ann.frames.get(ann.frames.size() - 1));
    assertEquals("linked", status("lobby"));
    lobby.secret = "other";
    proxy.reload();
    assertEquals("wrong or missing key", status("lobby"));
    assertFalse(ann.player.types("server <Where?>"));

    proxy.reload();
    assertEquals("wrong or missing key", status("lobby"));
  }

  @Test
  void aServerThatCannotBeGreetedAgainIsNotTakenForLinked() {
    proxy.start(null, null);
    var ann = proxy.join("Ann", "lobby");
    int before = ann.frames.size();
    proxy.write("config.yml", "menu-commands: [" + "x".repeat(70_000) + "]");
    proxy.reload();
    assertEquals(before, ann.frames.size());
    assertEquals("no answer (plugin missing?)", status("lobby"));
    assertFalse(ann.player.types("server <Where?>"));
  }

  /** A line that is typed while the greeting is being written. */
  @Test
  void theServerReadsTheGreetingBeforeAnythingElse() throws InterruptedException {
    proxy.start(null, null);
    var player = proxy.login("Ann");
    var lobby = proxy.new Connection(player, proxy.servers.get("lobby"));
    var typing = new Thread(() -> player.types("server <Where?>"));
    boolean[] reloading = {false};
    player.at = lobby;
    proxy.core.joined(
        player,
        "lobby",
        frame -> {
          if (reloading[0] && Link.isGreeting(frame)) {
            typing.start();
            while (typing.isAlive() && typing.getState() != Thread.State.BLOCKED) {
              Thread.onSpinWait();
            }
          }
          lobby.receive(frame);
        });
    reloading[0] = true;
    proxy.reload();
    typing.join();
    assertEquals("server <Where?>", lobby.next(Message.Prompt.class).line());
  }
}

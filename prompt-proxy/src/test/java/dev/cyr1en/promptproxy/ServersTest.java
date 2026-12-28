package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.ServersResult;
import dev.cyr1en.promptnetwork.Message.ServersResult.Row;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServersTest {
  @TempDir Path folder;
  private FakeProxy proxy;
  private FakeProxy.Connection ann;

  @BeforeEach
  void start() {
    proxy =
        new FakeProxy(folder)
            .start("servers: { pvp: { name: '<red>PvP', icon: IRON_SWORD }, lobby: {} }", null);
    ann = proxy.join("Ann", "lobby");
  }

  private List<String> names(int offset, int limit) {
    return ann.servers(offset, limit).rows().stream().map(Row::name).toList();
  }

  @Test
  void theOwnersOrderAndLooksThenTheRest() {
    proxy.join("Bob", "pvp");
    assertEquals(
        List.of(
            new Row("pvp", "<red>PvP", "IRON_SWORD", true, 1),
            new Row("lobby", "lobby", "", true, 1),
            new Row("games", "games", "", true, 0)),
        ann.servers(0, 45).rows());
  }

  @Test
  void pagesAreCutWhateverNumbersArrive() {
    assertEquals(List.of("lobby"), names(1, 1));
    assertEquals(3, ann.servers(1, 1).total());
    assertEquals(List.of("pvp", "lobby", "games"), names(-1, Integer.MAX_VALUE));
    assertEquals(List.of(), names(3, 45));
    assertEquals(List.of(), names(0, -1));
  }

  @Test
  void countsOnlyPlayersTheViewerMaySee() {
    proxy.servers.get("pvp").vanished.add("Bob");
    proxy.join("Bob", "pvp");
    proxy.join("Cleo", "pvp");
    assertEquals(1, ann.servers(0, 1).rows().get(0).players());
  }

  @Test
  void leavesOutServersThePlayerMayNotKnowAboutExceptTheirOwn() {
    proxy.write(
        "config.yml",
        "servers: { lobby: { hidden: true }, pvp: { hidden: true }, games: { permission: see } }");
    proxy.reload();
    assertEquals(List.of("lobby"), names(0, 45));
    ann.player.permissions.add("see");
    assertEquals(List.of("lobby", "games"), names(0, 45));
    proxy.restricted.add("games");
    assertEquals(List.of("lobby"), names(0, 45));
  }

  @Test
  void anEmptyServerIsPingedAtMostEveryTenSeconds() {
    proxy.down.add("pvp");
    assertFalse(ann.servers(0, 1).rows().get(0).up());
    proxy.down.clear();
    proxy.advance(9_999);
    assertFalse(ann.servers(0, 1).rows().get(0).up());
    assertEquals(List.of("pvp"), proxy.pinged);
    proxy.advance(1);
    assertEquals(true, ann.servers(0, 1).rows().get(0).up());
    assertEquals(List.of("pvp", "pvp"), proxy.pinged);
  }

  @Test
  void aServerWithPlayersIsUpWithoutAPing() {
    proxy.join("Bob", "pvp");
    proxy.down.add("pvp");
    assertEquals(true, ann.servers(0, 1).rows().get(0).up());
    assertEquals(List.of(), proxy.pinged);
  }

  @Test
  void aPingThatHangsCountsAsDownAfter750Millis() {
    proxy.hanging.add("pvp");
    ann.say(new Message.ListServers(1, 0, 45));
    ann.say(new Message.ListServers(2, 0, 1));
    assertEquals(1, proxy.pinged.stream().filter("pvp"::equals).count(), "they share one ping");
    proxy.advance(749);
    assertFalse(ann.heard(ServersResult.class));
    proxy.advance(1);
    assertFalse(ann.next(ServersResult.class).rows().get(0).up());
    assertFalse(ann.next(ServersResult.class).rows().get(0).up());
  }

  /** The first ping of a proxy on a small machine can take that long. */
  @Test
  void aServerWhosePingEndsLateIsUpForWhoeverAsksNext() {
    var ping = lateFor("pvp");
    ping.complete(true);
    assertEquals(true, ann.servers(0, 1).rows().get(0).up());
    proxy.advance(9_999);
    assertEquals(true, ann.servers(0, 1).rows().get(0).up());
    assertEquals(List.of("pvp"), proxy.pinged);
    proxy.advance(1);
    ann.servers(0, 1);
    assertEquals(List.of("pvp", "pvp"), proxy.pinged);
  }

  @Test
  void aServerWhosePingFailsLateStaysDown() {
    lateFor("pvp").completeExceptionally(new IOException("timed out"));
    assertFalse(ann.servers(0, 1).rows().get(0).up());
    assertEquals(List.of("pvp"), proxy.pinged);
  }

  /** Lets Ann ask for the servers, and read that this one is down because its ping takes long. */
  private CompletableFuture<Boolean> lateFor(String server) {
    var ping = new CompletableFuture<Boolean>();
    proxy.slowPings.put(server, ping);
    ann.say(new Message.ListServers(1, 0, 1));
    proxy.advance(1_000);
    assertFalse(ann.next(ServersResult.class).rows().get(0).up());
    return ping;
  }

  @Test
  void aServerWithPlayersWhoCannotBeSeenIsPingedLikeAnEmptyOne() {
    proxy.servers.get("pvp").vanished.add("Bob");
    proxy.join("Bob", "pvp");
    proxy.down.add("pvp");
    assertEquals(
        new Row("pvp", "<red>PvP", "IRON_SWORD", false, 0), ann.servers(0, 1).rows().get(0));
    assertEquals(List.of("pvp"), proxy.pinged);
    proxy.join("Cleo", "pvp");
    assertEquals(
        new Row("pvp", "<red>PvP", "IRON_SWORD", true, 1), ann.servers(0, 1).rows().get(0));
  }
}

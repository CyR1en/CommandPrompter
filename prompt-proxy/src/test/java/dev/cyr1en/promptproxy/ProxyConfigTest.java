package dev.cyr1en.promptproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptproxy.ProxyConfig.Listed;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ProxyConfigTest {
  private static final String EXAMPLE =
      """
      menu-commands: [server, tpa]
      show-unreported-players: false
      groups:
        survival: [survival-1, survival-2]
      servers:
        survival-1: { name: "<green>Survival 1", icon: GRASS_BLOCK }
        vip: { permission: network.vip }
        staff: { hidden: true }
      """;

  @Test
  void everySettingIsOptional() {
    for (var empty : List.of("", "# nothing", "groups:\nservers:\nshow-unreported-players:")) {
      var config = ProxyConfig.parse(empty);
      assertEquals(Set.of("server"), config.menuCommands());
      assertEquals(ProxyConfig.DEFAULTS, config);
      assertEquals(new Listed("Lobby", "", false, ""), config.server("Lobby"));
    }
  }

  @Test
  void readsEverySetting() {
    var config = ProxyConfig.parse(EXAMPLE);
    assertEquals(Map.of("survival", List.of("survival-1", "survival-2")), config.groups());
    assertEquals(
        new Listed("<green>Survival 1", "GRASS_BLOCK", false, ""), config.server("Survival-1"));
    assertEquals(new Listed("vip", "", false, "network.vip"), config.server("vip"));
    assertTrue(config.server("STAFF").hidden());
    assertTrue(ProxyConfig.parse("show-unreported-players: true").showUnreported());
  }

  @Test
  void theFileThatIsWrittenShowsTheDefaultsAndExplainsEverySetting() throws IOException {
    String written;
    try (var in = ProxyConfig.class.getResourceAsStream("config.yml")) {
      written = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    assertTrue(written.lines().allMatch(l -> l.isBlank() || l.startsWith("#")));
    assertEquals(ProxyConfig.DEFAULTS, ProxyConfig.parse(written));
    // A setting has no space after its #, or two of them below another one. Explanations have one.
    var settings =
        written
            .lines()
            .filter(l -> l.matches("#(\\S| {2}\\S).*") && !l.matches("# {3}.*"))
            .map(l -> l.substring(1))
            .collect(Collectors.joining("\n"));
    assertEquals(ProxyConfig.parse(EXAMPLE), ProxyConfig.parse(settings));
  }

  @Test
  void menuCommandsMayBeOneSeveralOrNone() {
    assertEquals(Set.of("send"), ProxyConfig.parse("menu-commands: Send").menuCommands());
    assertEquals(
        Set.of("server", "send"),
        ProxyConfig.parse("menu-commands: [/server, send]").menuCommands());
    assertEquals(Set.of(), ProxyConfig.parse("menu-commands: []").menuCommands());
    assertEquals(Set.of(), ProxyConfig.parse("menu-commands:").menuCommands());
  }

  @Test
  void aNameMeansAServerOrAGroupInAnyCase() {
    var config = ProxyConfig.parse("groups: { Fun: [pvp, GAMES], lobby: [pvp] }");
    var known = List.of("lobby", "pvp", "games");
    assertEquals(List.of("pvp", "games"), config.expand("fun", known));
    assertEquals(List.of("games"), config.expand("Games", known));
    assertEquals(List.of("pvp"), config.expand("lobby", known), "a group wins");
    assertEquals(List.of(), config.expand("nowhere", known));
  }

  @Test
  void writtenServersComeFirstInTheirOrderThenTheRestByName() {
    var config = ProxyConfig.parse("servers: { pvp: {}, Lobby: }");
    assertEquals(
        List.of("pvp", "lobby", "Arena", "build", "zoo"),
        Stream.of("zoo", "lobby", "build", "Arena", "pvp").sorted(config.order()).toList());
  }

  @Test
  void aMistakeIsNamedInsteadOfIgnored() {
    var mistakes =
        Map.ofEntries(
            Map.entry("groups: {}\nmenu-commands: [", "line 2"),
            Map.entry("- server", "has to be a section"),
            Map.entry("menu-command: [server]", "no setting \"menu-command\""),
            Map.entry("groups: [a]", "groups has to be a section"),
            Map.entry("servers: { staff: { hiden: true } }", "servers.staff has no setting"),
            Map.entry("servers: { staff: { hidden: 'true' } }", "servers.staff.hidden"),
            Map.entry("servers: { staff: true }", "servers.staff has to be a section"),
            Map.entry("servers: { 1.20: { hidden: true } }", "Put 1.2 in quotes"),
            Map.entry("groups: { old: [1.20] }", "Put 1.2 in quotes"),
            Map.entry("show-unreported-players: 1", "true or false"),
            Map.entry("menu-commands: server, tpa", "in brackets, as in [server, tpa]"),
            Map.entry("menu-commands: ['server lobby']", "the first word"),
            Map.entry("menu-commands: server tpa", "the first word"),
            Map.entry("groups: { games: factions, lobby }", "groups.lobby names no servers"),
            Map.entry("groups: { games: [] }", "groups.games names no servers"),
            Map.entry("groups:\n  games: factions, lobby", "as in [factions, lobby]"),
            Map.entry("servers: {}\nservers: {}", "line 2"),
            Map.entry("a: !!java.net.URL [http://localhost]", "line 1"));
    mistakes.forEach(
        (yaml, reason) -> {
          var e = assertThrows(IllegalArgumentException.class, () -> ProxyConfig.parse(yaml), yaml);
          assertTrue(e.getMessage().contains(reason), yaml + " says " + e.getMessage());
        });
  }

  @Test
  void namesThatDifferOnlyInCaseAreRefused() {
    for (var yaml :
        List.of(
            "servers: { Staff: { hidden: true }, staff: { name: x } }",
            "groups: { Fun: [a], fun: [b] }")) {
      var e = assertThrows(IllegalArgumentException.class, () -> ProxyConfig.parse(yaml));
      assertTrue(e.getMessage().contains("is there twice"), e.getMessage());
    }
  }
}

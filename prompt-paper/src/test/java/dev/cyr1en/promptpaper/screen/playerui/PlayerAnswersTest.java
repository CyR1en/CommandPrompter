package dev.cyr1en.promptpaper.screen.playerui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.util.PluginLogger;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.ArgumentMatchers;

/** What this server says about its players, Ann and Al, when the proxy asks for someone else. */
class PlayerAnswersTest extends MockBukkitTest {
  private static final UUID ELSEWHERE = UUID.randomUUID();
  private final Set<Player> vanished = new HashSet<>();
  private PluginLogger logger;
  private PlayerMock ann;
  private PlayerMock al;
  private HeadCache heads;

  @BeforeEach
  void setUpAnswers() {
    logger = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    hooks.replace(VanishProvider.class, vanished::contains);
    heads = new HeadCache(plugin, scheduler);
    heads.registerBuiltInFilters();
    when(plugin.getHeadCache()).thenReturn(heads);
    new PlayerAnswers(plugin).listen(network);
    ann = createPlayer("Ann");
    al = createPlayer("Al");
    network.link(ann, "here");
    network.link(al, "here");
    ann.addAttachment(plugin, "duels.join", true);
  }

  /** Who passes, and makes sure that a click on each player gets the same answer over Ann. */
  private String passing(UUID viewer, String who) {
    network.receive(ann, new Message.Query(7, viewer, "Viewer", who));
    var passing = network.sent(Message.QueryResult.class).getLast();
    assertEquals(7, passing.question());
    for (var player : List.of(ann, al)) {
      network.receive(ann, new Message.Check(8, player.getUniqueId(), viewer, "Viewer", who));
      assertEquals(
          new Message.CheckResult(8, passing.passing().contains(player.getUniqueId())),
          network.sent(Message.CheckResult.class).getLast());
    }
    return String.join(
        " ",
        passing.passing().stream().map(id -> server.getPlayer(id).getName()).sorted().toList());
  }

  /** {@code tt} belongs to Towny, which is not here. */
  @ParameterizedTest
  @CsvSource({
    "'', Al Ann",
    "permduels.join;, Ann",
    "permduels.watch;, ''",
    "tt, ''",
    "permduels.join;tt, ''",
    "nobodyknowsthis, ''",
    "permduels.join;zz;, ''",
    "w, ''",
    "r50, ''",
    "wgr, ''",
    "n, ''",
    "srv;, ''",
    "srvhere;, ''",
    "permduels.join;n, ''",
  })
  void aFilterIsAnsweredForAViewerWhoIsNotHere(String who, String expected) {
    assertEquals(expected, passing(ELSEWHERE, who));
    verify(logger, never()).warn(ArgumentMatchers.anyString());
  }

  @Test
  void aViewerWhoIsHereIsNotLeftOutByTheServer() {
    assertEquals("Al Ann", passing(ann.getUniqueId(), ""));
  }

  @Test
  void nobodyPassesAFilterThatIsTooLong() {
    var longest = "permduels.join;" + " ".repeat(241);
    assertEquals(256, longest.length());

    assertEquals("Ann", passing(ELSEWHERE, longest));
    assertEquals("", passing(ELSEWHERE, longest + " "));
  }

  @Test
  void theRestOfAFilterIsNotReadOnceNobodyIsLeft() {
    var asked = new AtomicInteger();
    heads.registerFilter(
        new CacheFilter(Pattern.compile("q"), "Counting") {
          @Override
          public CacheFilter reConstruct(String text) {
            return this;
          }

          @Override
          public List<Player> filter(Viewer viewer) {
            asked.incrementAndGet();
            return List.of(ann, al);
          }
        });

    network.receive(ann, new Message.Query(7, ELSEWHERE, "Viewer", "qpermduels.watch;qqqq"));

    assertEquals(1, asked.get());
  }

  @Test
  void aVanishedPlayerNeverPasses() {
    vanished.add(ann);

    assertEquals("Al", passing(ELSEWHERE, ""));
    assertEquals("", passing(ELSEWHERE, "permduels.join;"));
  }
}

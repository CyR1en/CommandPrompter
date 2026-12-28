package dev.cyr1en.promptpaper.screen.dialog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import java.util.List;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TabCompletionServiceTest extends MockBukkitTest {

  @Test
  void unfinishedTokenIsTheTextAfterTheLastWhitespace() {
    assertEquals("minecraft:", TabCompletionService.unfinishedToken("give @p minecraft:"));
    assertEquals("", TabCompletionService.unfinishedToken("give @p "));
    assertEquals("give", TabCompletionService.unfinishedToken("give"));
  }

  @Test
  void suggestionsForAGluedPromptAreReturnedWithoutTheTextBeforeIt() {
    server
        .getCommandMap()
        .register(
            "test",
            new Command("give") {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                return true;
              }

              @Override
              public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
                // Whole-token suggestions, as the server gives for the last argument.
                return List.of("minecraft:diamond", "Minecraft:Stone", "other:thing", "minecraft:");
              }
            });
    var player = createPlayer();
    var service = new TabCompletionService();

    assertEquals(List.of("diamond", "Stone"), service.complete(player, "give @p minecraft:"));
    assertEquals(
        List.of("minecraft:diamond", "Minecraft:Stone", "other:thing", "minecraft:"),
        service.complete(player, "give @p "));
  }

  @Test
  void completionsOnlyIncludeSuggestionsOfferedToTheRequestingPlayer() {
    var first = createPlayer();
    var second = createPlayer();
    server
        .getCommandMap()
        .register(
            "test",
            new Command("options") {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                return true;
              }

              @Override
              public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
                return sender == first ? List.of("one", "two", "three") : List.of("two");
              }
            });
    var service = new TabCompletionService();
    assertEquals(List.of("one", "two", "three"), service.complete(first, "options "));
    assertEquals(List.of("two"), service.complete(second, "options "));
  }

  @Test
  void completionContextRequiresBothPlayerAndNonEmptyPartialCommand() {
    var player = mock(Player.class);
    assertTrue(new DialogCompletionContext(player, "/cmd ").hasCompletions());
    assertFalse(new DialogCompletionContext(null, "/cmd ").hasCompletions());
    assertFalse(new DialogCompletionContext(player, "").hasCompletions());
    assertFalse(new DialogCompletionContext(player, null).hasCompletions());
    assertFalse(new DialogCompletionContext(null, null).hasCompletions());
  }

  private static Message.CompleteResult suggestions(Message.Complete asked, String... values) {
    return new Message.CompleteResult(asked.request(), List.of(values));
  }

  @Test
  void aLineFromTheProxyIsCompletedByTheProxy() {
    var player = createPlayer();
    network.link(player, "lobby");
    network.answer(Message.Complete.class, asked -> suggestions(asked, "pvp-1", "PVP-2", "lobby"));
    var service = new TabCompletionService();

    var whole = new DialogCompletionContext(player, "server ", CommandOrigin.PROXY);
    assertEquals(List.of("pvp-1", "PVP-2", "lobby"), service.complete(network, whole).join());
    var glued = new DialogCompletionContext(player, "server pvp-", CommandOrigin.PROXY);
    assertEquals(List.of("1", "2"), service.complete(network, glued).join());
    assertEquals(
        List.of("server ", "server pvp-"),
        network.sent(Message.Complete.class).stream().map(Message.Complete::line).toList());
  }

  @Test
  void aSilentProxySuggestsNothing() {
    var player = createPlayer();
    network.link(player, "lobby");
    var context = new DialogCompletionContext(player, "server ", CommandOrigin.PROXY);
    var found = new TabCompletionService().complete(network, context);

    assertFalse(found.isDone());
    network.waiting.getFirst().silence();
    assertEquals(List.of(), found.join());
  }

  @ParameterizedTest
  @EnumSource(
      value = CommandOrigin.class,
      names = {"SERVER", "DELEGATE"})
  void anyOtherLineIsCompletedHereAtOnce(CommandOrigin origin) {
    var player = createPlayer();
    network.link(player, "lobby");
    var context = new DialogCompletionContext(player, "unknown ", origin);

    assertTrue(new TabCompletionService().complete(network, context).isDone());
    assertEquals(List.of(), network.sent);
  }
}

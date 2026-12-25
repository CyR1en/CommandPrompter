package dev.cyr1en.promptpaper.screen.dialog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import dev.cyr1en.promptpaper.MockBukkitTest;
import java.util.List;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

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
}

package dev.cyr1en.promptpaper.screen.dialog;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.cyr1en.promptpaper.MockBukkitTest;
import java.util.List;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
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
}

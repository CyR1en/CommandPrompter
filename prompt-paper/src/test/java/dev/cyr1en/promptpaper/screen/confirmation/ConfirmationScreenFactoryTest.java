package dev.cyr1en.promptpaper.screen.confirmation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.mock;

import dev.cyr1en.promptcore.ConfirmationMode;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.factory.MaterialMapper;
import dev.cyr1en.promptpaper.preset.ConfirmationPrompt;
import dev.cyr1en.promptui.util.BedrockUtil;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The order of the views a confirmation tries. Bedrock clients cannot click the chat view's
 * buttons, so a chat-mode confirmation shows them the inventory GUI first.
 */
class ConfirmationScreenFactoryTest extends MockBukkitTest {

  private final ConfirmationView dialog = mock(ConfirmationView.class);
  private final ConfirmationView gui = mock(ConfirmationView.class);
  private final ConfirmationView chat = mock(ConfirmationView.class);

  @AfterEach
  void resetBedrock() {
    BedrockUtil.reset();
  }

  @Test
  void javaPlayersKeepTheConfiguredChain() {
    assertEquals(
        List.of(dialog, gui, chat),
        ConfirmationScreenFactory.fallbackChain(ConfirmationMode.DIALOG, false, dialog, gui, chat));
    assertEquals(
        List.of(gui, chat),
        ConfirmationScreenFactory.fallbackChain(ConfirmationMode.GUI, false, dialog, gui, chat));
    assertEquals(
        List.of(chat),
        ConfirmationScreenFactory.fallbackChain(ConfirmationMode.CHAT, false, dialog, gui, chat));
  }

  @Test
  void bedrockPlayersGetTheGuiBeforeChatInEveryMode() {
    assertEquals(
        List.of(gui, chat),
        ConfirmationScreenFactory.fallbackChain(ConfirmationMode.CHAT, true, dialog, gui, chat));
    assertEquals(
        List.of(gui, chat),
        ConfirmationScreenFactory.fallbackChain(ConfirmationMode.GUI, true, dialog, gui, chat));
    assertEquals(
        List.of(dialog, gui, chat),
        ConfirmationScreenFactory.fallbackChain(ConfirmationMode.DIALOG, true, dialog, gui, chat));
  }

  @Test
  void aChatModeConfirmationOpensTheGuiForABedrockPlayer() throws Exception {
    var bedrock = createPlayer();
    var java = createPlayer();
    BedrockUtil.setBedrockChecker(bedrock.getUniqueId()::equals);

    var bedrockChain = chainOf(create(bedrock));
    assertEquals(2, bedrockChain.size(), bedrockChain.toString());
    assertInstanceOf(ConfirmationGuiView.class, bedrockChain.get(0));
    assertInstanceOf(ConfirmationChatView.class, bedrockChain.get(1));

    var javaChain = chainOf(create(java));
    assertEquals(1, javaChain.size(), javaChain.toString());
    assertInstanceOf(ConfirmationChatView.class, javaChain.get(0));
  }

  private ConfirmationPromptScreen create(org.bukkit.entity.Player player) {
    var confirmation =
        new ConfirmationPrompt(
            "confirmation",
            "delete",
            ConfirmationMode.CHAT,
            null,
            "Delete it?",
            null,
            null,
            false,
            null,
            true,
            null,
            null);
    return ConfirmationScreenFactory.create(
        plugin, new MaterialMapper(pluginLogger), player, confirmation);
  }

  @SuppressWarnings("unchecked")
  private static List<ConfirmationView> chainOf(ConfirmationPromptScreen screen) throws Exception {
    var field = ConfirmationPromptScreen.class.getDeclaredField("fallbackChain");
    field.setAccessible(true);
    return (List<ConfirmationView>) field.get(screen);
  }
}

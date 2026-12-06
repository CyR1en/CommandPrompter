package dev.cyr1en.promptpaper.screen.confirmation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.ConfirmationMode;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.sub.ConfirmationScreenConfig;
import dev.cyr1en.promptpaper.config.sub.ConfirmationScreenConfig.ConfirmationItem;
import dev.cyr1en.promptpaper.factory.MaterialMapper;
import dev.cyr1en.promptpaper.preset.ConfirmationPrompt;
import dev.cyr1en.promptui.util.BedrockUtil;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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

  @Test
  void configFallbacksExpandAndPresetPresentationRemainsAsReceived() throws Exception {
    var player = createPlayer();
    var papi = mockPapi();
    when(papi.setPlaceholder(any(), anyString()))
        .thenAnswer(call -> "expanded " + call.getArgument(1));
    when(promptConfig.confirmationConfig())
        .thenReturn(
            new ConfirmationScreenConfig(
                ConfirmationMode.DIALOG,
                "%cfg_title%",
                new ConfirmationItem("LIME_WOOL", "%cfg_confirm_item%", 11),
                new ConfirmationItem("RED_WOOL", "%cfg_cancel_item%", 15),
                new ConfirmationItem("PAPER", "%cfg_info_item%", 13),
                "%cfg_confirm_label%",
                "%cfg_cancel_label%",
                null));
    var mapper = new MaterialMapper(pluginLogger);
    var defaults =
        new ConfirmationPrompt(
            "confirmation",
            "defaults",
            ConfirmationMode.DIALOG,
            null,
            "%prompt%",
            null,
            null,
            false,
            null,
            true,
            null,
            null);
    var views = chainOf(ConfirmationScreenFactory.create(plugin, mapper, player, defaults));
    var dialogView = views.get(0);
    assertEquals(Component.text("expanded %cfg_title%"), field(dialogView, "title"));
    assertEquals(Component.text("expanded %cfg_confirm_label%"), field(dialogView, "confirmLabel"));
    assertEquals(Component.text("expanded %cfg_cancel_label%"), field(dialogView, "declineLabel"));
    var guiConfig = (ConfirmationGuiConfig) field(views.get(1), "config");
    var plain = PlainTextComponentSerializer.plainText();
    assertEquals(
        "expanded %cfg_confirm_item%",
        plain.serialize(guiConfig.confirmItem().getItemMeta().displayName()));
    assertEquals(
        "expanded %cfg_cancel_item%",
        plain.serialize(guiConfig.declineItem().getItemMeta().displayName()));
    assertEquals(
        "expanded %cfg_info_item%",
        plain.serialize(guiConfig.infoItem().getItemMeta().displayName()));
    verify(papi).setPlaceholder(player, "%cfg_title%");

    var preset =
        new ConfirmationPrompt(
            "confirmation",
            "preset",
            ConfirmationMode.DIALOG,
            "%preset_title%",
            "%prompt%",
            "%preset_confirm%",
            "%preset_cancel%",
            false,
            null,
            true,
            null,
            null);
    var override =
        chainOf(ConfirmationScreenFactory.create(plugin, mapper, player, preset)).getFirst();
    assertEquals(Component.text("%preset_title%"), field(override, "title"));
    assertEquals(Component.text("%prompt%"), field(override, "body"));
    assertEquals(Component.text("%preset_confirm%"), field(override, "confirmLabel"));
    assertEquals(Component.text("%preset_cancel%"), field(override, "declineLabel"));
    verify(papi, never()).setPlaceholder(player, "%preset_title%");
    verify(papi, never()).setPlaceholder(player, "%preset_confirm%");
    verify(papi, never()).setPlaceholder(player, "%preset_cancel%");
    verify(papi, never()).setPlaceholder(player, "%prompt%");
  }

  private static Object field(Object object, String name) throws Exception {
    var field = object.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field.get(object);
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

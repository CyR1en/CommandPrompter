package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptui.AnvilInputScreen;
import dev.cyr1en.promptui.ScreenProvider;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.util.BedrockUtil;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.geysermc.floodgate.api.FloodgateApi;
import org.geysermc.floodgate.api.InstanceHolder;
import org.geysermc.geyser.api.GeyserApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class BedrockAnvilIntegrationTest extends MockBukkitTest {

  @BeforeEach
  @AfterEach
  void resetBedrock() throws Exception {
    BedrockUtil.reset();
    try {
      org.geysermc.api.Geyser.set(null);
    } catch (Throwable ignored) {
    }
    resetFloodgateInstance();
  }

  private static void resetFloodgateInstance() throws Exception {
    for (var name :
        new String[] {
          "api",
          "playerLink",
          "eventBus",
          "injector",
          "packetHandlers",
          "handshakeHandlers",
          "storedKey"
        }) {
      var field = InstanceHolder.class.getDeclaredField(name);
      field.setAccessible(true);
      field.set(null, null);
    }
  }

  @Test
  void bedrockPlayerDetectionInMockBukkitEnvironment() {
    var player = createPlayer();
    // In MockBukkit without Geyser, player is not detected as Bedrock
    assertFalse(BedrockUtil.isBedrockPlayer(player));
    assertFalse(BedrockUtil.isGeyserInstalled());

    // When mocked as Bedrock
    BedrockUtil.setBedrockChecker(uuid -> uuid.equals(player.getUniqueId()));
    assertTrue(BedrockUtil.isBedrockPlayer(player));
  }

  @Test
  void anvilScreenWorksForBedrockPlayer() {
    var player = createPlayer();
    BedrockUtil.setBedrockChecker(uuid -> uuid.equals(player.getUniqueId()));
    assertTrue(BedrockUtil.isBedrockPlayer(player));

    var mockProvider = mock(ScreenProvider.class);
    var mockAnvil = mock(AnvilInputScreen.class);
    when(mockProvider.createAnvil(any(CommandPrompter.class), any(), anyString()))
        .thenReturn(mockAnvil);

    var screen =
        new AnvilPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.AnvilPrompt(
                "anvil",
                "bedrock-test",
                "Anvil Title",
                "Prompt message",
                new dev.cyr1en.promptpaper.preset.AnvilButton(true, "", "PAPER", "", 0),
                new dev.cyr1en.promptpaper.preset.AnvilButton(true, "", "PAPER", "", 0),
                true),
            List.of(mockProvider));

    screen.open();
    assertTrue(screen.isOpen());
    verify(mockAnvil).open();

    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.handleResult(ScreenResult.answer("bedrock_input"));

    assertNotNull(resultRef.get());
    assertEquals("bedrock_input", resultRef.get().answer());
    assertFalse(resultRef.get().cancelled());
  }

  @Test
  void bedrockAnvilUsesOneRenameableInputInsteadOfAnInvalidItemCombination() {
    var player = createPlayer();
    BedrockUtil.setBedrockChecker(player.getUniqueId()::equals);
    when(promptConfig.anvilResultItem()).thenReturn("PAPER");
    when(promptConfig.resultItemCustomModelData()).thenReturn(12);
    var prompt =
        new dev.cyr1en.promptpaper.preset.AnvilPrompt(
            "anvil",
            "test_anvil_empty",
            "Test Anvil Empty",
            "",
            new dev.cyr1en.promptpaper.preset.AnvilButton(true, "Cancel", "BARRIER", "", 0),
            new dev.cyr1en.promptpaper.preset.AnvilButton(true, "Confirm", "PAPER", "", 0),
            false);
    var screen = new AnvilPromptScreen(plugin, player, prompt, List.of());

    var settings = screen.buildConfig(promptConfig);

    assertEquals("PAPER", settings.get("anvilItem"), "Bedrock must rename the submit item");
    assertEquals("12", settings.get("itemCustomModelData"));
    assertEquals("true", settings.get("enableFirstItem"));
    assertEquals(
        "false",
        settings.get("enableCancelItem"),
        "An unrelated material item prevents Bedrock from producing a clickable result");
    assertEquals("", settings.get("promptMessage"));
  }

  @Test
  void simulatedGeyserDetection() {
    var player = createPlayer();
    var otherPlayer = createPlayer();

    MockBukkit.createMockPlugin("Geyser-Spigot");

    GeyserApi mockGeyser =
        (GeyserApi)
            Proxy.newProxyInstance(
                GeyserApi.class.getClassLoader(),
                new Class<?>[] {GeyserApi.class},
                (proxy, method, args) -> {
                  if ("isBedrockPlayer".equals(method.getName()) && args.length == 1) {
                    return player.getUniqueId().equals(args[0]);
                  }
                  return null;
                });
    org.geysermc.api.Geyser.set(mockGeyser);

    assertTrue(BedrockUtil.isGeyserInstalled());
    assertTrue(BedrockUtil.isBedrockPlayer(player));
    assertFalse(BedrockUtil.isBedrockPlayer(otherPlayer));
  }

  @Test
  void simulatedFloodgateDetection() throws Exception {
    var player = createPlayer();
    var otherPlayer = createPlayer();

    MockBukkit.createMockPlugin("floodgate");

    var floodgate = mock(FloodgateApi.class);
    when(floodgate.isFloodgatePlayer(any(UUID.class)))
        .thenAnswer(invocation -> player.getUniqueId().equals(invocation.getArgument(0)));
    assertTrue(InstanceHolder.set(floodgate, null, null, null, null, null, UUID.randomUUID()));

    assertTrue(BedrockUtil.isBedrockPlayer(player));
    assertFalse(BedrockUtil.isBedrockPlayer(otherPlayer));
  }
}

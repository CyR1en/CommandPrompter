package dev.cyr1en.promptpaper.listener;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.TitleConfig;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.SignPrompt;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.SignPromptScreen;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptui.ScreenProvider;
import dev.cyr1en.promptui.SignInputScreen;
import io.papermc.paper.event.packet.UncheckedSignChangeEvent;
import io.papermc.paper.math.BlockPosition;
import io.papermc.paper.math.Position;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.block.sign.Side;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.ServerMock;

/**
 * Opens sign prompts through the real {@link ScreenManager}, fires sign changes at the plugin
 * manager and reads the command that is dispatched.
 */
class PromptInputListenerTest extends MockBukkitTest {

  private PromptEngine engine;
  private ScreenManager screenManager;
  private SignPlayer player;
  private List<String> dispatched;

  /** Records the virtual signs that open, which MockBukkit does not know. */
  private static final class SignPlayer extends TestPlayerMock {
    private final List<BlockPosition> signs = new ArrayList<>();
    private RuntimeException refusal;

    private SignPlayer(ServerMock server) {
      super(server, "Signer");
    }

    @Override
    public void openVirtualSign(Position position, Side side) {
      if (refusal != null) throw refusal;
      signs.add(position.toBlock());
    }
  }

  @BeforeEach
  void wire() {
    when(plugin.getSLF4JLogger()).thenReturn(mock(org.slf4j.Logger.class));
    when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("", ScreenType.CHAT, "s", ScreenType.SIGN));
    when(promptConfig.inputFieldLocation()).thenReturn("bottom");
    when(promptConfig.signMaterial()).thenReturn("OAK_SIGN");
    engine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    screenManager = new ScreenManager(plugin, engine, new PromptFactory(plugin), scheduler);
    when(plugin.getScreenManager()).thenReturn(screenManager);
    server.getPluginManager().registerEvents(new PromptInputListener(screenManager), plugin);
    player = new SignPlayer(server);
    server.addPlayer(player);
    dispatched = new CopyOnWriteArrayList<>();
    server
        .getCommandMap()
        .register(
            "test",
            new Command("greet") {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                dispatched.add(label + " " + String.join(" ", args));
                return true;
              }
            });
  }

  private void preset(SignPrompt prompt) {
    var registry = mock(PresetRegistry.class);
    when(plugin.getPresetRegistry()).thenReturn(registry);
    when(registry.getSnapshot())
        .thenReturn(
            new PresetSnapshot(Map.of(prompt.id(), prompt), Map.of(), Map.of(), Map.of(), 1));
    when(registry.getPrompt(prompt.id())).thenReturn(Optional.of(prompt));
  }

  private UncheckedSignChangeEvent change(BlockPosition position, String... lines) {
    var event =
        new UncheckedSignChangeEvent(
            player,
            position,
            Side.FRONT,
            Stream.of(lines).<Component>map(Component::text).toList());
    server.getPluginManager().callEvent(event);
    performTicks(5);
    return event;
  }

  @Test
  void answerOnASignRunsTheCommand() {
    screenManager.startSession(player, "greet <s:Name?>");
    assertEquals(1, player.signs.size());

    var event = change(player.signs.getFirst(), "Name?", "", "", "Alex");

    assertTrue(event.isCancelled(), "the server must not edit a real sign");
    assertEquals(List.of("greet Alex"), dispatched);
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void titledSignIsAnsweredBehindItsTitle() {
    preset(
        new SignPrompt(
            "sign", "named", "Name?", List.of(), true, new TitleConfig("Welcome", "", 10)));
    screenManager.startSession(player, "greet <@named>");
    assertTrue(player.signs.isEmpty(), "the title shows first");
    performTicks(10);

    var event = change(player.signs.getFirst(), "Name?", "", "", "Alex");

    assertTrue(event.isCancelled());
    assertEquals(List.of("greet Alex"), dispatched);
  }

  @Test
  void presetWithLabelledFieldsJoinsTheirValues() {
    preset(new SignPrompt("sign", "form", "First:{br}Last:{br}Age:", List.of(), true));
    screenManager.startSession(player, "greet <@form>");

    change(player.signs.getFirst(), "First:Ada", "Last: Lovelace", "Age:36", "");

    assertEquals(List.of("greet Ada Lovelace 36"), dispatched);
  }

  @Test
  void colouredDefaultLineIsNotReadAsPartOfTheAnswer() {
    preset(new SignPrompt("sign", "lined", "Name?", List.of("§aYour name", ""), false));
    screenManager.startSession(player, "greet <@lined>");

    // The server strips the colour code before the event.
    change(player.signs.getFirst(), "Your name", "Alex", "", "");

    assertEquals(List.of("greet Alex"), dispatched);
  }

  @Test
  void changeAfterThePromptWasCancelledDoesNothing() {
    screenManager.startSession(player, "greet <s:Name?>");
    screenManager.cancelAll(player);

    var event = change(player.signs.getFirst(), "Name?", "", "", "Alex");

    assertFalse(event.isCancelled());
    assertTrue(dispatched.isEmpty(), () -> "dispatched: " + dispatched);
  }

  @Test
  void changeAtAnotherPositionIsLeftToTheServer() {
    screenManager.startSession(player, "greet <s:Name?>");
    var sign = player.signs.getFirst();

    var other = change(sign.offset(0, 1, 0).toBlock(), "real", "sign", "", "text");

    assertFalse(other.isCancelled());
    assertTrue(dispatched.isEmpty());
    change(sign, "Name?", "", "", "Alex");
    assertEquals(List.of("greet Alex"), dispatched, "the prompt must still be waiting");
  }

  @Test
  void signChangesOfAPlayerWithoutASignPromptAreLeftToTheServer() {
    assertFalse(change(Position.block(1, 64, 1), "a", "b", "c", "d").isCancelled());

    screenManager.startSession(player, "greet <Name?>");

    assertFalse(change(Position.block(1, 64, 1), "a", "b", "c", "d").isCancelled());
    assertTrue(dispatched.isEmpty());
  }

  @Test
  void promptIsAnsweredWhenAnotherPluginCancelsAndOthersDoNotSeeItsText() {
    var seen = new ArrayList<String>();
    var other = org.mockbukkit.mockbukkit.MockBukkit.createMockPlugin();
    server
        .getPluginManager()
        .registerEvent(
            UncheckedSignChangeEvent.class,
            new Listener() {},
            EventPriority.LOWEST,
            (listener, event) -> ((UncheckedSignChangeEvent) event).setCancelled(true),
            other);
    server
        .getPluginManager()
        .registerEvents(
            new Listener() {
              @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
              public void onChange(UncheckedSignChangeEvent event) {
                seen.add(event.lines().toString());
              }
            },
            other);
    screenManager.startSession(player, "greet <s:Name?>");

    change(player.signs.getFirst(), "Name?", "", "", "Alex");

    assertEquals(List.of("greet Alex"), dispatched);
    assertTrue(seen.isEmpty(), () -> "seen: " + seen);
  }

  @Test
  void signPromptRegistersNoListener() {
    int before = HandlerList.getRegisteredListeners(plugin).size();

    screenManager.startSession(player, "greet <s:Name?>");

    assertEquals(1, player.signs.size());
    assertEquals(before, HandlerList.getRegisteredListeners(plugin).size());
  }

  @Test
  void signThatCannotOpenFallsBackToChat() {
    player.refusal = new IllegalStateException("no editor");

    screenManager.startSession(player, "greet <s:Name?>");
    assertTrue(screenManager.hasChatScreen(player));
    screenManager.handleChatInput(player, "Alex");
    performTicks(5);

    assertEquals(List.of("greet Alex"), dispatched);
  }

  @Test
  void oldSignInputAsksTheProviderAndTheNewOneDoesNot() {
    var provider = mock(ScreenProvider.class);
    var providerSign = mock(SignInputScreen.class);
    when(provider.createSign(any(), any(), any())).thenReturn(providerSign);
    var prompt = new SignPrompt("sign", "named", "Name?", List.of(), true);

    new SignPromptScreen(plugin, player, prompt, List.of(provider)).open();
    verifyNoInteractions(provider);
    assertEquals(1, player.signs.size());

    when(promptConfig.useOldSignInput()).thenReturn(true);
    new SignPromptScreen(plugin, player, prompt, List.of(provider)).open();
    verify(providerSign).open();
    assertEquals(1, player.signs.size(), "the old input must not open the new sign");
  }

  @Test
  void deathEndsASignPromptWhoseChangeTheServerWouldDrop() {
    screenManager.startSession(player, "greet <s:Name?>");
    var death = mock(PlayerDeathEvent.class);
    when(death.getPlayer()).thenReturn(player);
    when(death.getHandlers()).thenReturn(PlayerDeathEvent.getHandlerList());

    server.getPluginManager().callEvent(death);
    performTicks(5);

    assertFalse(engine.hasActiveSession(player));
    assertTrue(dispatched.isEmpty());
  }

  @Test
  void worldChangeEndsASignPromptButNotAChatPrompt() {
    var left = server.addSimpleWorld("left");
    screenManager.startSession(player, "greet <s:Name?>");
    server.getPluginManager().callEvent(new PlayerChangedWorldEvent(player, left));
    performTicks(5);
    assertFalse(engine.hasActiveSession(player));

    screenManager.startSession(player, "greet <Name?>");
    server.getPluginManager().callEvent(new PlayerChangedWorldEvent(player, left));
    performTicks(5);
    screenManager.handleChatInput(player, "Alex");
    performTicks(5);
    assertEquals(List.of("greet Alex"), dispatched);
  }

  /** Folia moves a player to another world without a PlayerChangedWorldEvent. */
  @Test
  void worldChangeWithoutAnEventEndsASignPrompt() {
    screenManager.startSession(player, "greet <s:Name?>");

    player.setLocation(new Location(server.addSimpleWorld("elsewhere"), 500, 64, 500));
    performTicks(40);

    assertFalse(engine.hasActiveSession(player));
    assertTrue(dispatched.isEmpty());
  }

  @Test
  void signPromptWaitsWhileItsChunkIsLoadedAndEndsWhenItIsNot() {
    screenManager.startSession(player, "greet <s:Name?>");
    var sign = player.signs.getFirst();
    int x = sign.blockX() >> 4;
    int z = sign.blockZ() >> 4;
    player.getWorld().loadChunk(x, z);

    performTicks(1200);
    assertTrue(engine.hasActiveSession(player), "the player may still answer");

    player.getWorld().unloadChunk(x, z);
    performTicks(40);
    assertFalse(engine.hasActiveSession(player));
  }
}

package dev.cyr1en.promptpaper.listener;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.ItemOutputFormat;
import dev.cyr1en.promptcore.ItemSource;
import dev.cyr1en.promptcore.TitleConfig;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.preset.ItemPrompt;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.SignPrompt;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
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
import org.bukkit.Material;
import org.bukkit.block.sign.Side;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.ServerMock;

/**
 * Opens prompts through the real {@link ScreenManager}, fires the server's events at the plugin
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
        .thenReturn(
            Map.of(
                "", ScreenType.CHAT,
                "s", ScreenType.SIGN,
                "i", ScreenType.ITEM,
                "c", ScreenType.CONFIRMATION));
    when(promptConfig.inputFieldLocation()).thenReturn("bottom");
    when(promptConfig.signMaterial()).thenReturn("OAK_SIGN");
    engine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    screenManager = new ScreenManager(plugin, engine, new PromptFactory(plugin), scheduler);
    registerPromptHandlers(screenManager);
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

  private static InventoryView view(Player viewer) {
    return viewer.getOpenInventory();
  }

  private InventoryClickEvent click(InventoryView view, int slot, ClickType type) {
    var event =
        new InventoryClickEvent(
            view, InventoryType.SlotType.CONTAINER, slot, type, InventoryAction.PICKUP_ALL);
    server.getPluginManager().callEvent(event);
    performTicks(5);
    return event;
  }

  private Player itemHolder(String name, Material material) {
    var holder = createPlayer(name);
    holder.getInventory().setItem(0, new ItemStack(material, 3));
    return holder;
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
  void signPromptWaitsForAChunkThatIsStillLoading() {
    screenManager.startSession(player, "greet <s:Name?>");
    var sign = player.signs.getFirst();
    assertFalse(player.getWorld().isChunkLoaded(sign.blockX() >> 4, sign.blockZ() >> 4));

    performTicks(60);

    assertTrue(engine.hasActiveSession(player));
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

  /** A teleport within the world can unload the chunk before the screen first checks it. */
  @Test
  void signPromptEndsWhenItsChunkIsGoneAtTheFirstCheck() {
    var world = player.getWorld();
    for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) world.loadChunk(x, z);
    screenManager.startSession(player, "greet <s:Name?>");
    var sign = player.signs.getFirst();
    assertTrue(world.isChunkLoaded(sign.blockX() >> 4, sign.blockZ() >> 4));

    world.unloadChunk(sign.blockX() >> 4, sign.blockZ() >> 4);
    performTicks(40);

    assertFalse(engine.hasActiveSession(player));
  }

  /**
   * On Folia the client can send its half-typed lines from the new world before the screen has
   * noticed the move. The server reports them for the block at that position in the new world.
   */
  @Test
  void changeFromAnotherWorldIsNotTheAnswer() {
    screenManager.startSession(player, "greet <s:Name?>");
    var sign = player.signs.getFirst();

    player.setLocation(new Location(server.addSimpleWorld("elsewhere"), 0, 64, 0));
    var event = change(sign, "Name?", "", "", "Al");

    assertFalse(event.isCancelled(), "a sign at that position in the new world is not ours");
    performTicks(40);
    assertTrue(dispatched.isEmpty(), () -> "dispatched: " + dispatched);
    assertFalse(engine.hasActiveSession(player));
  }

  /** Slot 27 of the item prompt shows the player's first hotbar slot. */
  @Test
  void titledItemPromptIsAnsweredBehindItsTitle() {
    var holder = itemHolder("Holder", Material.DIAMOND);
    var registry = mock(PresetRegistry.class);
    var prompt =
        new ItemPrompt(
            "item",
            "titled",
            "Pick",
            ItemSource.INVENTORY,
            ItemOutputFormat.KEY,
            null,
            null,
            false,
            new TitleConfig("Welcome", "", 10),
            null);
    when(plugin.getPresetRegistry()).thenReturn(registry);
    when(registry.getSnapshot())
        .thenReturn(new PresetSnapshot(Map.of("titled", prompt), Map.of(), Map.of(), Map.of(), 1));
    when(registry.getPrompt("titled")).thenReturn(Optional.of(prompt));
    screenManager.startSession(holder, "greet <@titled>");
    performTicks(10);

    var event = click(view(holder), 27, ClickType.LEFT);

    assertTrue(event.isCancelled());
    assertEquals(List.of("greet minecraft:diamond"), dispatched);
  }

  /** Other code can put the inventory back on screen after the prompt has ended. */
  @ParameterizedTest
  @CsvSource({"<i:Pick>, 27", "<c:Sure? -mode:gui>, 11"})
  void inventoryOfAnEndedPromptStillKeepsItsItems(String tag, int answerSlot) {
    var holder = itemHolder("Holder", Material.DIAMOND_BLOCK);
    screenManager.startSession(holder, "greet " + tag);
    performTicks(1);
    var inventory = view(holder).getTopInventory();
    screenManager.cancelAll(holder);
    performTicks(2);
    assertFalse(engine.hasActiveSession(holder));
    assertNotEquals(inventory, view(holder).getTopInventory());
    holder.openInventory(inventory);

    for (var type : ClickType.values()) {
      assertTrue(click(view(holder), answerSlot, type).isCancelled(), "top " + type);
      assertTrue(click(view(holder), inventory.getSize(), type).isCancelled(), "bottom " + type);
    }
    var drag =
        new InventoryDragEvent(
            view(holder),
            new ItemStack(Material.DIRT),
            new ItemStack(Material.DIRT),
            false,
            Map.of(0, new ItemStack(Material.DIRT)));
    server.getPluginManager().callEvent(drag);
    assertTrue(drag.isCancelled());
    assertTrue(dispatched.isEmpty(), () -> "dispatched: " + dispatched);
  }

  /** The prompt reads a click that another plugin cancelled, and cancels one that it allowed. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anotherPluginDecidesNeitherTheAnswerNorTheGuard(boolean cancelled) {
    server
        .getPluginManager()
        .registerEvent(
            InventoryClickEvent.class,
            new Listener() {},
            EventPriority.HIGH,
            (listener, event) -> ((InventoryClickEvent) event).setCancelled(cancelled),
            org.mockbukkit.mockbukkit.MockBukkit.createMockPlugin());
    var holder = itemHolder("Holder", Material.DIAMOND);
    screenManager.startSession(holder, "greet <i:Pick>");

    var event = click(view(holder), 27, ClickType.LEFT);

    assertTrue(event.isCancelled());
    assertEquals(List.of("greet minecraft:diamond"), dispatched);
  }

  @Test
  void clicksInAnInventoryThatIsNoPromptAreLeftToTheServer() {
    var holder = itemHolder("Holder", Material.DIAMOND);
    screenManager.startSession(holder, "greet <i:Pick>");
    screenManager.cancelAll(holder);
    holder.openInventory(server.createInventory(null, 27));

    assertFalse(click(view(holder), 0, ClickType.LEFT).isCancelled());
  }

  /**
   * On Folia only a block's own region may read it, and a player can close a chest from another.
   */
  @Test
  void inventoryOfABlockIsNotAskedForItsHolder() {
    var chest = mock(Inventory.class);
    when(chest.getLocation()).thenReturn(new Location(null, 1, 2, 3));
    var view = mock(InventoryView.class);
    when(view.getTopInventory()).thenReturn(chest);
    when(view.getPlayer()).thenReturn(player);

    server
        .getPluginManager()
        .callEvent(new InventoryCloseEvent(view, InventoryCloseEvent.Reason.CANT_USE));

    verify(chest, never()).getHolder(anyBoolean());
    verify(chest, never()).getHolder();
  }

  @Test
  void promptsOfTwoPlayersDoNotReachEachOther() {
    var first = itemHolder("First", Material.DIAMOND);
    var second = itemHolder("Second", Material.EMERALD);
    screenManager.startSession(first, "greet <i:Pick>");
    screenManager.startSession(second, "greet <i:Pick>");

    click(view(first), 27, ClickType.LEFT);

    assertEquals(List.of("greet minecraft:diamond"), dispatched);
    assertFalse(engine.hasActiveSession(first));
    assertTrue(engine.hasActiveSession(second), "the second player's prompt must still wait");

    second.closeInventory();
    performTicks(5);
    assertFalse(engine.hasActiveSession(second));
    assertEquals(List.of("greet minecraft:diamond"), dispatched);
  }

  @Test
  void confirmationsOfTwoPlayersDoNotReachEachOther() {
    var first = createPlayer("First");
    var second = createPlayer("Second");
    screenManager.startSession(first, "greet one <c:Sure? -mode:gui>");
    screenManager.startSession(second, "greet two <c:Sure? -mode:gui>");
    performTicks(1);

    click(view(first), 11, ClickType.LEFT);

    assertEquals(List.of("greet one"), dispatched);
    assertTrue(engine.hasActiveSession(second), "the second player's prompt must still wait");

    click(view(second), 15, ClickType.LEFT);
    assertFalse(engine.hasActiveSession(second));
    assertEquals(List.of("greet one"), dispatched);
  }

  /** A second viewer takes no part in the prompt, so nothing they do answers or ends it. */
  @Test
  void anotherViewerOfThePromptInventoryDoesNotAnswerOrEndIt() {
    var first = itemHolder("First", Material.DIAMOND);
    var viewer = createPlayer("Viewer");
    screenManager.startSession(first, "greet <i:Pick>");
    viewer.openInventory(view(first).getTopInventory());

    click(view(viewer), 27, ClickType.LEFT);
    viewer.closeInventory();
    performTicks(5);

    assertTrue(dispatched.isEmpty(), () -> "dispatched: " + dispatched);
    assertTrue(engine.hasActiveSession(first));
  }

  @ParameterizedTest
  @ValueSource(strings = {"<i:Pick>", "<c:Sure? -mode:gui>", "<c:Sure? -mode:chat>"})
  void openingAndClosingAPromptRegistersNoListener(String tag) {
    var holder = itemHolder("Holder", Material.DIAMOND);
    int before = registeredHandlers();

    screenManager.startSession(holder, "greet " + tag);
    performTicks(1);
    assertTrue(engine.hasActiveSession(holder));
    assertEquals(before, registeredHandlers(), "while open");

    screenManager.cancelAll(holder);
    performTicks(2);
    assertEquals(before, registeredHandlers(), "after the close");
  }
}

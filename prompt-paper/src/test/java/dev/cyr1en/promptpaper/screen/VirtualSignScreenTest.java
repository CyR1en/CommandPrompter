package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.VirtualSignScreen;
import io.papermc.paper.math.BlockPosition;
import io.papermc.paper.math.Position;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

class VirtualSignScreenTest {

  /** Three blocks behind a player at 4, 64, 8 who looks along positive Z. */
  private static final BlockPosition SIGN = Position.block(4, 64, 5);

  private final JavaPlugin plugin = mock(JavaPlugin.class);
  private final Player player = mock(Player.class);
  private final World world = mock(World.class);
  private final BlockData realBlock = mock(BlockData.class);
  private final EntityScheduler scheduler = mock(EntityScheduler.class);
  private final ArrayDeque<Consumer<ScheduledTask>> playerTasks = new ArrayDeque<>();
  private final List<ScreenResult> results = new ArrayList<>();
  private final List<Throwable> failures = new ArrayList<>();

  @BeforeEach
  void setUp() {
    MockBukkit.mock();
    var server = mock(Server.class);
    when(plugin.getServer()).thenReturn(server);
    when(plugin.getSLF4JLogger()).thenReturn(mock(Logger.class));
    when(server.isOwnedByCurrentRegion(player)).thenReturn(true);
    when(server.isOwnedByCurrentRegion(any(Location.class))).thenReturn(true);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    when(player.getWorld()).thenReturn(world);
    when(player.isOnline()).thenReturn(true);
    when(player.getEyeLocation()).thenReturn(new Location(world, 4.5, 64.6, 8.5, 0, 0));
    when(player.getScheduler()).thenReturn(scheduler);
    when(scheduler.run(eq(plugin), any(), any())).thenAnswer(call -> queue(call.getArgument(1)));
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getMinHeight()).thenReturn(-64);
    when(world.getMaxHeight()).thenReturn(320);
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    var block = mock(Block.class);
    var state = mock(BlockState.class);
    when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(block);
    when(block.getState()).thenReturn(state);
    when(state.getBlockData()).thenReturn(realBlock);
  }

  @AfterEach
  void tearDown() {
    MockBukkit.unmock();
  }

  private ScheduledTask queue(Consumer<ScheduledTask> action) {
    playerTasks.add(action);
    var task = mock(ScheduledTask.class);
    when(task.cancel())
        .thenAnswer(
            ignored -> {
              playerTasks.remove(action);
              return ScheduledTask.CancelledState.CANCELLED_BY_CALLER;
            });
    return task;
  }

  private void runPlayerTasks() {
    while (!playerTasks.isEmpty()) playerTasks.removeFirst().accept(mock(ScheduledTask.class));
  }

  private VirtualSignScreen screen(String... lines) {
    var screen = new VirtualSignScreen(plugin, player, lines);
    screen.onResult(results::add);
    screen.onOpenFailure(failures::add);
    return screen;
  }

  private VirtualSignScreen openScreen(String... lines) {
    var screen = screen(lines);
    screen.open();
    runPlayerTasks();
    assertTrue(screen.isOpen(), () -> "did not open: " + failures);
    return screen;
  }

  private static List<Component> lines(String... lines) {
    return Stream.of(lines).<Component>map(Component::text).toList();
  }

  private void verifyRealBlockRestored() {
    verify(player).sendBlockChange(any(Location.class), same(realBlock));
  }

  @Test
  void openSendsTheBlockThenItsTextThenTheEditorBehindThePlayer() {
    openScreen("Name:", "", "§aRed", "end");

    var sent = inOrder(player);
    var at = new Location(world, 4, 64, 5);
    var block = ArgumentCaptor.forClass(BlockData.class);
    var text = ArgumentCaptor.forClass(TileState.class);
    sent.verify(player).sendBlockChange(eq(at), block.capture());
    sent.verify(player).sendBlockUpdate(eq(at), text.capture());
    sent.verify(player).openVirtualSign(SIGN, Side.FRONT);
    assertEquals(Material.OAK_SIGN, block.getValue().getMaterial());
    assertEquals(
        lines("Name:", "", "§aRed", "end"),
        assertInstanceOf(Sign.class, text.getValue()).getSide(Side.FRONT).lines());
  }

  @ParameterizedTest
  @CsvSource({"400, 319", "-90, -64"})
  void signStaysInsideTheBuildHeight(double eyeY, int signY) {
    when(player.getEyeLocation()).thenReturn(new Location(world, 4.5, eyeY, 8.5, 0, 0));

    openScreen();

    verify(player).openVirtualSign(Position.block(4, signY, 5), Side.FRONT);
  }

  @ParameterizedTest
  @CsvSource({
    "OAK_HANGING_SIGN, OAK_HANGING_SIGN",
    "OAK_WALL_SIGN, OAK_WALL_SIGN",
    "spruce_sign, SPRUCE_SIGN",
    "NOT_A_MATERIAL, OAK_SIGN",
    "STONE, OAK_SIGN",
    "DIAMOND, OAK_SIGN"
  })
  void configuredMaterialFallsBackToOakUnlessItIsASign(String configured, Material expected) {
    var screen = screen();
    screen.configure(Map.of("signMaterial", configured));
    screen.open();
    runPlayerTasks();

    var block = ArgumentCaptor.forClass(BlockData.class);
    var text = ArgumentCaptor.forClass(TileState.class);
    verify(player).sendBlockChange(any(Location.class), block.capture());
    verify(player).sendBlockUpdate(any(), text.capture());
    assertEquals(expected, block.getValue().getMaterial());
    assertEquals(expected, text.getValue().getType(), "the text must be sent for the shown block");
  }

  @Test
  void matchingChangeAnswersOnThePlayersSchedulerKeepingOrderAndBlankLines() {
    var screen = openScreen();

    assertTrue(screen.submit(SIGN, lines("first", "", "third", "")));

    assertTrue(results.isEmpty(), "Answers must run on the player's scheduler");
    runPlayerTasks();
    assertEquals(List.of(ScreenResult.answer("first\n\nthird\n")), results);
    assertFalse(screen.isOpen());
    verifyRealBlockRestored();
    verify(player).closeInventory();
    assertTrue(failures.isEmpty());
  }

  /** The screen ends on a later tick, when another plugin may have opened its menu. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void menuOpenedAfterTheSignStaysOpen(boolean answered) {
    when(player.getOpenInventory()).thenReturn(mock(InventoryView.class));
    var screen = openScreen();

    if (answered) assertTrue(screen.submit(SIGN, lines("answer", "", "", "")));
    else screen.cancel();
    when(player.getOpenInventory()).thenReturn(mock(InventoryView.class));
    runPlayerTasks();

    assertEquals(1, results.size());
    verify(player, never()).closeInventory();
    verifyRealBlockRestored();
  }

  /** The server keeps a menu open behind the sign, though the player no longer sees it. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void menuBehindTheSignIsClosedWithIt(boolean answered) {
    when(player.getOpenInventory()).thenReturn(mock(InventoryView.class));
    var screen = openScreen();

    if (answered) assertTrue(screen.submit(SIGN, lines("answer", "", "", "")));
    else screen.cancel();
    runPlayerTasks();

    verify(player).closeInventory();
  }

  @Test
  void secondMatchingChangeIsTakenButNotSubmitted() {
    var screen = openScreen();

    assertTrue(screen.submit(SIGN, lines("answer", "", "", "")));
    assertTrue(screen.submit(SIGN, lines("again", "", "", "")));

    assertEquals(1, playerTasks.size());
    runPlayerTasks();
    assertEquals(List.of(ScreenResult.answer("answer\n\n\n")), results);
    assertFalse(screen.submit(SIGN, lines("late", "", "", "")), "the prompt has ended");
  }

  @Test
  void changeAtAnotherPositionIsLeftAlone() {
    var screen = openScreen();

    assertFalse(screen.submit(Position.block(4, 65, 5), lines("other", "", "", "")));

    assertTrue(playerTasks.isEmpty());
    assertTrue(screen.isOpen());
  }

  @Test
  void blankSignIsBlankInput() {
    var screen = openScreen();

    screen.submit(SIGN, lines("", " ", "", ""));
    runPlayerTasks();

    assertEquals(List.of(ScreenResult.blankInput()), results);
  }

  @Test
  void linesThePlayerLeftAloneComeBackAsTheyWereShown() {
    // The server strips colour codes and cuts a line at 80 code points before the event.
    var longLine = "§6" + "x".repeat(100);
    var screen = openScreen("§aName §lhere", longLine, "§bKeep", "");

    screen.submit(SIGN, lines("Name here", "x".repeat(78), "Keep this", "typed"));
    runPlayerTasks();

    assertEquals(
        List.of(ScreenResult.answer("§aName §lhere\n" + longLine + "\nKeep this\ntyped")), results);
  }

  @Test
  void refusedAnswerTaskReportsAFailureAndStillTakesTheChange() {
    var screen = openScreen();
    when(scheduler.run(eq(plugin), any(), any())).thenReturn(null);

    assertTrue(screen.submit(SIGN, lines("answer", "", "", "")));

    assertTrue(results.isEmpty());
    assertEquals(1, failures.size());
    assertEquals("Player scheduler returned no sign-finish task", failures.getFirst().getMessage());
    verifyRealBlockRestored();
  }

  @Test
  void screenClosedBeforeItsOpenTaskRunsNeverOpens() {
    var screen = screen();
    screen.open();
    var openTask = playerTasks.getFirst();
    screen.close();
    runPlayerTasks();
    // A cancelled task may already have been handed to the player's region.
    openTask.accept(mock(ScheduledTask.class));

    verify(player, never()).sendBlockChange(any(), any(BlockData.class));
    verify(player, never()).openVirtualSign(any(), any());
    assertFalse(screen.isOpen());
    assertTrue(failures.isEmpty());
  }

  @Test
  void closeBeforeTheAnswerRestoresTheBlockWithoutAResult() {
    var screen = openScreen();

    screen.close();
    runPlayerTasks();

    verifyRealBlockRestored();
    assertFalse(screen.submit(SIGN, lines("late", "", "", "")));
    runPlayerTasks();
    assertTrue(results.isEmpty());
    assertTrue(failures.isEmpty());
  }

  @Test
  void closeDropsAnAnswerThatWasNotDeliveredYet() {
    var screen = openScreen();
    screen.submit(SIGN, lines("answer", "", "", ""));

    screen.close();
    runPlayerTasks();

    assertTrue(results.isEmpty());
    verifyRealBlockRestored();
  }

  @Test
  void failureToOpenIsReportedOnceAndRestoresTheBlock() {
    var failure = new IllegalStateException("no editor");
    doThrow(failure).when(player).openVirtualSign(any(), any());
    var screen = screen();

    screen.open();
    runPlayerTasks();
    screen.close();
    runPlayerTasks();

    assertEquals(List.of(failure), failures);
    assertTrue(results.isEmpty());
    verifyRealBlockRestored();
  }

  @Test
  void refusedOpenTaskIsReported() {
    when(scheduler.run(eq(plugin), any(), any())).thenReturn(null);

    screen().open();

    assertEquals(1, failures.size());
    verify(player, never()).sendBlockChange(any(), any(BlockData.class));
  }

  @Test
  void signDoesNotOpenForAPlayerWhoseChangesTheServerDrops() {
    when(player.isSleeping()).thenReturn(true);

    screen().open();
    runPlayerTasks();

    assertEquals(1, failures.size());
    verify(player, never()).openVirtualSign(any(), any());
  }

  @Test
  void closeAfterThePluginIsDisabledRestoresTheBlockWithoutTheScheduler() {
    // Paper refuses entity-scheduler tasks once the plugin is disabled, which is the state
    // onDisable tears screens down in.
    var screen = openScreen();
    when(scheduler.run(eq(plugin), any(), any()))
        .thenThrow(
            new IllegalPluginAccessException("Plugin attempted to register task while disabled"));

    screen.close();

    verifyRealBlockRestored();
  }

  @Test
  void cancelEndsAnOpenSignAsCancelled() {
    var screen = openScreen();

    screen.cancel();
    runPlayerTasks();

    assertEquals(1, results.size());
    assertEquals(CancelReason.GUI_EXIT, results.getFirst().cancelReason());
    verifyRealBlockRestored();
  }

  @Test
  void cancelLeavesASignThatIsNotOpenAlone() {
    var screen = screen();

    screen.cancel();
    screen.open();
    runPlayerTasks();
    screen.submit(SIGN, lines("answer", "", "", ""));
    runPlayerTasks();

    assertEquals(List.of(ScreenResult.answer("answer\n\n\n")), results);
  }
}

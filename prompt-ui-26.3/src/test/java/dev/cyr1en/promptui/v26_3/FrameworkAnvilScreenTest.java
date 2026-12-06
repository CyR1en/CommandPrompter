package dev.cyr1en.promptui.v26_3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptui.ScreenResult;
import dev.cyr1en.promptui.gui.AnvilGui;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

class FrameworkAnvilScreenTest {

  @Test
  void configuredAndFallbackTitlesUseComponents() throws Exception {
    var screen =
        new FrameworkAnvilScreen(mock(JavaPlugin.class), mock(Player.class), "§6Fallback{br}Body");
    var gui = mock(AnvilGui.class);
    var field = FrameworkAnvilScreen.class.getDeclaredField("anvilGui");
    field.setAccessible(true);
    field.set(screen, gui);
    var configureTitle = FrameworkAnvilScreen.class.getDeclaredMethod("configureTitle");
    configureTitle.setAccessible(true);

    screen.configure(Map.of("customTitle", "&c<bold>Configured</bold>"));
    configureTitle.invoke(screen);
    verify(gui).setTitle(Component.text("Configured", NamedTextColor.RED, TextDecoration.BOLD));

    screen.configure(Map.of());
    configureTitle.invoke(screen);
    verify(gui).setTitle(Component.text("Fallback", NamedTextColor.GOLD));

    screen.configure(Map.of("enableTitle", "false"));
    configureTitle.invoke(screen);
    verify(gui).setTitle(Component.empty());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void clickedResultSurvivesAClientCloseBeforeTheNextTick(boolean manualCancel) throws Exception {
    var plugin = mock(JavaPlugin.class);
    var player = mock(Player.class);
    var scheduler = mock(EntityScheduler.class);
    var task = mock(ScheduledTask.class);
    when(player.getScheduler()).thenReturn(scheduler);
    when(scheduler.run(eq(plugin), any(), isNull())).thenReturn(task);
    var screen = new FrameworkAnvilScreen(plugin, player, "Prompt");
    List<ScreenResult> results = new ArrayList<>();
    screen.onResult(results::add);

    // Exercise the real completion methods without constructing an NMS menu and player.
    var state = FrameworkAnvilScreen.class.getDeclaredField("state");
    state.setAccessible(true);
    var open = state.getType().getField("OPEN");
    open.setAccessible(true);
    state.set(screen, open.get(null));
    var click =
        FrameworkAnvilScreen.class.getDeclaredMethod("completeAfterClick", ScreenResult.class);
    click.setAccessible(true);
    var complete =
        FrameworkAnvilScreen.class.getDeclaredMethod("complete", ScreenResult.class, boolean.class);
    complete.setAccessible(true);

    var expected = manualCancel ? ScreenResult.manualCancel() : ScreenResult.answer("accepted");
    click.invoke(screen, expected);
    complete.invoke(screen, ScreenResult.guiExit(), false);

    assertTrue(results.isEmpty());
    ArgumentCaptor<Consumer<ScheduledTask>> nextTick = ArgumentCaptor.captor();
    verify(scheduler).run(eq(plugin), nextTick.capture(), isNull());
    nextTick.getValue().accept(task);

    assertEquals(List.of(expected), results);
  }

  @Test
  void closeAfterThePluginIsDisabledCleansUpWithoutTheScheduler() throws Exception {
    // Paper refuses entity-scheduler tasks once the plugin is disabled, which is the state
    // onDisable tears screens down in. The anvil must still close and drop its menu.
    var plugin = mock(JavaPlugin.class);
    var player = mock(Player.class);
    var scheduler = mock(EntityScheduler.class);
    when(player.getScheduler()).thenReturn(scheduler);
    when(scheduler.run(eq(plugin), any(), any()))
        .thenThrow(
            new IllegalPluginAccessException("Plugin attempted to register task while disabled"));
    var screen = new FrameworkAnvilScreen(plugin, player, "Prompt");
    var inventory = mock(AnvilInventoryImpl.class);
    var state = FrameworkAnvilScreen.class.getDeclaredField("state");
    state.setAccessible(true);
    var open = state.getType().getField("OPEN");
    open.setAccessible(true);
    state.set(screen, open.get(null));
    var inventoryField = FrameworkAnvilScreen.class.getDeclaredField("inventoryImpl");
    inventoryField.setAccessible(true);
    inventoryField.set(screen, inventory);

    screen.close();

    verify(inventory).clearCallbacks();
    verify(inventory).close();
  }

  @Test
  void buildConfiguredItemAppliesValidItemModelAndSkipsInvalidSilently() {
    var plugin = mock(JavaPlugin.class);
    var logger = mock(Logger.class);
    when(plugin.getSLF4JLogger()).thenReturn(logger);
    var player = mock(Player.class);
    var screen = new FrameworkAnvilScreen(plugin, player, "Prompt");

    var validMeta = mock(ItemMeta.class);
    var invalidMeta = mock(ItemMeta.class);
    var metas = new java.util.ArrayDeque<>(List.of(validMeta, invalidMeta));

    try (var constructed =
        mockConstruction(
            ItemStack.class,
            (mockItem, ctx) -> when(mockItem.getItemMeta()).thenReturn(metas.removeFirst()))) {
      screen.buildConfiguredItem("PAPER", "false", "0", "mypack:anvil/input", "false");
      verify(validMeta).setItemModel(new NamespacedKey("mypack", "anvil/input"));
      verify(constructed.constructed().get(0)).setItemMeta(validMeta);

      screen.buildConfiguredItem("BARRIER", "false", "0", "Bad:Model", "false");
      verify(invalidMeta, never()).setItemModel(any());
      verify(logger, never()).warn(any(String.class));
    }
  }

  @Test
  void buildConfiguredItemFallsBackToPaperForAirAndNonItemMaterials() {
    var plugin = mock(JavaPlugin.class);
    var player = mock(Player.class);
    var screen = new FrameworkAnvilScreen(plugin, player, "Prompt");
    var seenMaterials = new ArrayList<Material>();

    try (var ignored =
        mockConstruction(
            ItemStack.class,
            (mockItem, ctx) -> {
              seenMaterials.add((Material) ctx.arguments().get(0));
              when(mockItem.getItemMeta()).thenReturn(mock(ItemMeta.class));
            })) {
      screen.buildConfiguredItem("AIR", "false", "0", "", "false");
      screen.buildConfiguredItem("CAVE_AIR", "false", "0", "", "false");
      screen.buildConfiguredItem("WATER", "false", "0", "", "false");
      screen.buildConfiguredItem("NOT_A_MATERIAL", "false", "0", "", "false");
      screen.buildConfiguredItem(null, "false", "0", "", "false");
    }

    assertEquals(
        List.of(Material.PAPER, Material.PAPER, Material.PAPER, Material.PAPER, Material.PAPER),
        seenMaterials);
  }
}

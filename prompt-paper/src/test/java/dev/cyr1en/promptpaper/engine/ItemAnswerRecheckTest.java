package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.ItemOutputFormat;
import dev.cyr1en.promptcore.ItemSource;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchOutcome;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.preset.ItemPrompt;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.item.ItemPromptScreen;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * A slot-format item answer picked from the player's own inventory is checked again right before
 * the primary command runs.
 */
class ItemAnswerRecheckTest extends MockBukkitTest {

  /** Hotbar slot 0 is shown at GUI slot 27 in the inventory picker. */
  private static final int HOTBAR_0_GUI_SLOT = 27;

  private PromptEngine engine;
  private ScreenManager screenManager;
  private PlayerMock player;
  private final List<String> primary = new ArrayList<>();
  private final List<String> actions = new ArrayList<>();
  private ItemPromptScreen itemScreen;

  @BeforeEach
  void setUpManager() {
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    var registry = new ExecutionRegistry();
    lenient().when(plugin.getExecutionRegistry()).thenReturn(registry);
    engine = new PromptEngine(plugin, scheduler, null, registry);
    var coordinator =
        new ExecutionCoordinator(
            plugin,
            engine,
            registry,
            (req, cb) -> {
              primary.add(req.command());
              cb.onComplete(DispatchOutcome.success());
            },
            (req, cb) -> {
              actions.add(req.command());
              cb.onComplete(DispatchOutcome.success());
            },
            p -> (task, retired) -> task.run());
    player = createPlayer("Seller");
    when(i18n.get(eq("prompt.error.item_changed"), same(player)))
        .thenReturn(Component.text("The item you selected has changed."));
    player.getInventory().setItem(0, new ItemStack(Material.DIAMOND_SWORD));
    var factory = new PromptFactory(plugin);
    screenManager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, tag, ctx) -> {
              if (!tag.displayText().startsWith("Item")) return factory.createFromTag(p, tag, ctx);
              var format =
                  tag.displayText().endsWith("key") ? ItemOutputFormat.KEY : ItemOutputFormat.SLOT;
              itemScreen =
                  new ItemPromptScreen(
                      plugin,
                      p,
                      new ItemPrompt(
                          "item", "Pick", "Pick", ItemSource.INVENTORY, format, null, null, false));
              return itemScreen;
            },
            null,
            null,
            coordinator);
  }

  private void pickHotbarSlot0() {
    var view = player.getOpenInventory();
    itemScreen.onInventoryClick(
        new InventoryClickEvent(
            view,
            InventoryType.SlotType.CONTAINER,
            HOTBAR_0_GUI_SLOT,
            ClickType.LEFT,
            InventoryAction.PICKUP_ALL));
    performTicks(2);
  }

  private void answerPrice() {
    screenManager.handleChatInput(player, "5");
    performTicks(2);
  }

  @Test
  void anUnchangedPickRunsTheCommand() {
    screenManager.startSession(player, "sell <Item slot> <Price?> <!!say cancelled>");
    pickHotbarSlot0();
    assertEquals(List.of("0"), engine.getSession(player).orElseThrow().answers());

    answerPrice();

    assertEquals(List.of("sell 0 5"), primary);
    assertEquals(List.of(), actions);
  }

  @Test
  void aSlotWhoseItemChangedStopsTheCommandAndRunsTheCancelActions() {
    screenManager.startSession(player, "sell <Item slot> <Price?> <!!say cancelled>");
    pickHotbarSlot0();
    player.getInventory().setItem(0, new ItemStack(Material.WOODEN_SWORD));

    answerPrice();

    assertEquals(List.of(), primary, "the primary command must not run");
    assertEquals(List.of("say cancelled"), actions);
    verify(i18n).get(eq("prompt.error.item_changed"), same(player));
  }

  @Test
  void aSlotEmptiedAfterThePickStopsTheCommand() {
    screenManager.startSession(player, "sell <Item slot> <Price?>");
    pickHotbarSlot0();
    player.getInventory().setItem(0, null);

    answerPrice();

    assertEquals(List.of(), primary);
  }

  @Test
  void anItemMovedDuringAnApprovalWaitStopsTheCommand() {
    var registry = new ExecutionRegistry();
    var gateCallback =
        new java.util.concurrent.atomic.AtomicReference<
            dev.cyr1en.promptpaper.execution.coordinator.PreDispatchGateCallback>();
    var coordinator =
        new ExecutionCoordinator(
            plugin,
            engine,
            registry,
            (req, cb) -> {
              primary.add(req.command());
              cb.onComplete(DispatchOutcome.success());
            },
            (req, cb) -> cb.onComplete(DispatchOutcome.success()),
            (p, instance, spec, gateIndex, callback) -> gateCallback.set(callback),
            p -> (task, retired) -> task.run());
    var snapshot =
        dev.cyr1en.promptpaper.item.snapshot.ItemSnapshot.capture(player.getInventory(), 0);
    var completion =
        new dev.cyr1en.promptpaper.execution.runtime.InputCompletion(
                player.getUniqueId(),
                1L,
                1L,
                List.of("0"),
                "sell 0",
                new dev.cyr1en.promptcore.plan.ExecutionPlanDefinition(
                    dev.cyr1en.promptcore.logic.transform.TemplateCompiler.compile("sell 0"),
                    List.of(new dev.cyr1en.promptcore.plan.PreDispatchGateSpec.Approval("gate")),
                    List.of()),
                dev.cyr1en.promptpaper.preset.PresetSnapshot.empty(),
                dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot.player())
            .withItemSelections(Map.of(0, snapshot));

    var instance = coordinator.coordinate(player, completion).orElseThrow();
    player.getInventory().setItem(0, new ItemStack(Material.WOODEN_SWORD));
    gateCallback
        .get()
        .onResult(dev.cyr1en.promptpaper.execution.coordinator.PreDispatchGateResult.approved());

    assertEquals(List.of(), primary);
    assertEquals(
        dev.cyr1en.promptpaper.execution.runtime.ExecutionStage.CANCELLED, instance.getStage());
    verify(i18n).get(eq("prompt.error.item_changed"), same(player));
  }

  @Test
  void aKeyAnswerIsNotChecked() {
    screenManager.startSession(player, "sell <Item key> <Price?>");
    pickHotbarSlot0();
    player.getInventory().setItem(0, new ItemStack(Material.WOODEN_SWORD));

    answerPrice();

    assertEquals(List.of("sell minecraft:diamond_sword 5"), primary);
    verify(i18n, never()).get(eq("prompt.error.item_changed"), same(player));
  }
}

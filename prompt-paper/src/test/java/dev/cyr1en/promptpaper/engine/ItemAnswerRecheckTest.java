package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.ItemOutputFormat;
import dev.cyr1en.promptcore.ItemSource;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchOutcome;
import dev.cyr1en.promptpaper.execution.dispatch.PaperPrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.preset.ItemPrompt;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.item.ItemPromptScreen;
import dev.cyr1en.promptpaper.util.CancellableTask;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptpaper.util.Scheduler;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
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
  private ExecutionRegistry registry;
  private ScreenManager screenManager;
  private PlayerMock player;
  private final List<String> primary = new ArrayList<>();
  private final List<String> actions = new ArrayList<>();
  private ItemPromptScreen itemScreen;

  /** Console dispatches the real dispatcher has queued and not yet run. */
  private final ArrayDeque<Runnable> queuedConsoleDispatches = new ArrayDeque<>();

  /** What the console ran through the real dispatcher. */
  private final List<String> consoleCommands = new ArrayList<>();

  @BeforeEach
  void setUpManager() {
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    registry = new ExecutionRegistry();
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
    screenManager = screenManagerFor(coordinator);
    registerPromptHandlers(screenManager);
  }

  private ScreenManager screenManagerFor(ExecutionCoordinator coordinator) {
    var factory = new PromptFactory(plugin);
    return new ScreenManager(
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

  /**
   * Routes the session through the real console dispatcher, which runs the command from a task it
   * queues on the scheduler. The queued task stays in {@link #queuedConsoleDispatches} until the
   * test runs it, so a test can change the inventory in between, as a player can on a server.
   *
   * @param ownsPlayer whether the thread running the queued task owns the player; false on Folia
   */
  private void useQueuedConsoleDispatch(Predicate<Player> ownsPlayer) {
    var queuing =
        new Scheduler() {
          @Override
          public void runSync(Runnable task) {
            queuedConsoleDispatches.add(task);
          }

          @Override
          public void runAsync(Runnable task) {
            task.run();
          }

          @Override
          public CancellableTask runLater(Runnable task, long delayTicks) {
            return scheduler.runLater(task, delayTicks);
          }
        };
    server
        .getCommandMap()
        .register(
            "sell",
            new Command("sell") {
              @Override
              public boolean execute(CommandSender sender, String label, String[] args) {
                consoleCommands.add(label + " " + String.join(" ", args));
                return true;
              }
            });
    screenManager =
        screenManagerFor(
            new ExecutionCoordinator(
                plugin,
                engine,
                registry,
                new PaperPrimaryCommandDispatcher(plugin, queuing),
                (req, cb) -> {
                  actions.add(req.command());
                  cb.onComplete(DispatchOutcome.success());
                },
                null,
                null,
                null,
                p -> (task, retired) -> task.run(),
                ownsPlayer));
  }

  private void startConsoleSale() {
    screenManager.startDelegatedSession(
        player,
        "sell <Item slot> <Price?> <!!say cancelled>",
        ScreenManager.DispatchMode.CONSOLE,
        null);
    pickHotbarSlot0();
    answerPrice();
  }

  private void pickHotbarSlot0() {
    var view = player.getOpenInventory();
    server
        .getPluginManager()
        .callEvent(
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

  /** The console that delegated a command is told nothing else, so the refusal is in the log. */
  @Test
  void aCommandRefusedForAChangedItemIsLoggedAboveDebugLevel() {
    screenManager.startSession(player, "sell <Item slot> <Price?>");
    pickHotbarSlot0();
    player.getInventory().setItem(0, new ItemStack(Material.WOODEN_SWORD));
    var logger = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);

    answerPrice();

    assertEquals(List.of(), primary);
    verify(logger)
        .info(
            argThat(
                message ->
                    message.startsWith("Command not run")
                        && message.contains(player.getUniqueId().toString())));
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
  void anUnchangedPickRunsTheQueuedConsoleCommand() {
    useQueuedConsoleDispatch(p -> true);
    startConsoleSale();
    assertEquals(1, queuedConsoleDispatches.size());
    assertEquals(List.of(), consoleCommands, "the console command runs from the queued task");

    queuedConsoleDispatches.remove().run();

    assertEquals(List.of("sell 0 5"), consoleCommands);
    assertEquals(List.of(), actions);
    verify(i18n, never()).get(eq("prompt.error.item_changed"), same(player));
  }

  /** The player-thread check has passed by the time the console command waits in the queue. */
  @Test
  void anItemMovedWhileTheConsoleCommandIsQueuedStopsTheCommand() {
    useQueuedConsoleDispatch(p -> true);
    startConsoleSale();
    assertEquals(1, queuedConsoleDispatches.size());
    player.getInventory().setItem(0, new ItemStack(Material.WOODEN_SWORD));

    queuedConsoleDispatches.remove().run();

    assertEquals(List.of(), consoleCommands, "the console command must not run");
    assertEquals(List.of("say cancelled"), actions);
    verify(i18n).get(eq("prompt.error.item_changed"), same(player));
    verify(i18n, never())
        .get(eq("prompt.error.command_failed"), any(Player.class), any(Placeholder[].class));
    assertTrue(registry.getByInitiator(player.getUniqueId()).isEmpty(), "the execution has ended");
  }

  /**
   * Folia runs console commands on its global region thread, which must not read a player's
   * inventory. The check made on the player's thread is then the last one.
   */
  @Test
  void aQueuedConsoleCommandDoesNotReadTheInventoryOnAThreadThatDoesNotOwnThePlayer() {
    useQueuedConsoleDispatch(p -> false);
    startConsoleSale();
    player.getInventory().setItem(0, new ItemStack(Material.WOODEN_SWORD));

    queuedConsoleDispatches.remove().run();

    assertEquals(List.of("sell 0 5"), consoleCommands);
    verify(i18n, never()).get(eq("prompt.error.item_changed"), same(player));
  }

  @Test
  void anItemMovedBeforeTheConsoleCommandIsQueuedStopsTheCommandOnAnyThread() {
    useQueuedConsoleDispatch(p -> false);
    screenManager.startDelegatedSession(
        player, "sell <Item slot> <Price?>", ScreenManager.DispatchMode.CONSOLE, null);
    pickHotbarSlot0();
    player.getInventory().setItem(0, new ItemStack(Material.WOODEN_SWORD));

    answerPrice();

    assertTrue(queuedConsoleDispatches.isEmpty(), "nothing may be queued for a changed item");
    assertEquals(List.of(), consoleCommands);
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

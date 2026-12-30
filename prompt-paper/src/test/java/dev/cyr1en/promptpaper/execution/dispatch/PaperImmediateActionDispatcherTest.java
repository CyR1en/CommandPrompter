package dev.cyr1en.promptpaper.execution.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("PaperImmediateActionDispatcher Contract Tests")
class PaperImmediateActionDispatcherTest extends MockBukkitTest {

  private PaperImmediateActionDispatcher dispatcher;

  @BeforeEach
  void setupDispatcher() {
    dispatcher = new PaperImmediateActionDispatcher(plugin, scheduler);
  }

  private void registerMockCommand(String name, boolean succeed) {
    Command cmd =
        new Command(name) {
          @Override
          public boolean execute(
              @NotNull CommandSender sender, @NotNull String commandLabel, @NotNull String[] args) {
            return succeed;
          }
        };
    server.getCommandMap().register(name, cmd);
  }

  private void registerThrowingCommand(String name) {
    Command cmd =
        new Command(name) {
          @Override
          public boolean execute(
              @NotNull CommandSender sender, @NotNull String commandLabel, @NotNull String[] args) {
            throw new IllegalStateException("Command error for " + name);
          }
        };
    server.getCommandMap().register(name, cmd);
  }

  @Test
  @DisplayName("PLAYER action: executes as player and invokes callback once with success")
  void dispatchesPlayerActionSuccessfully() {
    var player = createPlayer("PlayerAction");
    registerMockCommand("actplayerok", true);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    var count = new AtomicInteger(0);

    var request = ImmediateActionRequest.player(player, "actplayerok");
    dispatcher.dispatch(
        request,
        outcome -> {
          count.incrementAndGet();
          outcomeRef.set(outcome);
        });

    assertEquals(1, count.get());
    assertNotNull(outcomeRef.get());
    assertTrue(outcomeRef.get().isSuccess());
  }

  @Test
  @DisplayName("PLAYER preset action: fires no command event because the player did not type it")
  void playerActionFiresNoCommandEvent() {
    var player = createPlayer("PlayerActionNoEvent");
    registerMockCommand("actnoevent", true);
    var eventCount = new AtomicInteger(0);
    Listener listener =
        new Listener() {
          @EventHandler
          public void on(PlayerCommandPreprocessEvent e) {
            eventCount.incrementAndGet();
          }
        };
    server.getPluginManager().registerEvents(listener, plugin);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    try {
      dispatcher.dispatch(
          ImmediateActionRequest.trustedPreset(player, "actnoevent", ExecuteAs.PLAYER, "preset1"),
          outcomeRef::set);
    } finally {
      HandlerList.unregisterAll(listener);
    }

    assertTrue(outcomeRef.get().isSuccess());
    assertEquals(0, eventCount.get());
  }

  @Test
  @DisplayName("PLAYER inline action: fires the command event, so a listener can cancel it")
  void inlinePlayerActionFiresCancellableCommandEvent() {
    var player = createPlayer("InlineActionEvent");
    var executions = new AtomicInteger(0);
    registerCountingCommand("actblocked", executions);
    var seen = new java.util.ArrayList<String>();
    Listener listener =
        new Listener() {
          @EventHandler
          public void on(PlayerCommandPreprocessEvent e) {
            seen.add(e.getMessage());
            e.setCancelled(true);
          }
        };
    server.getPluginManager().registerEvents(listener, plugin);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    try {
      dispatcher.dispatch(ImmediateActionRequest.player(player, "actblocked now"), outcomeRef::set);
    } finally {
      HandlerList.unregisterAll(listener);
    }

    assertEquals(java.util.List.of("/actblocked now"), seen);
    assertTrue(outcomeRef.get().isCancelledByListener());
    assertEquals(0, executions.get(), "A cancelled inline post-command must not run");
  }

  @Test
  @DisplayName("PLAYER inline action: runs the command a listener rewrote it to")
  void inlinePlayerActionRunsRewrittenCommand() {
    var player = createPlayer("InlineActionRewrite");
    var original = new AtomicInteger(0);
    var rewritten = new AtomicInteger(0);
    registerCountingCommand("actoriginal", original);
    registerCountingCommand("actrewritten", rewritten);
    Listener listener =
        new Listener() {
          @EventHandler
          public void on(PlayerCommandPreprocessEvent e) {
            e.setMessage("/actrewritten");
          }
        };
    server.getPluginManager().registerEvents(listener, plugin);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    try {
      dispatcher.dispatch(ImmediateActionRequest.player(player, "actoriginal"), outcomeRef::set);
    } finally {
      HandlerList.unregisterAll(listener);
    }

    assertTrue(outcomeRef.get().isSuccess());
    assertEquals(0, original.get());
    assertEquals(1, rewritten.get());
  }

  private void registerCountingCommand(String name, AtomicInteger counter) {
    server
        .getCommandMap()
        .register(
            name,
            "promptpaper",
            new Command(name) {
              @Override
              public boolean execute(
                  @NotNull CommandSender sender, @NotNull String label, @NotNull String[] args) {
                counter.incrementAndGet();
                return true;
              }
            });
  }

  @Test
  @DisplayName("CONSOLE action: allows trusted preset when player holds promptpaper.pcm.console")
  void allowsTrustedPresetForAuthorizedPlayer() {
    var player = createPlayer("ConsoleAuthorized");
    player.addAttachment(plugin, "promptpaper.pcm.console", true);
    registerMockCommand("actconsoleok", true);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    var count = new AtomicInteger(0);

    var request =
        ImmediateActionRequest.trustedPreset(player, "actconsoleok", ExecuteAs.CONSOLE, "preset1");
    dispatcher.dispatch(
        request,
        outcome -> {
          count.incrementAndGet();
          outcomeRef.set(outcome);
        });

    assertEquals(1, count.get());
    assertNotNull(outcomeRef.get());
    assertTrue(outcomeRef.get().isSuccess());
  }

  @Test
  @DisplayName("CONSOLE action: allows trusted preset when player is op")
  void allowsTrustedPresetForOp() {
    var player = createPlayer("OpPlayer");
    player.setOp(true);
    registerMockCommand("actconsoleop", true);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    var request =
        ImmediateActionRequest.trustedPreset(player, "actconsoleop", ExecuteAs.CONSOLE, "preset2");

    dispatcher.dispatch(request, outcomeRef::set);

    assertNotNull(outcomeRef.get());
    assertTrue(outcomeRef.get().isSuccess());
  }

  @Test
  @DisplayName("CONSOLE action: allows untrusted action when provenance is console-delegated")
  void allowsUntrustedActionWhenConsoleDelegated() {
    var player = createPlayer("DelegatedPlayer");
    assertFalse(player.isOp());
    registerMockCommand("actdelegatedok", true);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    var request = ImmediateActionRequest.consoleDelegated(player, "actdelegatedok", "delegated1");

    dispatcher.dispatch(request, outcomeRef::set);

    assertNotNull(outcomeRef.get());
    assertTrue(outcomeRef.get().isSuccess());
  }

  @Test
  @DisplayName("CONSOLE action: refuses untrusted inline action without delegation")
  void refusesUntrustedInlineActionAsConsole() {
    var player = createPlayer("UntrustedPlayer");
    player.setOp(true); // even if player is op, untrusted inline cannot elevate to console without
    // delegation
    registerMockCommand("actuntrusted", true);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    var request =
        new ImmediateActionRequest(
            player,
            "actuntrusted",
            ExecuteAs.CONSOLE,
            ActionProvenance.untrustedInline(false),
            null,
            null);

    dispatcher.dispatch(request, outcomeRef::set);

    assertNotNull(outcomeRef.get());
    assertTrue(outcomeRef.get().isFailure());
    assertEquals(DispatchErrorKind.UNAUTHORIZED_CONSOLE, outcomeRef.get().error().kind());
  }

  @Test
  @DisplayName("CONSOLE action: refuses trusted preset when player lacks permission")
  void refusesTrustedPresetWhenPlayerLacksPermission() {
    var player = createPlayer("UnprivilegedPlayer");
    assertFalse(player.isOp());
    registerMockCommand("actrefused", true);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    var request =
        ImmediateActionRequest.trustedPreset(
            player, "actrefused", ExecuteAs.CONSOLE, "preset_denied");

    dispatcher.dispatch(request, outcomeRef::set);

    assertNotNull(outcomeRef.get());
    assertTrue(outcomeRef.get().isFailure());
    assertEquals(DispatchErrorKind.UNAUTHORIZED_CONSOLE, outcomeRef.get().error().kind());
  }

  @Test
  @DisplayName("PLAYER action: returns typed failure on false dispatch")
  void returnsFailureOnFalseDispatch() {
    var player = createPlayer("FailPlayer");
    registerMockCommand("actfail", false);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    var request = ImmediateActionRequest.player(player, "actfail");

    dispatcher.dispatch(request, outcomeRef::set);

    assertNotNull(outcomeRef.get());
    assertTrue(outcomeRef.get().isFailure());
    assertEquals(DispatchErrorKind.DISPATCH_RETURNED_FALSE, outcomeRef.get().error().kind());
  }

  @Test
  @DisplayName("CONSOLE action: a command that this server does not have does not count as run")
  void returnsFailureOnUnknownConsoleCommand() {
    var player = createPlayer("ConsoleTypo");
    player.setOp(true);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    dispatcher.dispatch(
        ImmediateActionRequest.trustedPreset(player, "actypo now", ExecuteAs.CONSOLE, "typo"),
        outcomeRef::set);

    var error = outcomeRef.get().error();
    assertEquals(DispatchErrorKind.DISPATCH_RETURNED_FALSE, error.kind());
    assertTrue(error.detail().contains("does not know /actypo,"), error.detail());
  }

  @Test
  @DisplayName("PLAYER action: returns typed failure on exception")
  void returnsFailureOnException() {
    var player = createPlayer("ThrowPlayer");
    registerThrowingCommand("actthrow");

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    var request = ImmediateActionRequest.player(player, "actthrow");

    dispatcher.dispatch(request, outcomeRef::set);

    assertNotNull(outcomeRef.get());
    assertTrue(outcomeRef.get().isFailure());
    assertEquals(DispatchErrorKind.EXCEPTION_THROWN, outcomeRef.get().error().kind());
  }

  @Test
  @DisplayName("Handles PlayerExecutor retirement gracefully")
  void handlesExecutorRetirement() {
    var player = createPlayer("RetiredActionPlayer");
    registerMockCommand("actretire", true);

    PlayerExecutor retiredExecutor =
        (task, retired) -> {
          if (retired != null) {
            retired.run();
          }
        };

    var request =
        new ImmediateActionRequest(
            player,
            "actretire",
            ExecuteAs.PLAYER,
            ActionProvenance.untrustedInline(),
            retiredExecutor,
            null);

    var outcomeRef = new AtomicReference<DispatchOutcome>();
    var count = new AtomicInteger(0);

    dispatcher.dispatch(
        request,
        outcome -> {
          count.incrementAndGet();
          outcomeRef.set(outcome);
        });

    assertEquals(1, count.get());
    assertNotNull(outcomeRef.get());
    assertTrue(outcomeRef.get().isFailure());
    assertEquals(DispatchErrorKind.SCHEDULER_RETIRED, outcomeRef.get().error().kind());
  }
}

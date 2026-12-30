package dev.cyr1en.promptpaper.approval;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.PostCommandMeta;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptcore.logic.transform.TemplateCompiler;
import dev.cyr1en.promptcore.plan.ExecutionPlanDefinition;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.command.ReloadCommand;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.dispatch.PaperImmediateActionDispatcher;
import dev.cyr1en.promptpaper.execution.dispatch.PaperPrimaryCommandDispatcher;
import dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionPlanInstance;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.preset.ApprovalGateDefinition;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.SelfApprovalPolicy;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.invocation.InvocationOnMock;

/**
 * Real approval and execution coordinators on MockBukkit, with inline player executors, for the
 * tests of what waiting and reserved players can do. Messages render as {@code key} followed by
 * {@code [name=value]} for each placeholder, so tests can read which message a player got.
 */
abstract class ApprovalFlowTestBase extends MockBukkitTest {

  protected ExecutionRegistry registry;
  protected ApprovalCapabilityRegistry capabilityRegistry;
  protected PlayerInteractionLeaseRegistry leaseRegistry;
  protected Clock capabilityClock;
  protected PromptEngine engine;
  protected ScreenManager screenManager;
  protected ApprovalCoordinator approvalCoordinator;
  protected ExecutionCoordinator executionCoordinator;
  protected List<String> commandExecutions;

  protected static final Instant START = Instant.parse("2026-08-18T12:00:00Z");

  @BeforeEach
  void setUpApprovalFlow() {
    commandExecutions = new CopyOnWriteArrayList<>();
    registry = new ExecutionRegistry();
    lenient().when(plugin.getExecutionRegistry()).thenReturn(registry);

    capabilityClock = org.mockito.Mockito.mock(Clock.class);
    lenient().when(capabilityClock.instant()).thenReturn(START);
    capabilityRegistry = new ApprovalCapabilityRegistry(capabilityClock);
    leaseRegistry = new PlayerInteractionLeaseRegistry();

    engine = new PromptEngine(plugin, scheduler, null, registry, leaseRegistry);
    lenient().when(plugin.getEngine()).thenReturn(engine);
    screenManager =
        new ScreenManager(
            plugin, engine, plugin.getPromptFactory(), scheduler, null, null, null, null);
    lenient().when(plugin.getScreenManager()).thenReturn(screenManager);

    approvalCoordinator =
        new ApprovalCoordinator(
            plugin,
            scheduler,
            registry,
            screenManager,
            engine,
            capabilityRegistry,
            leaseRegistry,
            new ChatApprovalPresenter(),
            p -> (task, retired) -> task.run(),
            (player, delayTicks, onTimeout, onRetired) ->
                scheduler.runLater(onTimeout, delayTicks));
    lenient().when(plugin.getApprovalCoordinator()).thenReturn(approvalCoordinator);

    executionCoordinator =
        new ExecutionCoordinator(
            plugin,
            engine,
            registry,
            new PaperPrimaryCommandDispatcher(plugin, scheduler),
            new PaperImmediateActionDispatcher(plugin, scheduler),
            approvalCoordinator,
            p -> (task, retired) -> task.run());
    screenManager.setExecutionCoordinator(executionCoordinator);
    lenient().when(plugin.getExecutionCoordinator()).thenReturn(executionCoordinator);

    for (String name : List.of("give", "notify", "refused")) {
      Command cmd =
          new Command(name) {
            @Override
            public boolean execute(
                @NotNull CommandSender sender,
                @NotNull String commandLabel,
                @NotNull String[] args) {
              commandExecutions.add(
                  commandLabel + (args.length > 0 ? " " + String.join(" ", args) : ""));
              return true;
            }
          };
      server.getCommandMap().register(name, "promptpaper", cmd);
    }

    when(i18n.get(anyString(), any(Player.class))).thenAnswer(ApprovalFlowTestBase::keyed);
    when(i18n.get(anyString(), any(Player.class), any(Placeholder[].class)))
        .thenAnswer(ApprovalFlowTestBase::keyed);
    when(i18n.get(anyString())).thenAnswer(ApprovalFlowTestBase::keyed);
  }

  private static Component keyed(InvocationOnMock invocation) {
    var text = new StringBuilder(invocation.getArgument(0, String.class));
    Object[] args = invocation.getArguments();
    for (int i = 2; i < args.length; i++) {
      Object arg = args[i];
      if (arg instanceof Placeholder p) {
        text.append(" [").append(p.key()).append('=').append(p.value()).append(']');
      } else if (arg instanceof Placeholder[] ps) {
        for (Placeholder p : ps) {
          text.append(" [").append(p.key()).append('=').append(p.value()).append(']');
        }
      }
    }
    return Component.text(text.toString());
  }

  /** A gate aimed at {@code target}, with an on-deny command that records {@code refused id}. */
  protected static ApprovalGateDefinition gate(String id, String target) {
    return new ApprovalGateDefinition(
        id,
        TemplateCompiler.compile(target),
        TemplateCompiler.compile("Approve " + id + "?"),
        60,
        SelfApprovalPolicy.AUTO_APPROVE,
        TrustedPresetAction.of("refused " + id, ExecuteAs.PLAYER));
  }

  /** Runs {@code primary} for {@code initiator} behind {@code gates}, in order. */
  protected ExecutionPlanInstance runGated(
      Player initiator,
      String primary,
      List<PostCommandMeta> postCommands,
      ApprovalGateDefinition... gates) {
    var byId = new LinkedHashMap<String, ApprovalGateDefinition>();
    var specs = new ArrayList<PreDispatchGateSpec>();
    for (var g : gates) {
      byId.put(g.id(), g);
      specs.add(new PreDispatchGateSpec.Approval(g.id()));
    }
    var completion =
        new InputCompletion(
            initiator.getUniqueId(),
            1L,
            1L,
            List.of(),
            primary,
            new ExecutionPlanDefinition(TemplateCompiler.compile(primary), specs, List.of()),
            new PresetSnapshot(
                java.util.Map.of(), java.util.Map.of(), byId, java.util.Map.of(), 1L),
            DispatchContextSnapshot.player(),
            postCommands);
    return executionCoordinator.coordinate(initiator, completion).orElseThrow();
  }

  /**
   * Starts a reload that finds nothing wrong with the files. It clears each player's state in the
   * next tick.
   */
  protected void startReload() {
    var prepared = new PaperConfigLoader.PreparedReload(config, promptConfig, i18n, validators);
    doReturn(prepared).when(configLoader).prepareReload();
    doAnswer(
            call -> {
              call.<Runnable>getArgument(1).run();
              return null;
            })
        .when(configLoader)
        .publishReload(any(), any(Runnable.class));
    new ReloadCommand(plugin).executeReload(mock(CommandSender.class));
  }

  /** Every message the player has received since the last call, as plain text. */
  protected static List<String> messages(PlayerMock player) {
    var out = new ArrayList<Component>();
    Component next;
    while ((next = player.nextComponentMessage()) != null) {
      out.add(next);
    }
    return out.stream()
        .map(PlainTextComponentSerializer.plainText()::serialize)
        .collect(Collectors.toList());
  }
}

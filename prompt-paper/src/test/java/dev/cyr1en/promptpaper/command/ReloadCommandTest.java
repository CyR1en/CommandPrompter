package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptcore.parser.CommandLineParser;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionPlanInstance;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionStage;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import dev.cyr1en.promptpaper.item.catalog.CatalogSnapshot;
import dev.cyr1en.promptpaper.item.catalog.ItemCatalogException;
import dev.cyr1en.promptpaper.item.catalog.ItemCatalogRegistry;
import dev.cyr1en.promptpaper.network.ProxyLink;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReloadCommandTest extends MockBukkitTest {

  private ReloadCommand cmd;
  private PromptEngine engine;
  private ScreenManager screenManager;
  private PaperConfigLoader loader;
  private PresetRegistry registry;
  private ItemCatalogRegistry catalogRegistry;
  private PaperI18n reloadI18n;
  private PaperConfigLoader.PreparedReload preparedConfig;
  private CommandLineParser preparedParser;
  private PresetSnapshot preparedPresets;
  private CatalogSnapshot preparedCatalog;

  @BeforeEach
  void setUp() {
    engine = mock(PromptEngine.class);
    screenManager = mock(ScreenManager.class);
    loader = mock(PaperConfigLoader.class);
    registry = mock(PresetRegistry.class);
    catalogRegistry = mock(ItemCatalogRegistry.class);
    when(catalogRegistry.getSnapshot()).thenReturn(CatalogSnapshot.empty());

    reloadI18n = mock(PaperI18n.class);
    // Player senders localize with the player as the i18n context.
    when(reloadI18n.get(eq("command.reload.success"), any(Player.class)))
        .thenReturn(Component.text("Configuration reloaded."));
    when(reloadI18n.get(eq("command.reload.failed"), any(Player.class), any(Placeholder[].class)))
        .thenReturn(Component.text("Failed to reload."));
    // Console/block senders keep context-free (null-context) formatting.
    when(reloadI18n.get(eq("command.reload.success"), isNull(), any(Placeholder[].class)))
        .thenReturn(Component.text("Configuration reloaded."));
    when(reloadI18n.get(eq("command.reload.failed"), isNull(), any(Placeholder[].class)))
        .thenReturn(Component.text("Failed to reload."));
    when(loader.getI18n()).thenReturn(reloadI18n);
    when(loader.getConfig()).thenReturn(config);
    preparedConfig =
        new PaperConfigLoader.PreparedReload(config, promptConfig, reloadI18n, validators);
    preparedParser = new CommandLineParser();
    preparedPresets = PresetSnapshot.empty();
    preparedCatalog = CatalogSnapshot.empty();
    when(loader.prepareReload()).thenReturn(preparedConfig);
    when(engine.prepareParser(config)).thenReturn(preparedParser);
    when(registry.prepareReload(any(TemplateSyntax.class))).thenReturn(preparedPresets);
    when(catalogRegistry.prepareReload()).thenReturn(preparedCatalog);
    doAnswer(
            invocation -> {
              ((Runnable) invocation.getArgument(1)).run();
              return null;
            })
        .when(loader)
        .publishReload(same(preparedConfig), any(Runnable.class));

    when(plugin.getEngine()).thenReturn(engine);
    when(plugin.getScreenManager()).thenReturn(screenManager);
    when(plugin.getConfigLoader()).thenReturn(loader);
    when(plugin.getPresetRegistry()).thenReturn(registry);
    when(plugin.getItemCatalogRegistry()).thenReturn(catalogRegistry);
    when(plugin.getCatalogRegistry()).thenReturn(catalogRegistry);
    when(engine.beginReload()).thenReturn(true);

    cmd = new ReloadCommand(plugin);
  }

  @Test
  void theLinkToTheProxyIsReloadedOnceTheNewConfigIsActive() {
    var link = mock(ProxyLink.class);
    when(plugin.getProxyLink()).thenReturn(link);
    cmd.executeReload(mock(CommandSender.class));
    var order = inOrder(loader, link);
    order.verify(loader).publishReload(same(preparedConfig), any(Runnable.class));
    order.verify(link).reload();
  }

  @Test
  void aRejectedReloadLeavesTheLinkAlone() {
    var link = mock(ProxyLink.class);
    when(plugin.getProxyLink()).thenReturn(link);
    when(loader.prepareReload()).thenThrow(new IllegalArgumentException("broken"));
    cmd.executeReload(mock(CommandSender.class));
    verify(link, never()).reload();
  }

  @Test
  void reloadReRegistersFallbackChatListenerAtChangedPriority()
      throws ReflectiveOperationException {
    doCallRealMethod().when(plugin).refreshChatListenerPriority();
    when(loader.getPromptConfig()).thenReturn(promptConfig);
    when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    var router = new dev.cyr1en.promptpaper.hook.ChatInputRouter(plugin, screenManager);
    var routerField = CommandPrompter.class.getDeclaredField("chatInputRouter");
    routerField.setAccessible(true);
    routerField.set(plugin, router);
    try {
      router.attach(hooks);
      assertEquals(List.of(EventPriority.LOWEST), fallbackChatPriorities());

      when(promptConfig.responseListenerPriority()).thenReturn("HIGH");
      cmd.executeReload(mock(CommandSender.class));

      assertEquals(List.of(EventPriority.HIGH), fallbackChatPriorities());
    } finally {
      router.detach();
      AsyncChatEvent.getHandlerList().unregister((Plugin) plugin);
    }
  }

  private List<EventPriority> fallbackChatPriorities() {
    return Arrays.stream(AsyncChatEvent.getHandlerList().getRegisteredListeners())
        .filter(registration -> registration.getPlugin() == plugin)
        .map(RegisteredListener::getPriority)
        .toList();
  }

  @Test
  void reloadSuccessSendsSuccessMessage() {
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    verify(loader).prepareReload();
    verify(engine).prepareParser(config);
    verify(registry).prepareReload(config.templateSyntax());
    verify(catalogRegistry).prepareReload();
    verify(loader).publishReload(same(preparedConfig), any(Runnable.class));
    verify(engine).publishParser(preparedParser);
    verify(registry).publishReload(preparedPresets);
    verify(catalogRegistry).publishReload(preparedCatalog);
    verify(sender, times(1)).sendMessage(any(Component.class));
    verify(engine, times(1)).endReload();
  }

  @Test
  void sharedPresetsAreCheckedAgainstTheSettingsThatWereJustLoaded() {
    cmd.executeReload(mock(CommandSender.class));

    var order = org.mockito.Mockito.inOrder(loader, registry);
    order.verify(loader).publishReload(same(preparedConfig), any(Runnable.class));
    order.verify(registry).mergeShared();
  }

  @Test
  void reloadCancelsActiveSessionsBeforeReloading() {
    var player = createPlayer("OnlinePlayer");

    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    verify(screenManager, times(1))
        .cancelAll(player, dev.cyr1en.promptpaper.engine.CancellationMode.DISCARD_ONLY, true);
    verify(engine, times(1)).discardAll();
    verify(loader).prepareReload();
    verify(engine).publishParser(preparedParser);
    verify(registry).publishReload(preparedPresets);
    verify(catalogRegistry).publishReload(preparedCatalog);
    verify(engine, times(1)).endReload();
  }

  @Test
  void reloadFailureSendsErrorMessage() {
    doThrow(new RuntimeException("boom")).when(loader).prepareReload();

    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    verify(sender, times(1)).sendMessage(any(Component.class));
    verify(loader, never()).publishReload(any(), any(Runnable.class));
    verify(engine, never()).publishParser(any());
    verify(engine, times(1)).endReload();
  }

  @Test
  void invalidFilesRejectTheReloadBeforeAnySessionOrExecutionIsTornDown() {
    var player = createPlayer("BusyPlayer");
    var coordinator = mock(dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator.class);
    when(plugin.getExecutionCoordinator()).thenReturn(coordinator);
    var failures =
        List.<Runnable>of(
            () -> doThrow(new RuntimeException("bad config")).when(loader).prepareReload(),
            () ->
                doThrow(new PresetRegistry.PresetLoadException("bad json", null))
                    .when(registry)
                    .prepareReload(any(TemplateSyntax.class)),
            () ->
                doThrow(new ItemCatalogException("bad yaml")).when(catalogRegistry).prepareReload(),
            () ->
                doThrow(new IllegalStateException("mapping collides"))
                    .when(loader)
                    .validateMappings(same(preparedConfig)));
    for (var failure : failures) {
      setUp();
      when(plugin.getExecutionCoordinator()).thenReturn(coordinator);
      failure.run();
      var sender = mock(CommandSender.class);
      when(sender.getName()).thenReturn("TestUser");

      cmd.executeReload(sender);
      server.getScheduler().performTicks(2);

      verify(screenManager, never())
          .cancelAll(same(player), any(), org.mockito.ArgumentMatchers.anyBoolean());
      verify(engine, never()).discardAll();
      verify(engine, never()).discard(any());
      verify(coordinator, never()).cancelAll();
      verify(loader, never()).publishReload(any(), any(Runnable.class));
      verify(sender, times(1)).sendMessage(any(Component.class));
      verify(engine, times(1)).endReload();
    }
  }

  @Test
  void reloadFailureDetailIsEscapedBeforeMiniMessageParsesIt() {
    doThrow(new RuntimeException("Invalid prompt preset id '<red>vip<reset>'"))
        .when(loader)
        .prepareReload();
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    var captor = org.mockito.ArgumentCaptor.forClass(Placeholder[].class);
    verify(reloadI18n).get(eq("command.reload.failed"), isNull(), captor.capture());
    var error = captor.getValue()[0];
    assertEquals("error", error.key());
    assertEquals("Invalid prompt preset id '\\<red>vip\\<reset>'", error.value());
    var rendered =
        net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
            .deserialize("<red>Failed to reload: " + error.value() + "</red>");
    assertEquals(
        "Failed to reload: Invalid prompt preset id '<red>vip<reset>'",
        net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
            .serialize(rendered));
  }

  @Test
  void initiatorsOfCancelledInFlightExecutionsAreTold() {
    var waiting = createPlayer("WaitingOnApproval");
    var bystander = createPlayer("Bystander");
    var instance = mock(dev.cyr1en.promptpaper.execution.runtime.ExecutionPlanInstance.class);
    when(instance.getInitiatorUuid()).thenReturn(waiting.getUniqueId());
    var executions = mock(dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry.class);
    when(executions.getAllActive()).thenReturn(List.of(instance));
    when(plugin.getExecutionRegistry()).thenReturn(executions);
    when(reloadI18n.get(eq("command.reload.execution_cancelled"), same(waiting)))
        .thenReturn(Component.text("Your pending command was cancelled."));
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);
    server.getScheduler().performTicks(2);

    assertEquals("Your pending command was cancelled.", waiting.nextMessage());
    assertNull(bystander.nextMessage());
  }

  @Test
  void aCommandThatTheProxyMayStillRunIsNotCalledCancelled() {
    var atProxy = createPlayer("AtProxy");
    var gated = createPlayer("WaitingOnApproval");
    var alone = createPlayer("WithoutProxy");
    network.link(atProxy, "lobby");
    network.link(gated, "lobby");
    var inFlight =
        List.of(
            inFlight(atProxy, ExecutionStage.PRIMARY_DISPATCH),
            inFlight(gated, ExecutionStage.PRE_DISPATCH_GATES),
            inFlight(alone, ExecutionStage.PRIMARY_DISPATCH));
    var executions = mock(ExecutionRegistry.class);
    when(executions.getAllActive()).thenReturn(inFlight);
    when(plugin.getExecutionRegistry()).thenReturn(executions);
    when(reloadI18n.get(eq("command.reload.execution_cancelled"), any(Player.class)))
        .thenReturn(Component.text("Cancelled."));
    when(reloadI18n.get(eq("network.command.unconfirmed"), any(Player.class)))
        .thenReturn(Component.text("Unconfirmed."));
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);
    server.getScheduler().performTicks(2);

    assertEquals("Unconfirmed.", atProxy.nextMessage());
    assertNull(atProxy.nextMessage());
    assertEquals("Cancelled.", gated.nextMessage());
    assertEquals("Cancelled.", alone.nextMessage());
  }

  @Test
  void aCommandThatHasRunIsNotCalledCancelledBecauseMoreWasToCome() {
    var paying = createPlayer("WaitingForADelay");
    var inFlight = List.of(inFlight(paying, ExecutionStage.POST_ACTIONS));
    var executions = mock(ExecutionRegistry.class);
    when(executions.getAllActive()).thenReturn(inFlight);
    when(plugin.getExecutionRegistry()).thenReturn(executions);
    when(reloadI18n.get(eq("command.reload.post_cancelled"), same(paying)))
        .thenReturn(Component.text("What was to follow was cancelled."));
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);
    server.getScheduler().performTicks(2);

    assertEquals("What was to follow was cancelled.", paying.nextMessage());
    assertNull(paying.nextMessage());
  }

  private static ExecutionPlanInstance inFlight(Player player, ExecutionStage stage) {
    var instance = mock(ExecutionPlanInstance.class);
    when(instance.getInitiatorUuid()).thenReturn(player.getUniqueId());
    when(instance.getStage()).thenReturn(stage);
    return instance;
  }

  @Test
  void approversOfCancelledPendingApprovalsAreTold() {
    var approver = createPlayer("Approver");
    var bystander = createPlayer("Bystander");
    var approvals = mock(dev.cyr1en.promptpaper.approval.ApprovalCoordinator.class);
    when(approvals.pendingApprovalTargets()).thenReturn(java.util.Set.of(approver.getUniqueId()));
    when(plugin.getApprovalCoordinator()).thenReturn(approvals);
    when(reloadI18n.get(eq("command.reload.approval_cancelled"), same(approver)))
        .thenReturn(Component.text("The approval request was cancelled."));
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);
    server.getScheduler().performTicks(2);

    assertEquals("The approval request was cancelled.", approver.nextMessage());
    assertNull(bystander.nextMessage());
  }

  @Test
  void reloadSucceedsEvenWhenRegistryIsNull() {
    // Defensive: a fresh / early reload where the registry has not yet been wired should
    // still succeed for the config side. The reload command must not NPE.
    when(plugin.getPresetRegistry()).thenReturn(null);

    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    verify(loader).prepareReload();
    verify(engine).publishParser(preparedParser);
    verify(catalogRegistry).publishReload(preparedCatalog);
    verify(sender, times(1)).sendMessage(any(Component.class));
    verify(engine, times(1)).endReload();
  }

  @Test
  void reloadSucceedsEvenWhenCatalogRegistryIsNull() {
    // Defensive: a fresh / early reload where the item catalog registry has not yet been wired
    // should
    // still succeed for other components. The reload command must not NPE.
    when(plugin.getItemCatalogRegistry()).thenReturn(null);

    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    verify(loader).prepareReload();
    verify(engine).publishParser(preparedParser);
    verify(registry).publishReload(preparedPresets);
    verify(sender, times(1)).sendMessage(any(Component.class));
    verify(engine, times(1)).endReload();
  }

  @Test
  void presetRegistryFailureSurfacesAsReloadError() {
    // If preset preparation fails, no staged runtime state may be published.
    doThrow(new PresetRegistry.PresetLoadException("bad json", new RuntimeException()))
        .when(registry)
        .prepareReload(any(TemplateSyntax.class));

    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    verify(loader).prepareReload();
    verify(engine).prepareParser(config);
    verify(registry).prepareReload(config.templateSyntax());
    verify(catalogRegistry, never()).prepareReload();
    verify(loader, never()).publishReload(any(), any(Runnable.class));
    verify(engine, never()).publishParser(any());
    verify(registry, never()).publishReload(any());
    verify(catalogRegistry, never()).publishReload(any());
    // Exactly one error message is sent; success message must not be sent.
    verify(sender, times(1)).sendMessage(any(Component.class));
    verify(engine, times(1)).endReload();
  }

  @Test
  void catalogRegistryFailureSurfacesAsReloadError() {
    // If catalog preparation fails, the already prepared config/presets stay unpublished.
    doThrow(new ItemCatalogException("bad yaml")).when(catalogRegistry).prepareReload();

    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    verify(loader).prepareReload();
    verify(engine).prepareParser(config);
    verify(registry).prepareReload(config.templateSyntax());
    verify(catalogRegistry).prepareReload();
    verify(loader, never()).publishReload(any(), any(Runnable.class));
    verify(engine, never()).publishParser(any());
    verify(registry, never()).publishReload(any());
    verify(catalogRegistry, never()).publishReload(any());
    // Exactly one error message is sent; success message must not be sent.
    verify(sender, times(1)).sendMessage(any(Component.class));
    verify(engine, times(1)).endReload();
  }

  @Test
  void reloadRequestIsRejectedWhenAnotherBarrierIsActive() {
    when(engine.beginReload()).thenReturn(false);
    when(engine.isReloadInProgress()).thenReturn(true);
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    verify(loader, never()).prepareReload();
    verify(engine, never()).endReload();
    verify(sender, times(1)).sendMessage(any(Component.class));
  }

  @Test
  void realReloadGateClearsAfterFailure() {
    var realEngine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(realEngine);
    when(plugin.getScreenManager()).thenReturn(null);
    doThrow(new RuntimeException("boom")).when(loader).prepareReload();
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    assertFalse(realEngine.isReloadInProgress());
  }

  @Test
  void realReloadGateClearsAfterSuccess() {
    var realEngine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(realEngine);
    when(plugin.getScreenManager()).thenReturn(null);
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    assertFalse(realEngine.isReloadInProgress());
  }

  @Test
  void realReloadGateClearsAfterCatalogFailure() {
    var realEngine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(realEngine);
    when(plugin.getScreenManager()).thenReturn(null);
    doThrow(new ItemCatalogException("bad catalog")).when(catalogRegistry).prepareReload();
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("TestUser");

    cmd.executeReload(sender);

    assertFalse(realEngine.isReloadInProgress());
  }

  /** Runs the reload against real files in a folder, starting from these validator sections. */
  private PromptEngine useRealLoader(Path folder, JsRuntime js, String sections)
      throws IOException {
    when(plugin.getDataFolder()).thenReturn(folder.toFile());
    writeValidators(folder, sections);
    loader = new PaperConfigLoader(plugin, js);
    loader.awaitValidators();
    when(plugin.getConfigLoader()).thenReturn(loader);
    var realEngine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(realEngine);
    return realEngine;
  }

  private static void writeValidators(Path folder, String sections) throws IOException {
    Files.writeString(folder.resolve("prompt-config.yml"), "Input-Validation:\n" + sections);
  }

  private boolean accepts(String alias, String answer) {
    return loader.snapshot().validators().bind(alias, null, plugin).validate(answer);
  }

  private static String script(String alias, String expression) {
    return "  %1$s: {Alias: %1$s, JS-Expression: '%2$s'}\n".formatted(alias, expression);
  }

  private static final String DIGITS = "  Digits: {Alias: digits, Regex: '[0-9]+'}\n";

  @Test
  void withoutAScriptEngineAReloadThatAddsAJsValidatorIsRefused(@TempDir Path folder)
      throws IOException {
    var realEngine = useRealLoader(folder, JsRuntime.withoutEngine(), DIGITS + script("old", "1"));
    var live = loader.snapshot();
    createPlayer("BusyPlayer");

    for (var added : List.of(script("range", "true"), script("digits", "true"))) {
      var digits = added.contains("digits") ? "" : DIGITS;
      writeValidators(folder, digits + script("old", "1") + added);
      var sender = mock(CommandSender.class);

      cmd.executeReload(sender);
      server.getScheduler().performTicks(2);

      assertSame(live, loader.snapshot());
      assertFalse(realEngine.isReloadInProgress());
      verify(screenManager, never())
          .cancelAll(any(Player.class), any(), org.mockito.ArgumentMatchers.anyBoolean());
      verify(registry, never()).publishReload(any());
      verify(sender, times(1)).sendMessage(any(Component.class));
    }
    assertTrue(accepts("digits", "12"));
  }

  /** Nothing was compiled before this reload, so only its own compile can notice the engine. */
  @Test
  void withoutAScriptEngineAReloadThatAddsTheFirstJsValidatorIsRefused(@TempDir Path folder)
      throws IOException {
    var realEngine = useRealLoader(folder, JsRuntime.withoutEngine(), DIGITS);
    var live = loader.snapshot();
    createPlayer("BusyPlayer");
    writeValidators(folder, DIGITS + script("range", "true"));
    var sender = mock(CommandSender.class);

    cmd.executeReload(sender);
    server.getScheduler().performTicks(2);

    assertSame(live, loader.snapshot());
    assertFalse(realEngine.isReloadInProgress());
    verify(screenManager, never())
        .cancelAll(any(Player.class), any(), org.mockito.ArgumentMatchers.anyBoolean());
    verify(registry, never()).publishReload(any());
    verify(sender, times(1)).sendMessage(any(Component.class));
  }

  @Test
  void withoutAScriptEngineAReloadThatEditsAJsValidatorIsAccepted(@TempDir Path folder)
      throws IOException {
    var realEngine = useRealLoader(folder, JsRuntime.withoutEngine(), script("range", "true"));
    var live = loader.snapshot();
    writeValidators(folder, DIGITS + script("range", "%prompt_input% > 1"));

    cmd.executeReload(mock(CommandSender.class));

    assertNotSame(live, loader.snapshot());
    assertFalse(realEngine.isReloadInProgress());
    assertTrue(accepts("digits", "12"));
    assertFalse(accepts("range", "12"));
  }

  @Test
  void aReloadMayAddTheFirstJsValidatorWhenTheEngineIsThere(@TempDir Path folder)
      throws IOException {
    useRealLoader(folder, new JsRuntime(), DIGITS);
    writeValidators(folder, script("range", "%prompt_input% > 1"));

    cmd.executeReload(mock(CommandSender.class));

    assertTrue(accepts("range", "12"));
    assertFalse(accepts("range", "1"));
  }

  /**
   * On Folia a reload runs beside answers. Its compile waits while the shared engine answers a
   * script, and another script may run a preset command, which needs the preset registry.
   */
  @Test
  void aReloadThatWaitsToCompileLeavesThePresetRegistryFree(@TempDir Path folder) throws Exception {
    var file = folder.resolve("prompt-config.yml");
    var range = "Input-Validation:\n  Range: {Alias: range, JS-Expression: '%prompt_input% > 1'}\n";
    when(plugin.getDataFolder()).thenReturn(folder.toFile());
    Files.writeString(file, range);
    var js = spy(new JsRuntime());
    var realLoader = new PaperConfigLoader(plugin, js);
    realLoader.awaitValidators();
    when(plugin.getConfigLoader()).thenReturn(realLoader);
    var realEngine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(realEngine);
    Files.writeString(file, range.replace("> 1", "> 2"));
    var live = realLoader.snapshot();
    var compiling = new CountDownLatch(1);
    var engineIsFree = new CountDownLatch(1);
    doAnswer(
            compile -> {
              compiling.countDown();
              engineIsFree.await();
              return compile.callRealMethod();
            })
        .when(js)
        .compile(anyString(), anyString());
    var sender = mock(CommandSender.class);

    var reload = Thread.ofPlatform().daemon().name("reload").start(() -> cmd.executeReload(sender));
    try {
      while (!compiling.await(1, TimeUnit.MILLISECONDS)) {
        assertTrue(reload.isAlive(), "the reload ended before it compiled");
      }
      assertSame(live, realLoader.snapshot(), "nothing is published before it is compiled");
      var presetCommand =
          new FutureTask<>(
              () -> {
                synchronized (registry) {
                  return engineIsFree.getCount() == 1;
                }
              });
      Thread.ofPlatform().daemon().name("preset command").start(presetCommand);
      assertTrue(
          presetCommand.get(1, TimeUnit.MINUTES),
          "the preset registry was free while the reload waited to compile");
    } finally {
      engineIsFree.countDown();
    }
    reload.join(TimeUnit.MINUTES.toMillis(1));
    assertFalse(reload.isAlive());
    var validators = realLoader.snapshot().validators();
    assertTrue(validators.bind("range", null, plugin).validate("3"));
    assertFalse(validators.bind("range", null, plugin).validate("2"));
  }

  @Test
  void buildReturnsNonNullLiteralNode() {
    assertNotNull(cmd.build());
  }

  @Test
  void allowedRequiresPermission() {
    var noPerm = mock(CommandSender.class);
    when(noPerm.hasPermission("promptpaper.reload")).thenReturn(false);
    assertFalse(cmd.allowed(noPerm));

    var withPerm = mock(CommandSender.class);
    when(withPerm.hasPermission("promptpaper.reload")).thenReturn(true);
    assertTrue(cmd.allowed(withPerm));
  }

  @Test
  void nonregionalFeedbackUsesGlobalScheduler() {
    var globalScheduler = mock(dev.cyr1en.promptpaper.util.Scheduler.class);
    when(plugin.getScheduler()).thenReturn(globalScheduler);
    var sender = mock(CommandSender.class);
    doAnswer(
            invocation -> {
              ((Runnable) invocation.getArgument(0)).run();
              return null;
            })
        .when(globalScheduler)
        .runSync(any(Runnable.class));

    cmd.sendResult(sender, null, "command.reload.success");

    verify(globalScheduler, times(1)).runSync(any(Runnable.class));
    verify(sender, times(1)).sendMessage(Component.text("Configuration reloaded."));
    // Console senders must be localized with a null (context-free) i18n context.
    verify(reloadI18n).get(eq("command.reload.success"), isNull(), any(Placeholder[].class));
  }

  @Test
  void blockFeedbackUsesTheBlockRegionScheduler() {
    var regionScheduler = mock(RegionScheduler.class);
    var sender = mock(BlockCommandSender.class);
    var location = new Location(null, 10, 64, 10);
    when(regionScheduler.run(eq(plugin), eq(location), any()))
        .thenReturn(mock(ScheduledTask.class));

    try (var mockedBukkit = org.mockito.Mockito.mockStatic(Bukkit.class)) {
      mockedBukkit.when(Bukkit::getRegionScheduler).thenReturn(regionScheduler);

      cmd.sendResult(sender, location, "command.reload.failed", Placeholder.of("error", "boom"));
    }

    verify(regionScheduler, times(1)).run(eq(plugin), eq(location), any());
    verify(sender, never()).sendMessage(any(Component.class));
    // Block senders must be localized with a null (context-free) i18n context.
    verify(reloadI18n).get(eq("command.reload.failed"), isNull(), any(Placeholder[].class));
  }

  // ========================= Issue #99: player vs console context =========================

  /**
   * Issue #99: a player-run reload localizes the success message with that player as the i18n
   * context (so PaperI18n/PapiExpander can expand {@code %...%}); the player must receive the
   * result.
   */
  @Test
  void playerReloadSuccessLocalizesWithPlayerContext() {
    var player = createPlayer("Reloader");

    cmd.executeReload(player);

    verify(reloadI18n).get(eq("command.reload.success"), same(player));
    verify(catalogRegistry).publishReload(preparedCatalog);
    String message = player.nextMessage();
    assertNotNull(message, "the player must receive the reload success message");
    assertTrue(message.contains("reloaded"), "was: " + message);
    verify(engine, times(1)).endReload();
  }

  /**
   * Issue #99: a player-run reload that fails still localizes the failure message with the player
   * as the i18n context.
   */
  @Test
  void playerReloadFailureLocalizesWithPlayerContext() {
    doThrow(new RuntimeException("boom")).when(loader).prepareReload();
    var player = createPlayer("Reloader");

    cmd.executeReload(player);

    verify(reloadI18n).get(eq("command.reload.failed"), same(player), any(Placeholder[].class));
    String message = player.nextMessage();
    assertNotNull(message, "the player must receive the reload failure message");
    verify(engine, times(1)).endReload();
  }

  /**
   * Issue #99: an early reload rejection (barrier already held) is sent directly to the player, so
   * it must use the player i18n context.
   */
  @Test
  void playerReloadRejectionLocalizesWithPlayerContext() {
    when(engine.beginReload()).thenReturn(false);
    when(engine.isReloadInProgress()).thenReturn(true);
    var player = createPlayer("Reloader");

    cmd.executeReload(player);

    verify(reloadI18n).get(eq("command.reload.failed"), same(player), any(Placeholder[].class));
    String message = player.nextMessage();
    assertNotNull(message, "the player must receive the rejection message");
    verify(engine, never()).endReload();
  }

  /**
   * Issue #99: a console-run reload must NOT receive a player i18n context — the full-signature
   * overload is invoked with a null context.
   */
  @Test
  void consoleReloadSuccessUsesNullContext() {
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("Console");

    cmd.executeReload(sender);

    verify(reloadI18n).get(eq("command.reload.success"), isNull(), any(Placeholder[].class));
    verify(reloadI18n, never()).get(eq("command.reload.success"), any(Player.class));
    verify(catalogRegistry).publishReload(preparedCatalog);
    verify(sender, times(1)).sendMessage(any(Component.class));
    verify(engine, times(1)).endReload();
  }
}

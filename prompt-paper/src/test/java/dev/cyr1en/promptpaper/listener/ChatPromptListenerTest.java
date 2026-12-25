package dev.cyr1en.promptpaper.listener;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerChatEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class ChatPromptListenerTest extends MockBukkitTest {

  private ScreenManager screenManager;
  private ChatPromptListener listener;

  @BeforeEach
  void setUpListener() {
    screenManager = org.mockito.Mockito.mock(ScreenManager.class);
    listener = new ChatPromptListener(plugin, screenManager);
  }

  @AfterEach
  void unregisterChatListeners() {
    // Handler lists are static; keep registrations from leaking into other tests.
    HandlerList.unregisterAll((Plugin) plugin);
    for (var other : server.getPluginManager().getPlugins()) HandlerList.unregisterAll(other);
  }

  @Test
  void priorityDefaultsToLowest() {
    when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    assertEquals(EventPriority.LOWEST, listener.resolvePriority());
  }

  @Test
  void priorityParsesHigh() {
    when(promptConfig.responseListenerPriority()).thenReturn("HIGH");
    assertEquals(EventPriority.HIGH, listener.resolvePriority());
  }

  @Test
  void invalidPriorityFallsBackToLowest() {
    when(promptConfig.responseListenerPriority()).thenReturn("INVALID");
    assertEquals(EventPriority.LOWEST, listener.resolvePriority());
  }

  @Test
  void nullPriorityFallsBackToLowest() {
    when(promptConfig.responseListenerPriority()).thenReturn(null);
    assertEquals(EventPriority.LOWEST, listener.resolvePriority());
  }

  @Test
  void lowercasePriorityParsesUnderTurkishLocale() {
    var previous = java.util.Locale.getDefault();
    try {
      java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"));
      when(promptConfig.responseListenerPriority()).thenReturn("highest");
      assertEquals(EventPriority.HIGHEST, listener.resolvePriority());
      when(promptConfig.responseListenerPriority()).thenReturn("monitor");
      assertEquals(EventPriority.MONITOR, listener.resolvePriority());
    } finally {
      java.util.Locale.setDefault(previous);
    }
  }

  @Test
  void chatAnswerIsForwardedAsTypedWithoutMiniMessageEscaping() {
    when(screenManager.hasChatScreen(any())).thenReturn(true);
    var player = createPlayer();
    var typed = "I <3 you \\o/ C:\\maps\\spawn <red>x";
    var event = chatEvent(player, typed);

    listener.onPlayerChat(event);

    assertTrue(event.isCancelled());
    org.mockito.Mockito.verify(screenManager).handleChatInput(player, typed);
  }

  @Test
  void chatEventWithNoChatScreenIsNotCancelled() {
    when(screenManager.hasChatScreen(any())).thenReturn(false);
    var player = createPlayer();
    var event = chatEvent(player, "hello");
    listener.onPlayerChat(event);

    assertFalse(event.isCancelled());
  }

  @Test
  void queuedChatCannotAnswerReplacementSession() {
    when(config.promptTimeout()).thenReturn(0);
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    var player = spy(createPlayer());
    var queued = new ArrayList<Consumer<ScheduledTask>>();
    var entityScheduler = mock(EntityScheduler.class);
    doReturn(entityScheduler).when(player).getScheduler();
    when(entityScheduler.run(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              queued.add(invocation.getArgument(1));
              return mock(ScheduledTask.class);
            });
    var engine = new PromptEngine(plugin, scheduler);
    var factory = new PromptFactory(plugin);
    var manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            factory::createFromTag,
            p -> PlayerExecutor.forPlayer(plugin, p, ignored -> false));
    var realListener = new ChatPromptListener(plugin, manager);
    manager.startSession(player, "old <value>");
    var event = chatEvent(player, "old-answer");

    realListener.onPlayerChat(event);
    assertTrue(event.isCancelled());
    assertEquals(1, queued.size());
    manager.cancelAll(player);
    manager.startSession(player, "new <first> <second>");
    while (!queued.isEmpty()) queued.removeFirst().accept(mock(ScheduledTask.class));

    assertEquals(List.of(), engine.getSession(player).orElseThrow().answers());
    realListener.onPlayerChat(chatEvent(player, "fresh-answer"));
    while (!queued.isEmpty()) queued.removeFirst().accept(mock(ScheduledTask.class));
    assertEquals(List.of("fresh-answer"), engine.getSession(player).orElseThrow().answers());
  }

  @Test
  void noLegacyHandlerWhenNoOtherPluginListensOnLegacyChat() {
    when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    listener.refreshRegistration();

    assertFalse(listener.registerLegacyHandlerIfNeeded());

    assertEquals(0, ownRegistrations(AsyncPlayerChatEvent.getHandlerList()));
    assertEquals(0, ownRegistrations(PlayerChatEvent.getHandlerList()));
    assertEquals(0, AsyncPlayerChatEvent.getHandlerList().getRegisteredListeners().length);
  }

  @Test
  void legacyListenerOfAnotherPluginNeverSeesTheAnswerAndPromptGetsItOnce() throws Exception {
    when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    when(screenManager.hasChatScreen(any())).thenReturn(true);
    var seenByOther = registerOtherLegacyListener(AsyncPlayerChatEvent.class);
    listener.refreshRegistration();
    assertTrue(listener.registerLegacyHandlerIfNeeded());
    var player = createPlayer();

    var legacy = chatLikePaper(player, "my answer");

    assertEquals(List.of(), seenByOther);
    assertTrue(legacy.isCancelled());
    assertTrue(legacy.getRecipients().isEmpty());
    verify(screenManager, times(1)).handleChatInput(any(), any());
    verify(screenManager).handleChatInput(player, "my answer");
  }

  @Test
  void legacyListenerOfAnotherPluginStillSeesChatWhenNoPromptIsOpen() throws Exception {
    when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    when(screenManager.hasChatScreen(any())).thenReturn(false);
    var seenByOther = registerOtherLegacyListener(AsyncPlayerChatEvent.class);
    listener.refreshRegistration();
    assertTrue(listener.registerLegacyHandlerIfNeeded());
    var player = createPlayer();

    var legacy = chatLikePaper(player, "hello all");

    assertEquals(List.of("hello all"), seenByOther);
    assertFalse(legacy.isCancelled());
    assertTrue(legacy.getRecipients().contains(player));
    verify(screenManager, times(0)).handleChatInput(any(), any());
  }

  @Test
  void modernHandlerDoesNotTakeALegacyCapturedAnswerAgainEvenIfUncancelled() {
    when(screenManager.hasChatScreen(any())).thenReturn(true);
    var player = createPlayer();
    var legacy = new AsyncPlayerChatEvent(true, player, "secret", new HashSet<>(Set.of(player)));

    listener.onLegacyChat(legacy);
    legacy.setCancelled(false); // a later legacy listener that ignores cancellation un-cancels it
    var modern = chatEvent(player, legacy.getMessage());
    listener.onPlayerChat(modern);

    assertTrue(modern.isCancelled());
    verify(screenManager, times(1)).handleChatInput(player, "secret");

    // The next message is a fresh one and is taken normally.
    listener.onPlayerChat(chatEvent(player, "next"));
    verify(screenManager).handleChatInput(player, "next");
  }

  @Test
  void legacyHandlerIsAddedWhenAnotherPluginStartsListeningAfterSetupAndStays() {
    assertFalse(listener.registerLegacyHandlerIfNeeded());
    var other = MockBukkit.createMockPlugin("LaterChatPlugin");
    registerOtherLegacyListener(other, PlayerChatEvent.class);

    assertTrue(listener.registerLegacyHandlerIfNeeded());
    assertTrue(listener.registerLegacyHandlerIfNeeded());
    assertEquals(1, ownRegistrations(AsyncPlayerChatEvent.getHandlerList()));
    assertEquals(
        EventPriority.LOWEST,
        Arrays.stream(AsyncPlayerChatEvent.getHandlerList().getRegisteredListeners())
            .filter(registration -> registration.getPlugin() == plugin)
            .findFirst()
            .orElseThrow()
            .getPriority());

    HandlerList.unregisterAll(other);
    assertTrue(listener.registerLegacyHandlerIfNeeded());
    assertEquals(1, ownRegistrations(AsyncPlayerChatEvent.getHandlerList()));
  }

  /** Registers a NORMAL, ignore-cancelled legacy listener for a second plugin. */
  private List<String> registerOtherLegacyListener(Class<? extends Event> type) {
    return registerOtherLegacyListener(MockBukkit.createMockPlugin("OtherChatPlugin"), type);
  }

  private static List<String> registerOtherLegacyListener(
      Plugin other, Class<? extends Event> type) {
    var seen = new CopyOnWriteArrayList<String>();
    other
        .getServer()
        .getPluginManager()
        .registerEvent(
            type,
            new Listener() {},
            EventPriority.NORMAL,
            (registered, event) -> {
              if (event instanceof AsyncPlayerChatEvent chat) seen.add(chat.getMessage());
              if (event instanceof PlayerChatEvent chat) seen.add(chat.getMessage());
            },
            other,
            true);
    return seen;
  }

  private long ownRegistrations(HandlerList handlers) {
    return Arrays.stream(handlers.getRegisteredListeners())
        .filter(registration -> registration.getPlugin() == plugin)
        .count();
  }

  /**
   * Fires one chat message the way Paper's ChatProcessor does when legacy listeners exist: the
   * legacy event first, then the modern event carrying its cancelled flag, on one async thread.
   */
  private AsyncPlayerChatEvent chatLikePaper(Player player, String message) throws Exception {
    var legacy = new AsyncPlayerChatEvent(true, player, message, new HashSet<>(Set.of(player)));
    var failure = new AtomicReference<Throwable>();
    var thread =
        new Thread(
            () -> {
              try {
                server.getPluginManager().callEvent(legacy);
                var modern = chatEvent(player, legacy.getMessage());
                modern.setCancelled(legacy.isCancelled());
                server.getPluginManager().callEvent(modern);
              } catch (Throwable e) {
                failure.set(e);
              }
            });
    thread.start();
    thread.join();
    if (failure.get() != null) throw new AssertionError(failure.get());
    return legacy;
  }

  private static AsyncChatEvent chatEvent(Player player, String message) {
    return new AsyncChatEvent(
        true,
        player,
        Set.of(player),
        ChatRenderer.defaultRenderer(),
        Component.text(message),
        Component.text(message),
        SignedMessage.system(message, Component.text(message)));
  }
}

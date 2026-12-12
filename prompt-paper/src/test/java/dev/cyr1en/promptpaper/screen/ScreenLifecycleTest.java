package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.custom.CustomScreenHandle;
import dev.cyr1en.promptpaper.custom.SessionVerificationSnapshot;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptui.InputScreen;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class ScreenLifecycleTest extends MockBukkitTest {
  @Test
  void samePromptAndSameScreenStillRequireTheExactAttempt() {
    var player = createPlayer();
    var uuid = player.getUniqueId();
    var engine = new PromptEngine(plugin, scheduler);
    engine.intercept(player, "cmd <text>");
    var session = engine.getSession(player).orElseThrow();
    var lifecycle = new ScreenLifecycle(plugin, engine);
    var first = lifecycle.nextAttempt(uuid, session);
    var next = lifecycle.nextAttempt(uuid, session);
    var screen = mock(InputScreen.class);
    var custom = mock(CustomScreenHandle.class);
    when(custom.isActive()).thenReturn(true);
    when(custom.providerId()).thenReturn(17L);

    assertTrue(lifecycle.link(first, screen, custom));
    assertEquals(Set.of(uuid), lifecycle.playersForProvider(17L));
    assertTrue(lifecycle.link(next, screen, null));
    assertEquals(Set.of(), lifecycle.playersForProvider(17L));
    assertNull(lifecycle.currentSession(player, first));
    assertNull(lifecycle.take(first));
    assertNull(
        lifecycle.currentSession(
            player,
            new SessionVerificationSnapshot(
                uuid, session.incarnation(), session.generation(), 1, next.attemptToken())));
    assertSame(session, lifecycle.currentSession(player, next));
    assertSame(screen, lifecycle.take(next));
    assertNull(lifecycle.take(next));
    verifyNoInteractions(screen);
  }

  @Test
  void aQueuedRetryCannotReopenOrDiscardANewerPrompt() {
    var player = spy(createPlayer());
    var entity = mock(EntityScheduler.class);
    doReturn(entity).when(player).getScheduler();
    var engine = new PromptEngine(plugin, scheduler);
    var lifecycle = new ScreenLifecycle(plugin, engine);
    var retries = new ArrayList<Consumer<ScheduledTask>>();
    var retirements = new ArrayList<Runnable>();
    var events = new ArrayList<String>();
    when(entity.run(eq(plugin), any(), any()))
        .thenAnswer(
            call -> {
              retries.add(call.getArgument(1));
              retirements.add(call.getArgument(2));
              return mock(ScheduledTask.class);
            });

    engine.intercept(player, "cmd <first>");
    assertTrue(
        lifecycle.retry(player, () -> events.add("old"), () -> events.add("old retirement")));
    lifecycle.clearRetries(player.getUniqueId());
    engine.discard(player.getUniqueId());
    engine.intercept(player, "cmd <second>");
    assertTrue(
        lifecycle.retry(
            player, () -> events.add("current"), () -> events.add("current retirement")));
    retries.getFirst().accept(null);
    retirements.getFirst().run();
    retries.getLast().accept(null);
    assertEquals(List.of("current"), events);
  }
}

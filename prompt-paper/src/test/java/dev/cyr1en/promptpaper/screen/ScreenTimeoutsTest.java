package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ScreenTimeoutsTest {
  private final Plugin plugin = mock(Plugin.class);
  private final Player player = mock(Player.class);
  private final EntityScheduler scheduler = mock(EntityScheduler.class);
  private final ScreenTimeouts timeouts = new ScreenTimeouts(plugin);
  private final UUID uuid = UUID.randomUUID();
  private final List<String> events = new ArrayList<>();

  @BeforeEach
  void setup() {
    when(player.getUniqueId()).thenReturn(uuid);
    when(player.getScheduler()).thenReturn(scheduler);
  }

  @Test
  void replacingTimeoutInvalidatesBothOldCallbacksAndCurrentFiresOnce() {
    var timers = new ArrayList<Consumer<ScheduledTask>>();
    var retirements = new ArrayList<Runnable>();
    var first = mock(ScheduledTask.class);
    var second = mock(ScheduledTask.class);
    when(scheduler.runDelayed(eq(plugin), any(), any(), eq(60L)))
        .thenAnswer(
            call -> {
              timers.add(call.getArgument(1));
              retirements.add(call.getArgument(2));
              return timers.size() == 1 ? first : second;
            });
    timeouts.schedule(player, 3, () -> events.add("old"), () -> events.add("old retirement"));
    timeouts.schedule(
        player, 3, () -> events.add("current"), () -> events.add("current retirement"));

    verify(first).cancel();
    timers.getFirst().accept(first);
    retirements.getFirst().run();
    timers.getLast().accept(second);
    timers.getLast().accept(second);
    retirements.getLast().run();
    assertEquals(List.of("current"), events);
  }

  @Test
  void cancelledBeforeRegistrationReturnsReleasesTheLateHandle() {
    var task = mock(ScheduledTask.class);
    when(scheduler.runDelayed(eq(plugin), any(), any(), eq(20L)))
        .thenAnswer(
            call -> {
              timeouts.cancel(uuid);
              call.<Runnable>getArgument(2).run();
              return task;
            });

    timeouts.schedule(player, 1, () -> events.add("timeout"), () -> events.add("retired"));

    verify(task).cancel();
    assertEquals(List.of(), events);
  }

  @Test
  void inlineRetirementPlusNullHandleOrExceptionDiscardsOnlyTheMatchingRegistration() {
    when(scheduler.runDelayed(eq(plugin), any(), any(), eq(20L)))
        .thenAnswer(
            call -> {
              call.<Runnable>getArgument(2).run();
              return null;
            })
        .thenThrow(new IllegalStateException("disabled"))
        .thenReturn(null);

    for (int i = 0; i < 3; i++) {
      timeouts.schedule(player, 1, () -> events.add("timeout"), () -> events.add("retired"));
    }
    assertEquals(List.of("retired", "retired", "retired"), events);
  }
}

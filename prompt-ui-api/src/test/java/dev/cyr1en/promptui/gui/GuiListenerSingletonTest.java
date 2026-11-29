package dev.cyr1en.promptui.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Server;
import org.bukkit.event.Listener;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

class GuiListenerSingletonTest {

  private static final int THREADS = 4;

  @Test
  void concurrentFirstGuisRegisterASingleListener() throws Exception {
    Field field = Gui.class.getDeclaredField("listener");
    field.setAccessible(true);
    Object previous = field.get(null);
    field.set(null, null);
    try {
      var plugin = mock(JavaPlugin.class);
      var server = mock(Server.class);
      var pluginManager = mock(PluginManager.class);
      when(plugin.getServer()).thenReturn(server);
      when(server.getPluginManager()).thenReturn(pluginManager);
      var registrations = new AtomicInteger();
      var arrived = new CountDownLatch(THREADS);
      doAnswer(
              invocation -> {
                registrations.incrementAndGet();
                arrived.countDown();
                // Hold the first registration open long enough for every other thread to reach
                // the creation check; without a guard each of them registers its own listener.
                arrived.await(200, TimeUnit.MILLISECONDS);
                return null;
              })
          .when(pluginManager)
          .registerEvents(any(Listener.class), eq(plugin));

      var start = new CountDownLatch(1);
      var threads = new ArrayList<Thread>();
      for (int i = 0; i < THREADS; i++) {
        var thread =
            new Thread(
                () -> {
                  try {
                    start.await();
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                  }
                  new AnvilGui(plugin, mock(AnvilInventory.class));
                });
        thread.start();
        threads.add(thread);
      }
      start.countDown();
      for (var thread : threads) {
        thread.join(5_000);
      }

      assertEquals(1, registrations.get());
    } finally {
      field.set(null, previous);
    }
  }
}

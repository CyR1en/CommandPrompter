package dev.cyr1en.promptpaper.hook;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.hook.hooks.BaseHook;
import dev.cyr1en.promptpaper.hook.hooks.FilterHook;
import dev.cyr1en.promptpaper.hook.hooks.PapiHook;
import dev.cyr1en.promptpaper.hook.hooks.PremiumVanishHook;
import dev.cyr1en.promptpaper.hook.hooks.SuperVanishHook;
import dev.cyr1en.promptpaper.hook.hooks.TownyHook;
import dev.cyr1en.promptpaper.hook.hooks.VanishHook;
import dev.cyr1en.promptpaper.util.PluginLogger;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.event.Listener;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HookContainerTest {

  private CommandPrompter plugin;
  private PluginLogger logger;
  private PluginManager pluginManager;

  @BeforeEach
  void setUp() {
    plugin = mock(CommandPrompter.class);
    logger = mock(PluginLogger.class);
    pluginManager = mock(PluginManager.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
  }

  @Test
  void initHooksIsIdempotentSkipsAbsentPluginsAndExposesQueries() {
    when(pluginManager.isPluginEnabled("PlaceholderAPI")).thenReturn(true);
    when(pluginManager.isPluginEnabled("Towny")).thenReturn(true);

    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getPluginManager).thenReturn(pluginManager);

      var container = new HookContainer(plugin);
      container.initHooks();
      container.initHooks(); // second call must be a no-op

      assertTrue(container.getHook(PapiHook.class).isPresent());
      assertTrue(container.getPluginHook(TownyHook.class).isPresent());
      assertEquals(Optional.of("PlaceholderAPI"), container.getTargetPlugin(PapiHook.class));
      assertEquals(Optional.of("Towny"), container.getTargetPlugin(TownyHook.class));
      assertEquals(1, container.getHooksImplementing(FilterHook.class).size());
      assertInstanceOf(TownyHook.class, container.getFirstHooked(FilterHook.class).orElseThrow());
      assertTrue(container.getHook(SuperVanishHook.class).isEmpty());
      verify(pluginManager, times(1)).isPluginEnabled("PlaceholderAPI");
    }
  }

  @Test
  void premiumVanishSuppressesDuplicateSuperVanishListenerRegistration() {
    when(pluginManager.isPluginEnabled("PremiumVanish")).thenReturn(true);
    when(pluginManager.isPluginEnabled("SuperVanish")).thenReturn(true);

    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getPluginManager).thenReturn(pluginManager);

      var container = new HookContainer(plugin);
      container.initHooks();

      assertTrue(container.getHook(PremiumVanishHook.class).isPresent());
      assertTrue(container.getHook(SuperVanishHook.class).isPresent());
      assertInstanceOf(
          PremiumVanishHook.class,
          container.getFirstHooked(VanishHook.class).orElseThrow(),
          "PremiumVanish must take priority over SuperVanish");

      var registered = new ArrayList<Listener>();
      verify(pluginManager, atLeastOnce()).registerEvents(any(Listener.class), eq(plugin));
      var captor = org.mockito.ArgumentCaptor.forClass(Listener.class);
      verify(pluginManager, times(1)).registerEvents(captor.capture(), eq(plugin));
      registered.addAll(captor.getAllValues());
      assertEquals(1, registered.size());
      assertEquals(PremiumVanishHook.class, registered.getFirst().getClass());
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void disableAllRunsInReverseOrderAndIsolatesFailures() throws Exception {
    var container = new HookContainer(plugin);
    var order = new ArrayList<String>();
    PluginHook first =
        new BaseHook(plugin) {
          @Override
          public void onDisable() {
            order.add("first");
          }
        };
    PluginHook failing =
        new BaseHook(plugin) {
          @Override
          public void onDisable() {
            order.add("failing");
            throw new IllegalStateException("disable failed");
          }
        };
    PluginHook last =
        new BaseHook(plugin) {
          @Override
          public void onDisable() {
            order.add("last");
          }
        };

    Field hooksField = HookContainer.class.getDeclaredField("hooks");
    hooksField.setAccessible(true);
    var map = (Map<Class<?>, PluginHook>) hooksField.get(container);
    map.put(PapiHook.class, first);
    map.put(TownyHook.class, failing);
    map.put(SuperVanishHook.class, last);

    assertDoesNotThrow(container::disableAll);
    assertEquals(List.of("last", "failing", "first"), order);
    verify(logger).err(contains("disable failed"));
  }
}

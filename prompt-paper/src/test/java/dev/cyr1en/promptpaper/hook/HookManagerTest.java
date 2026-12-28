package dev.cyr1en.promptpaper.hook;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.hook.capability.ChatInputProvider;
import dev.cyr1en.promptpaper.hook.capability.PlaceholderProvider;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.hook.hooks.BuiltInHooks;
import dev.cyr1en.promptpaper.hook.hooks.PapiHook;
import dev.cyr1en.promptpaper.hook.hooks.SuperVanishSupport;
import dev.cyr1en.promptpaper.hook.hooks.TownyHook;
import dev.cyr1en.promptpaper.listener.PluginDisableListener;
import dev.cyr1en.promptpaper.network.FakeNetwork;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptpaper.util.PluginLogger;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HookManagerTest {

  private CommandPrompter plugin;
  private PluginLogger logger;
  private List<Listener> registeredListeners;
  private List<Listener> unregisteredListeners;

  @BeforeEach
  void setUp() {
    plugin = mock(CommandPrompter.class);
    logger = mock(PluginLogger.class);
    when(plugin.getPluginLogger()).thenReturn(logger);
    when(plugin.isPluginActive()).thenReturn(true);
    registeredListeners = new ArrayList<>();
    unregisteredListeners = new ArrayList<>();
  }

  @Test
  void enableAllIsIdempotentSkipsAbsentPluginsAndExposesCapabilities() {
    var checks = new AtomicInteger();
    var manager =
        new HookManager(
            plugin,
            BuiltInHooks.all(),
            name -> {
              if ("PlaceholderAPI".equals(name)) checks.incrementAndGet();
              return Set.of("PlaceholderAPI", "Towny").contains(name);
            },
            (l, p) -> registeredListeners.add(l),
            l -> unregisteredListeners.add(l));

    manager.enableAll();
    manager.enableAll(); // second call must be a no-op

    assertEquals(1, checks.get());
    assertTrue(manager.isActive(PapiHook.ID));
    assertTrue(manager.isActive(TownyHook.ID));
    assertFalse(manager.isActive(SuperVanishSupport.SUPER_ID));
    assertTrue(manager.placeholders().isAvailable());
    assertEquals(2, manager.filters().activeFilters().size());
    assertFalse(manager.filters().reservedPatterns().isEmpty());
  }

  @Test
  void aVanishHookAlsoTellsTheProxyWithOrWithoutAHeadCache() {
    var network = new FakeNetwork();
    when(plugin.network()).thenReturn(network);
    var contexts = new ArrayList<HookContext>();
    var hook = HookDescriptor.standalone("vanish").activate(contexts::add).build();
    new HookManager(plugin, List.of(hook), name -> true, (l, p) -> {}, l -> {}).enableAll();
    var player = mock(Player.class);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());

    contexts.getFirst().vanishStateChanged(player, true);
    var cache = mock(HeadCache.class);
    when(plugin.getHeadCache()).thenReturn(cache);
    contexts.getFirst().vanishStateChanged(player, true);
    verify(cache).invalidate(player);
    assertEquals(List.of(player.getUniqueId(), player.getUniqueId()), network.refreshed);
  }

  @Test
  void premiumVanishSkipsSuperVanishDeclarativelyWithSingleListener() {
    var manager =
        new HookManager(
            plugin,
            List.of(SuperVanishSupport.PREMIUM, SuperVanishSupport.SUPER),
            name -> Set.of("PremiumVanish", "SuperVanish").contains(name),
            (l, p) -> registeredListeners.add(l),
            l -> unregisteredListeners.add(l));

    manager.enableAll();

    assertTrue(manager.isActive(SuperVanishSupport.PREMIUM_ID));
    assertFalse(manager.isActive(SuperVanishSupport.SUPER_ID));
    assertEquals(1, registeredListeners.size());
    assertEquals(1, manager.providers(VanishProvider.class).size());
  }

  /** The hook would otherwise fail for every player, and nobody would be listed any more. */
  @Test
  void anotherPluginNamedSuperVanishIsNotHooked() throws ReflectiveOperationException {
    var support = SuperVanishSupport.class.getName();
    var withoutApi =
        new ClassLoader(getClass().getClassLoader()) {
          @Override
          protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("de.myzelyam.")) throw new ClassNotFoundException(name);
            if (!name.startsWith(support)) return super.loadClass(name, resolve);
            var file = name.replace('.', '/') + ".class";
            try (var in = getParent().getResourceAsStream(file)) {
              var bytes = in.readAllBytes();
              return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
              throw new ClassNotFoundException(name, e);
            }
          }
        };
    var hook = (HookDescriptor) withoutApi.loadClass(support).getField("SUPER").get(null);
    var manager =
        new HookManager(
            plugin,
            List.of(hook),
            "SuperVanish"::equals,
            (l, p) -> registeredListeners.add(l),
            l -> unregisteredListeners.add(l));

    manager.enableAll();

    assertFalse(manager.isActive(SuperVanishSupport.SUPER_ID));
    assertTrue(registeredListeners.isEmpty());
    assertFalse(manager.vanish().isVanished(mock(Player.class)));
    verify(logger).warn(contains("another plugin with the same name"));
  }

  @Test
  void listenerRegistrationFailureRollsBackResourcesAndNeverPublishesHook() {
    var closed = new AtomicInteger();
    var failing =
        HookDescriptor.builder("leaky", "TargetPlugin")
            .activate(
                ctx -> {
                  ctx.onClose(closed::incrementAndGet);
                  ctx.provide(PlaceholderProvider.class, (p, t) -> "expanded");
                  ctx.registerListener(new Listener() {});
                  return true;
                })
            .build();

    var manager =
        new HookManager(
            plugin,
            List.of(failing),
            "TargetPlugin"::equals,
            (l, p) -> {
              throw new IllegalStateException("registerEvents boom");
            },
            l -> unregisteredListeners.add(l));

    manager.enableAll();

    assertFalse(manager.isActive("leaky"));
    assertFalse(manager.placeholders().isAvailable());
    assertEquals(1, closed.get(), "acquired resource must be rolled back immediately");
    assertEquals(
        1,
        unregisteredListeners.size(),
        "partially registered listener must be unregistered on registration failure");
    verify(logger).err(contains("IllegalStateException: registerEvents boom"));
  }

  @Test
  void decliningActivationRollsBackPartialResourcesAndNeverPublishesZombieHook() {
    var closed = new AtomicInteger();
    var declined =
        HookDescriptor.builder("declined", "TargetPlugin")
            .activate(
                ctx -> {
                  ctx.onClose(closed::incrementAndGet);
                  ctx.registerListener(new Listener() {});
                  ctx.provide(PlaceholderProvider.class, (p, t) -> t);
                  return false;
                })
            .build();

    var manager =
        new HookManager(
            plugin,
            List.of(declined),
            "TargetPlugin"::equals,
            (l, p) -> registeredListeners.add(l),
            l -> unregisteredListeners.add(l));

    manager.enableAll();

    assertFalse(manager.isActive("declined"));
    assertFalse(manager.placeholders().isAvailable());
    assertEquals(1, closed.get());
    assertEquals(1, unregisteredListeners.size());
    verify(logger, never()).info(contains("hooked"));
  }

  @Test
  void onPluginDisableDetachesOnlyTargetHooksUnregistersListenersAndUpdatesSnapshot() {
    var closed = new ArrayList<String>();
    var first =
        HookDescriptor.builder("alpha", "PluginA")
            .activate(
                ctx -> {
                  ctx.onClose(() -> closed.add("alpha"));
                  ctx.registerListener(new Listener() {});
                  ctx.provide(PlaceholderProvider.class, (p, t) -> "from-alpha");
                  return true;
                })
            .build();
    var second =
        HookDescriptor.builder("beta", "PluginB")
            .activate(
                ctx -> {
                  ctx.onClose(() -> closed.add("beta"));
                  ctx.provide(VanishProvider.class, p -> true);
                  return true;
                })
            .build();

    var manager =
        new HookManager(
            plugin,
            List.of(first, second),
            name -> Set.of("PluginA", "PluginB").contains(name),
            (l, p) -> registeredListeners.add(l),
            l -> unregisteredListeners.add(l));

    manager.enableAll();
    assertTrue(manager.isActive("alpha"));
    assertTrue(manager.isActive("beta"));
    assertTrue(manager.placeholders().isAvailable());

    manager.onPluginDisable("PluginA");

    assertFalse(manager.isActive("alpha"));
    assertFalse(manager.placeholders().isAvailable());
    assertEquals(List.of("alpha"), closed);
    assertEquals(1, unregisteredListeners.size());

    assertTrue(manager.isActive("beta"));
    assertTrue(manager.vanish().isVanished(mock(Player.class)));

    // Calling disableAll afterward must only disable beta (alpha was already detached once).
    manager.disableAll();
    assertEquals(List.of("alpha", "beta"), closed);
  }

  @Test
  void disableAllClearsSnapshotUnregistersListenersRunsReverseOrderIsolatesErrorsAndIsIdempotent() {
    var order = new ArrayList<String>();
    var first =
        HookDescriptor.builder("first", "P1")
            .activate(
                ctx -> {
                  ctx.onClose(() -> order.add("first"));
                  ctx.registerListener(new Listener() {});
                  ctx.provide(PlaceholderProvider.class, (p, t) -> "ok");
                  return true;
                })
            .build();
    var failing =
        HookDescriptor.builder("failing", "P2")
            .activate(
                ctx -> {
                  ctx.onClose(() -> order.add("failing-second"));
                  ctx.onClose(
                      () -> {
                        order.add("failing-first");
                        throw new IllegalStateException("disable failed");
                      });
                  return true;
                })
            .build();
    var last =
        HookDescriptor.builder("last", "P3")
            .activate(
                ctx -> {
                  ctx.onClose(() -> order.add("last"));
                  return true;
                })
            .build();

    var manager =
        new HookManager(
            plugin,
            List.of(first, failing, last),
            name -> true,
            (l, p) -> registeredListeners.add(l),
            l -> unregisteredListeners.add(l));

    manager.enableAll();
    assertDoesNotThrow(manager::disableAll);
    // Repeated disableAll must be a strict no-op.
    assertDoesNotThrow(manager::disableAll);

    assertEquals(List.of("last", "failing-first", "failing-second", "first"), order);
    assertTrue(manager.activeHookIds().isEmpty());
    assertFalse(manager.placeholders().isAvailable());
    assertEquals(1, unregisteredListeners.size());
    verify(logger).err(contains("disable failed"));
  }

  @Test
  void unwrapsInvocationTargetExceptionRootCauseWhenLoggingFailure() {
    var throwing =
        HookDescriptor.builder("wrapped", "P1")
            .activate(
                ctx -> {
                  throw new InvocationTargetException(
                      new IllegalStateException("real underlying error"));
                })
            .build();

    var manager = new HookManager(plugin, List.of(throwing), name -> true, (l, p) -> {}, l -> {});

    manager.enableAll();
    verify(logger).err(contains("IllegalStateException: real underlying error"));
  }

  @Test
  void vanishServiceComposesAllActiveProvidersAndFailsClosedOnThrowingProvider() {
    var alice = mock(Player.class);
    var bob = mock(Player.class);
    var carol = mock(Player.class);
    var dave = mock(Player.class);
    when(alice.getName()).thenReturn("Alice");
    when(bob.getName()).thenReturn("Bob");
    when(carol.getName()).thenReturn("Carol");
    when(dave.getName()).thenReturn("Dave");

    var hooks =
        HookManager.forTesting(plugin)
            .with(
                VanishProvider.class,
                p -> {
                  if (p == bob) throw new IllegalStateException("provider 1 crashed");
                  return p == alice;
                })
            .with(VanishProvider.class, p -> p == carol);

    assertTrue(hooks.vanish().isVanished(alice));
    assertTrue(
        hooks.vanish().isVanished(bob),
        "throwing vanish provider must fail closed to avoid exposing hidden players");
    assertTrue(
        hooks.vanish().isVanished(carol),
        "second vanish provider must still hide Carol when the first reports visible");
    assertFalse(hooks.vanish().isVanished(dave));

    // Sole provider throwing must also fail closed.
    var soleThrowing =
        HookManager.forTesting(plugin)
            .with(
                VanishProvider.class,
                p -> {
                  throw new LinkageError("broken vanish api");
                });
    assertTrue(soleThrowing.vanish().isVanished(dave));
    verify(logger, times(2)).warn(contains("treating player as vanished"), any(), any());
  }

  /** The link asks about every player each second, which must not fill the console. */
  @Test
  void aBrokenVanishProviderIsLoggedOnce() {
    VanishProvider broken =
        p -> {
          throw new IllegalStateException("did not start");
        };
    var vanish = HookManager.forTesting(plugin).with(VanishProvider.class, broken).vanish();
    for (int i = 0; i < 3; i++) {
      assertTrue(vanish.isVanished(mock(Player.class)));
      assertTrue(vanish.isVanished(mock(Player.class)));
    }
    verify(logger).warn(contains("Vanish provider failed"), any(), any());
  }

  /** EssentialsX and many smaller plugins have no hook here, but leave this mark. */
  @Test
  void aPlayerWhomAVanishPluginMarkedIsVanished() {
    var ann = mock(Player.class);
    var vanish = HookManager.forTesting(plugin).vanish();
    assertFalse(vanish.isVanished(ann));
    var no = new FixedMetadataValue(plugin, false);
    when(ann.getMetadata("vanished")).thenReturn(List.of(no));
    assertFalse(vanish.isVanished(ann), "they are back");
    when(ann.getMetadata("vanished")).thenReturn(List.of(no, new FixedMetadataValue(plugin, true)));
    assertTrue(vanish.isVanished(ann), "one of two plugins still hides them");
  }

  @Test
  void chatInputRouterUsesExternalProviderAndAutoFailsOverOnTargetDisable() {
    var server = mock(Server.class);
    var pm = mock(PluginManager.class);
    var configLoader = mock(PaperConfigLoader.class);
    var promptConfig = mock(PromptConfig.class);
    when(plugin.getServer()).thenReturn(server);
    when(server.getPluginManager()).thenReturn(pm);
    when(plugin.getConfigLoader()).thenReturn(configLoader);
    when(configLoader.getPromptConfig()).thenReturn(promptConfig);
    when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");

    var chatHook =
        HookDescriptor.builder("carbon", "CarbonChat")
            .activate(
                ctx -> {
                  ctx.provide(ChatInputProvider.class, () -> "CarbonChat");
                  return true;
                })
            .build();

    var manager =
        new HookManager(plugin, List.of(chatHook), "CarbonChat"::equals, (l, p) -> {}, l -> {});
    manager.enableAll();

    var router = new ChatInputRouter(plugin, mock(ScreenManager.class));
    router.attach(manager);
    assertFalse(router.isUsingFallback(), "external provider should own chat input initially");

    // When CarbonChat disables at runtime, router must automatically activate Bukkit fallback.
    manager.onPluginDisable("CarbonChat");
    assertTrue(router.isUsingFallback(), "router must fall back to Bukkit when provider detaches");

    router.detach();
    assertFalse(router.isUsingFallback());
  }

  @Test
  void pluginDisableListenerNotifiesHookManager() {
    var detached = new AtomicInteger();
    var descriptor =
        HookDescriptor.builder("demo", "DemoPlugin")
            .activate(
                ctx -> {
                  ctx.onClose(detached::incrementAndGet);
                  return true;
                })
            .build();
    var manager =
        new HookManager(plugin, List.of(descriptor), "DemoPlugin"::equals, (l, p) -> {}, l -> {});
    manager.enableAll();
    when(plugin.hooks()).thenReturn(manager);

    var target = mock(Plugin.class);
    when(target.getName()).thenReturn("DemoPlugin");
    var event = mock(PluginDisableEvent.class);
    when(event.getPlugin()).thenReturn(target);
    var listener = new PluginDisableListener(plugin, mock(ScreenManager.class));
    listener.onPluginDisable(event);

    assertFalse(manager.isActive("demo"));
    assertEquals(1, detached.get());
  }

  @Test
  void builtInHooksDescriptorsLoadWithoutOptionalPluginClassesOnClasspath() throws Exception {
    var blockedPrefixes =
        List.of(
            "org.geysermc.",
            "net.draycia.carbon.",
            "net.luckperms.",
            "de.myzelyam.",
            "org.kitteh.vanish.",
            "me.clip.placeholderapi.",
            "com.palmergames.",
            "net.william278.",
            "com.sk89q.");
    var isolated =
        new ClassLoader(getClass().getClassLoader()) {
          @Override
          protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            for (var prefix : blockedPrefixes) {
              if (name.startsWith(prefix)) throw new ClassNotFoundException(name);
            }
            if (!name.startsWith("dev.cyr1en.promptpaper.hook.hooks.")) {
              return super.loadClass(name, resolve);
            }
            var loaded = findLoadedClass(name);
            if (loaded != null) return loaded;
            try (var stream = getResourceAsStream(name.replace('.', '/') + ".class")) {
              if (stream == null) throw new ClassNotFoundException(name);
              byte[] bytes = stream.readAllBytes();
              var type = defineClass(name, bytes, 0, bytes.length);
              if (resolve) resolveClass(type);
              return type;
            } catch (java.io.IOException e) {
              throw new ClassNotFoundException(name, e);
            }
          }
        };

    var builtInClass = isolated.loadClass(BuiltInHooks.class.getName());
    @SuppressWarnings("unchecked")
    var descriptors = (List<HookDescriptor>) builtInClass.getMethod("all").invoke(null);
    assertFalse(descriptors.isEmpty());

    var manager = new HookManager(plugin, descriptors, name -> false, (l, p) -> {}, l -> {});
    assertDoesNotThrow(manager::enableAll);
    assertTrue(manager.activeHookIds().isEmpty());
    assertFalse(manager.filters().reservedPatterns().isEmpty());
    manager.disableAll();
  }

  @Test
  void duplicateHookDescriptorIdsAreRejectedAtConstruction() {
    var first = HookDescriptor.builder("dup", "PluginA").activate(ctx -> true).build();
    var second = HookDescriptor.builder("dup", "PluginB").activate(ctx -> true).build();

    var ex =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new HookManager(
                    plugin, List.of(first, second), name -> true, (l, p) -> {}, l -> {}));
    assertTrue(ex.getMessage().contains("dup"));
  }

  @Test
  void reentrantDisableAllDuringActivationClosesInFlightScopeAndStopsActivationLoop() {
    var closed = new ArrayList<String>();
    var secondRan = new AtomicInteger();
    var managerRef = new java.util.concurrent.atomic.AtomicReference<HookManager>();

    var first =
        HookDescriptor.builder("first", "PluginA")
            .activate(
                ctx -> {
                  ctx.onClose(() -> closed.add("first"));
                  ctx.provide(PlaceholderProvider.class, (p, t) -> "from-first");
                  managerRef.get().disableAll();
                  return true;
                })
            .build();
    var second =
        HookDescriptor.builder("second", "PluginB")
            .activate(
                ctx -> {
                  secondRan.incrementAndGet();
                  ctx.onClose(() -> closed.add("second"));
                  return true;
                })
            .build();

    var manager =
        new HookManager(plugin, List.of(first, second), name -> true, (l, p) -> {}, l -> {});
    managerRef.set(manager);
    manager.enableAll();

    assertEquals(List.of("first"), closed, "in-flight scope must close on reentrant disableAll");
    assertEquals(0, secondRan.get(), "remaining hooks must not activate after shutdown");
    assertTrue(manager.activeHookIds().isEmpty());
    assertFalse(manager.placeholders().isAvailable());
  }

  @Test
  void resourceScopeContinuesRemainingCleanupsWhenErrorReporterThrows() {
    var ran = new ArrayList<String>();
    var scope =
        new ResourceScope(
            err -> {
              ran.add("error:" + err.getMessage());
              throw new RuntimeException("logger crashed");
            });
    scope.add(() -> ran.add("first-registered"));
    scope.add(
        () -> {
          ran.add("failing-cleanup");
          throw new IllegalStateException("cleanup boom");
        });

    assertDoesNotThrow(scope::close);
    assertEquals(List.of("failing-cleanup", "error:cleanup boom", "first-registered"), ran);
  }

  @Test
  void chatInputRouterRefreshesAreNoOpsAfterDetach() {
    var server = mock(Server.class);
    var pm = mock(PluginManager.class);
    var configLoader = mock(PaperConfigLoader.class);
    var promptConfig = mock(PromptConfig.class);
    when(plugin.getServer()).thenReturn(server);
    when(server.getPluginManager()).thenReturn(pm);
    when(plugin.getConfigLoader()).thenReturn(configLoader);
    when(configLoader.getPromptConfig()).thenReturn(promptConfig);
    when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");

    var manager = new HookManager(plugin, List.of(), name -> false, (l, p) -> {}, l -> {});
    manager.enableAll();

    var router = new ChatInputRouter(plugin, mock(ScreenManager.class));
    router.attach(manager);
    assertTrue(router.isUsingFallback());

    router.detach();
    clearInvocations(pm);

    when(promptConfig.responseListenerPriority()).thenReturn("HIGH");
    router.refreshPriority();
    router.refreshLegacyHandler();

    assertFalse(router.isUsingFallback());
    verifyNoInteractions(pm);
  }
}

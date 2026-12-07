package dev.cyr1en.promptpaper.hook.hooks;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.google.gson.JsonArray;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.hook.HookManager;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormService;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.geysermc.cumulus.form.Form;
import org.geysermc.cumulus.form.impl.FormImpl;
import org.geysermc.cumulus.response.impl.CustomFormResponseImpl;
import org.geysermc.cumulus.response.result.ClosedFormResponseResult;
import org.geysermc.cumulus.response.result.FormResponseResult;
import org.geysermc.cumulus.response.result.InvalidFormResponseResult;
import org.geysermc.cumulus.response.result.ValidFormResponseResult;
import org.geysermc.floodgate.api.FloodgateApi;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.connection.GeyserConnection;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BedrockFormHooksAndServiceTest extends MockBukkitTest {

  private static final BedrockFormProvider.TextInputForm FORM =
      new BedrockFormProvider.TextInputForm("Title", "Label", "Hint", "Default");

  // region GeyserFormProvider

  @Test
  void geyserProviderSupportsSendsAndClosesThroughConnection() throws Exception {
    var player = createPlayer();
    var connection = mock(GeyserConnection.class);
    var api = mock(GeyserApi.class);
    when(api.connectionByUuid(player.getUniqueId())).thenReturn(connection);
    when(connection.sendForm(any(Form.class))).thenReturn(true);
    var provider = new GeyserFormProvider(() -> api);

    assertTrue(provider.supports(player));
    assertFalse(provider.supports(null));

    var submitted = new AtomicReference<String>();
    var closed = new AtomicInteger();
    assertTrue(
        provider.sendTextInputForm(player, FORM, submitted::set, () -> closed.incrementAndGet()));

    var sent = ArgumentCaptor.forClass(Form.class);
    verify(connection).sendForm(sent.capture());
    assertEquals("Title", sent.getValue().title());

    fireValid(sent.getValue(), "hello");
    assertEquals("hello", submitted.get());
    assertEquals(0, closed.get());

    provider.closeForm(player);
    verify(connection).closeForm();
  }

  @Test
  void geyserProviderNullResponseInputSubmitsEmptyString() throws Exception {
    var player = createPlayer();
    var connection = mock(GeyserConnection.class);
    var api = mock(GeyserApi.class);
    when(api.connectionByUuid(player.getUniqueId())).thenReturn(connection);
    when(connection.sendForm(any(Form.class))).thenReturn(true);
    var provider = new GeyserFormProvider(() -> api);

    var submitted = new AtomicReference<String>();
    provider.sendTextInputForm(player, FORM, submitted::set, () -> {});
    var sent = ArgumentCaptor.forClass(Form.class);
    verify(connection).sendForm(sent.capture());

    fireValid(sent.getValue(), null);
    assertEquals("", submitted.get());
  }

  @Test
  void geyserProviderClosedOrInvalidRunsOnClose() throws Exception {
    var player = createPlayer();
    var connection = mock(GeyserConnection.class);
    var api = mock(GeyserApi.class);
    when(api.connectionByUuid(player.getUniqueId())).thenReturn(connection);
    when(connection.sendForm(any(Form.class))).thenReturn(true);
    var provider = new GeyserFormProvider(() -> api);

    var closed = new AtomicInteger();
    provider.sendTextInputForm(player, FORM, v -> {}, closed::incrementAndGet);
    var first = ArgumentCaptor.forClass(Form.class);
    verify(connection).sendForm(first.capture());
    fireResult(first.getValue(), ClosedFormResponseResult.instance());
    assertEquals(1, closed.get());

    // A second send covers the invalid-response path (a form accepts one result only).
    provider.sendTextInputForm(player, FORM, v -> {}, closed::incrementAndGet);
    var second = ArgumentCaptor.forClass(Form.class);
    verify(connection, times(2)).sendForm(second.capture());
    fireResult(second.getValue(), InvalidFormResponseResult.of(0, "bad"));
    assertEquals(2, closed.get());
  }

  @Test
  void geyserProviderMissingConnectionOrApiReturnsFalse() {
    var player = createPlayer();
    var api = mock(GeyserApi.class);
    when(api.connectionByUuid(player.getUniqueId())).thenReturn(null);
    var provider = new GeyserFormProvider(() -> api);
    assertFalse(provider.supports(player));
    assertFalse(provider.sendTextInputForm(player, FORM, v -> {}, () -> {}));

    var nullApi = new GeyserFormProvider(() -> null);
    assertFalse(nullApi.supports(player));
    assertFalse(nullApi.sendTextInputForm(player, FORM, v -> {}, () -> {}));

    var throwing =
        new GeyserFormProvider(
            () -> {
              throw new IllegalStateException("no api");
            });
    assertFalse(throwing.supports(player));
  }

  // endregion

  // region FloodgateFormProvider

  @Test
  void floodgateProviderSupportsSendsAndCloses() throws Exception {
    var player = createPlayer();
    var api = mock(FloodgateApi.class);
    when(api.isFloodgatePlayer(player.getUniqueId())).thenReturn(true);
    when(api.sendForm(eq(player.getUniqueId()), any(Form.class))).thenReturn(true);
    var provider = new FloodgateFormProvider(() -> api);

    assertTrue(provider.supports(player));
    assertFalse(provider.supports(null));

    var submitted = new AtomicReference<String>();
    var closed = new AtomicInteger();
    assertTrue(provider.sendTextInputForm(player, FORM, submitted::set, closed::incrementAndGet));

    var sent = ArgumentCaptor.forClass(Form.class);
    verify(api).sendForm(eq(player.getUniqueId()), sent.capture());
    fireValid(sent.getValue(), "floodgate answer");
    assertEquals("floodgate answer", submitted.get());

    provider.closeForm(player);
    verify(api).closeForm(player.getUniqueId());
  }

  @Test
  void floodgateProviderClosedOrInvalidRunsOnClose() throws Exception {
    var player = createPlayer();
    var api = mock(FloodgateApi.class);
    when(api.isFloodgatePlayer(player.getUniqueId())).thenReturn(true);
    when(api.sendForm(eq(player.getUniqueId()), any(Form.class))).thenReturn(true);
    var provider = new FloodgateFormProvider(() -> api);

    var closed = new AtomicInteger();
    provider.sendTextInputForm(player, FORM, v -> {}, closed::incrementAndGet);
    var sent = ArgumentCaptor.forClass(Form.class);
    verify(api).sendForm(eq(player.getUniqueId()), sent.capture());

    fireResult(sent.getValue(), ClosedFormResponseResult.instance());
    assertEquals(1, closed.get());
  }

  @Test
  void floodgateProviderNonFloodgatePlayerOrNullApiReturnsFalse() {
    var player = createPlayer();
    var api = mock(FloodgateApi.class);
    when(api.isFloodgatePlayer(player.getUniqueId())).thenReturn(false);
    var provider = new FloodgateFormProvider(() -> api);
    assertFalse(provider.supports(player));
    assertFalse(provider.sendTextInputForm(player, FORM, v -> {}, () -> {}));

    var nullApi = new FloodgateFormProvider(() -> null);
    assertFalse(nullApi.supports(player));
    assertFalse(nullApi.sendTextInputForm(player, FORM, v -> {}, () -> {}));
  }

  // endregion

  // region BedrockFormService

  @Test
  void servicePrefersGeyserOverFloodgateWhenBothSupport() {
    var player = createPlayer();
    var geyser = mock(BedrockFormProvider.class);
    var floodgate = mock(BedrockFormProvider.class);
    when(geyser.supports(player)).thenReturn(true);
    when(floodgate.supports(player)).thenReturn(true);
    when(geyser.sendTextInputForm(eq(player), eq(FORM), any(), any())).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(geyser, floodgate), () -> pluginLogger);

    assertTrue(service.hasSession(player));
    var handle = service.sendTextInputForm(player, FORM, v -> {}, () -> {});
    assertTrue(handle.isPresent());
    verify(geyser).sendTextInputForm(eq(player), eq(FORM), any(), any());
    verify(floodgate, never()).sendTextInputForm(any(), any(), any(), any());
  }

  @Test
  void serviceFallsBackToFloodgateWhenGeyserDoesNotSupport() {
    var player = createPlayer();
    var geyser = mock(BedrockFormProvider.class);
    var floodgate = mock(BedrockFormProvider.class);
    when(geyser.supports(player)).thenReturn(false);
    when(floodgate.supports(player)).thenReturn(true);
    when(floodgate.sendTextInputForm(eq(player), eq(FORM), any(), any())).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(geyser, floodgate), () -> pluginLogger);

    var handle = service.sendTextInputForm(player, FORM, v -> {}, () -> {});
    assertTrue(handle.isPresent());
    verify(geyser, never()).sendTextInputForm(any(), any(), any(), any());
    verify(floodgate).sendTextInputForm(eq(player), eq(FORM), any(), any());
  }

  @Test
  void serviceFallsBackWhenProviderThrowsOrReturnsFalse() {
    var player = createPlayer();
    var geyser = mock(BedrockFormProvider.class);
    var floodgate = mock(BedrockFormProvider.class);
    when(geyser.supports(player)).thenReturn(true);
    when(geyser.sendTextInputForm(any(), any(), any(), any()))
        .thenThrow(new RuntimeException("boom"));
    when(floodgate.supports(player)).thenReturn(true);
    when(floodgate.sendTextInputForm(eq(player), eq(FORM), any(), any())).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(geyser, floodgate), () -> pluginLogger);

    var handle = service.sendTextInputForm(player, FORM, v -> {}, () -> {});
    assertTrue(handle.isPresent());
    verify(floodgate).sendTextInputForm(eq(player), eq(FORM), any(), any());
  }

  @Test
  void serviceCloseHandleInvokesExactSendingProviderAndIsolatesFailures() {
    var player = createPlayer();
    var geyser = mock(BedrockFormProvider.class);
    var floodgate = mock(BedrockFormProvider.class);
    when(geyser.supports(player)).thenReturn(true);
    when(floodgate.supports(player)).thenReturn(true);
    when(geyser.sendTextInputForm(eq(player), eq(FORM), any(), any())).thenReturn(true);
    doThrow(new NoSuchMethodError("legacy floodgate")).when(geyser).closeForm(player);
    var service = new BedrockFormService(() -> List.of(geyser, floodgate), () -> pluginLogger);

    var handle = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();
    assertDoesNotThrow(handle::run);
    verify(geyser).closeForm(player);
    verify(floodgate, never()).closeForm(any());
  }

  @Test
  void serviceHasSessionAndSendValidateInputs() {
    var player = createPlayer();
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(player)).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);

    assertFalse(service.hasSession(null));
    assertTrue(service.hasSession(player));
    assertTrue(service.sendTextInputForm(null, FORM, v -> {}, () -> {}).isEmpty());
    assertTrue(service.sendTextInputForm(player, null, v -> {}, () -> {}).isEmpty());
    assertTrue(service.sendTextInputForm(player, FORM, null, () -> {}).isEmpty());
    assertTrue(service.sendTextInputForm(player, FORM, v -> {}, null).isEmpty());

    when(provider.supports(player)).thenThrow(new RuntimeException("broken"));
    assertFalse(service.hasSession(player));
  }

  // endregion

  // region Close-handle ownership

  @Test
  void newerFormSupersedesOlderCloseHandle() {
    var player = createPlayer();
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(player)).thenReturn(true);
    when(provider.sendTextInputForm(eq(player), eq(FORM), any(), any())).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);

    var first = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();
    var second = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();

    first.run();
    verify(provider, never()).closeForm(player);
    second.run();
    verify(provider, times(1)).closeForm(player);
  }

  @Test
  void completingFormInvalidatesItsCloseHandle() {
    var player = createPlayer();
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(player)).thenReturn(true);
    var callbacks = new CopyOnWriteArrayList<Object>();
    when(provider.sendTextInputForm(eq(player), eq(FORM), any(), any()))
        .thenAnswer(
            inv -> {
              callbacks.add(inv.getArgument(2));
              callbacks.add(inv.getArgument(3));
              return true;
            });
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);

    var first = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();
    @SuppressWarnings("unchecked")
    Consumer<String> firstSubmit = (Consumer<String>) callbacks.get(0);
    firstSubmit.accept("done");
    first.run();
    verify(provider, never()).closeForm(player);

    // The same holds when the client dismisses the form instead of submitting.
    var second = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();
    @SuppressWarnings("unchecked")
    Runnable secondClose = (Runnable) callbacks.get(3);
    secondClose.run();
    second.run();
    verify(provider, never()).closeForm(player);
  }

  @Test
  void sameCloseHandleRunsCloseOnlyOnce() {
    var player = createPlayer();
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(player)).thenReturn(true);
    when(provider.sendTextInputForm(eq(player), eq(FORM), any(), any())).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);

    var handle = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();
    handle.run();
    handle.run();
    verify(provider, times(1)).closeForm(player);
  }

  @Test
  void closeHandleIsScopedPerPlayer() {
    var playerA = createPlayer("OwnerA");
    var playerB = createPlayer("OwnerB");
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(any())).thenReturn(true);
    when(provider.sendTextInputForm(any(), eq(FORM), any(), any())).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);

    var handleA = service.sendTextInputForm(playerA, FORM, v -> {}, () -> {}).orElseThrow();
    var handleB = service.sendTextInputForm(playerB, FORM, v -> {}, () -> {}).orElseThrow();

    handleA.run();
    verify(provider, times(1)).closeForm(playerA);
    verify(provider, never()).closeForm(playerB);

    handleB.run();
    verify(provider, times(1)).closeForm(playerB);
  }

  @Test
  void failedReplacementSendPreservesPreviousCloseHandle() {
    var player = createPlayer();
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(player)).thenReturn(true);
    var sendCount = new AtomicInteger();
    when(provider.sendTextInputForm(eq(player), eq(FORM), any(), any()))
        .thenAnswer(inv -> sendCount.incrementAndGet() == 1);
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);

    var first = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();
    assertTrue(service.sendTextInputForm(player, FORM, v -> {}, () -> {}).isEmpty());

    first.run();
    verify(provider, times(1)).closeForm(player);
  }

  @Test
  void throwingReplacementSendPreservesPreviousCloseHandle() {
    var player = createPlayer();
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(player)).thenReturn(true);
    var sendCount = new AtomicInteger();
    when(provider.sendTextInputForm(eq(player), eq(FORM), any(), any()))
        .thenAnswer(
            inv -> {
              if (sendCount.incrementAndGet() == 2) {
                throw new RuntimeException("replacement rejected");
              }
              return true;
            });
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);

    var first = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();
    assertTrue(service.sendTextInputForm(player, FORM, v -> {}, () -> {}).isEmpty());

    first.run();
    verify(provider, times(1)).closeForm(player);
  }

  @Test
  void synchronousCompletionWithFollowUpPreservesFollowUpCloseHandle() {
    var player = createPlayer();
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(player)).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);
    var sendCount = new AtomicInteger();
    var form3Handle = new AtomicReference<Runnable>();
    when(provider.sendTextInputForm(eq(player), eq(FORM), any(), any()))
        .thenAnswer(
            inv -> {
              int n = sendCount.incrementAndGet();
              if (n == 2) {
                // Form 2 completes synchronously and immediately sends Form 3.
                @SuppressWarnings("unchecked")
                Consumer<String> submit2 = (Consumer<String>) inv.getArgument(2);
                submit2.accept("done");
                form3Handle.set(
                    service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow());
                return true;
              }
              return true;
            });

    var first = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();
    var second = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();
    var third = form3Handle.get();
    assertNotNull(third);

    first.run();
    second.run();
    verify(provider, never()).closeForm(player);
    third.run();
    verify(provider, times(1)).closeForm(player);
  }

  @Test
  void synchronousCompletionWithoutFollowUpClearsPreviousCloseHandle() {
    var player = createPlayer();
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(player)).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);
    var sendCount = new AtomicInteger();
    when(provider.sendTextInputForm(eq(player), eq(FORM), any(), any()))
        .thenAnswer(
            inv -> {
              if (sendCount.incrementAndGet() == 2) {
                @SuppressWarnings("unchecked")
                Consumer<String> submit2 = (Consumer<String>) inv.getArgument(2);
                submit2.accept("done");
              }
              return true;
            });

    var first = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();
    var second = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();

    first.run();
    second.run();
    verify(provider, never()).closeForm(player);
  }

  // endregion

  // region Per-player send/close serialization

  @Test
  void overlappingSendsAreSerializedSoLatestSentFormOwnsCloseHandle() throws Exception {
    var player = createPlayer();
    var form1 = new BedrockFormProvider.TextInputForm("T1", "L1", "H1", "");
    var form2 = new BedrockFormProvider.TextInputForm("T2", "L2", "H2", "");
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(player)).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);

    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var sendOrder = new CopyOnWriteArrayList<BedrockFormProvider.TextInputForm>();
    var inFlight = new AtomicInteger();
    var maxInFlight = new AtomicInteger();
    when(provider.sendTextInputForm(eq(player), any(), any(), any()))
        .thenAnswer(
            inv -> {
              sendOrder.add(inv.getArgument(1, BedrockFormProvider.TextInputForm.class));
              var now = inFlight.incrementAndGet();
              maxInFlight.accumulateAndGet(now, Math::max);
              try {
                if (sendOrder.size() == 1) {
                  entered.countDown();
                  assertTrue(release.await(5, TimeUnit.SECONDS));
                }
                return true;
              } finally {
                inFlight.decrementAndGet();
              }
            });

    var executor = Executors.newFixedThreadPool(2);
    try {
      var send1 =
          executor.submit(() -> service.sendTextInputForm(player, form1, v -> {}, () -> {}));
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      var send2 =
          executor.submit(() -> service.sendTextInputForm(player, form2, v -> {}, () -> {}));
      Thread.sleep(50);
      assertEquals(1, maxInFlight.get(), "the second send must wait on the player lock");

      release.countDown();
      var handle1 = send1.get(5, TimeUnit.SECONDS).orElseThrow();
      var handle2 = send2.get(5, TimeUnit.SECONDS).orElseThrow();

      assertEquals(List.of(form1, form2), sendOrder);
      assertEquals(1, maxInFlight.get());
      handle1.run();
      verify(provider, never()).closeForm(player);
      handle2.run();
      verify(provider, times(1)).closeForm(player);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void closeHandleRacingWithReplacementSendWaitsAndNoopsWhenSuperseded() throws Exception {
    var player = createPlayer();
    var form2 = new BedrockFormProvider.TextInputForm("T2", "L2", "H2", "");
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(player)).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);
    var send2Entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(provider.sendTextInputForm(eq(player), any(), any(), any()))
        .thenAnswer(
            inv -> {
              if (inv.getArgument(1, BedrockFormProvider.TextInputForm.class) == form2) {
                send2Entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
              }
              return true;
            });

    var handle1 = service.sendTextInputForm(player, FORM, v -> {}, () -> {}).orElseThrow();

    var executor = Executors.newFixedThreadPool(2);
    try {
      var send2 =
          executor.submit(() -> service.sendTextInputForm(player, form2, v -> {}, () -> {}));
      assertTrue(send2Entered.await(5, TimeUnit.SECONDS));

      var closeHandle = executor.submit(handle1::run);
      Thread.sleep(50);
      verify(provider, never()).closeForm(player);

      release.countDown();
      var handle2 = send2.get(5, TimeUnit.SECONDS).orElseThrow();
      closeHandle.get(5, TimeUnit.SECONDS);
      // The superseded handle ran only after the replacement took ownership: still a no-op.
      verify(provider, never()).closeForm(player);
      handle2.run();
      verify(provider, times(1)).closeForm(player);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void differentPlayersSendConcurrentlyWithoutBlockingEachOther() throws Exception {
    var playerA = createPlayer("PlayerA");
    var playerB = createPlayer("PlayerB");
    var provider = mock(BedrockFormProvider.class);
    when(provider.supports(any())).thenReturn(true);
    var service = new BedrockFormService(() -> List.of(provider), () -> pluginLogger);

    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(provider.sendTextInputForm(eq(playerA), any(), any(), any()))
        .thenAnswer(
            inv -> {
              entered.countDown();
              assertTrue(release.await(5, TimeUnit.SECONDS));
              return true;
            });
    when(provider.sendTextInputForm(eq(playerB), any(), any(), any())).thenReturn(true);

    var executor = Executors.newSingleThreadExecutor();
    try {
      var sendA =
          executor.submit(() -> service.sendTextInputForm(playerA, FORM, v -> {}, () -> {}));
      assertTrue(entered.await(5, TimeUnit.SECONDS));

      // Player B's send must not queue behind player A's in-flight send.
      var handleB = service.sendTextInputForm(playerB, FORM, v -> {}, () -> {}).orElseThrow();

      release.countDown();
      var handleA = sendA.get(5, TimeUnit.SECONDS).orElseThrow();

      handleA.run();
      verify(provider, times(1)).closeForm(playerA);
      verify(provider, never()).closeForm(playerB);
      handleB.run();
      verify(provider, times(1)).closeForm(playerB);
    } finally {
      executor.shutdownNow();
    }
  }

  // endregion

  // region Classloader-isolated Cumulus forms

  /**
   * With both Geyser-Spigot and floodgate installed, each bundles its own {@code
   * org.geysermc.cumulus.*} copy. These tests reproduce Paper's {@code join-classpath} layout with
   * two child-first loaders and prove each provider builds and sends the form through the Cumulus
   * copy owned by <em>its own</em> API classloader — never the copy CommandPrompter resolves first.
   */
  @Test
  void geyserProviderUsesGeyserClassloaderCumulusEvenWhenFloodgateLoadsFirst() throws Exception {
    var geyserLoader = pluginJarLoader(true);
    var floodgateLoader = pluginJarLoader(false);
    // Simulated CommandPrompter loader: floodgate's cumulus wins the plugin-level lookup.
    var pluginLoader =
        new SimulatedPluginLoader(
            getClass().getClassLoader(), geyserLoader, floodgateLoader, false);

    assertNotSame(
        geyserLoader.loadClass("org.geysermc.cumulus.form.Form"),
        floodgateLoader.loadClass("org.geysermc.cumulus.form.Form"),
        "the two plugin classloaders must own distinct cumulus copies");

    var geyserApiClass = geyserLoader.loadClass("org.geysermc.geyser.api.GeyserApi");
    var sentForms = new CopyOnWriteArrayList<Object>();
    var connectionProxy =
        Proxy.newProxyInstance(
            geyserLoader,
            new Class<?>[] {
              geyserLoader.loadClass("org.geysermc.geyser.api.connection.GeyserConnection")
            },
            (proxy, method, args) -> {
              if (method.getName().equals("sendForm")) {
                sentForms.add(args[args.length - 1]);
                return true;
              }
              if (method.getName().equals("closeForm")) return null;
              return defaultValue(method.getReturnType());
            });
    var apiProxy =
        Proxy.newProxyInstance(
            geyserLoader,
            new Class<?>[] {geyserApiClass},
            (proxy, method, args) ->
                method.getName().equals("connectionByUuid")
                    ? connectionProxy
                    : defaultValue(method.getReturnType()));

    var provider =
        instantiateProvider(
            pluginLoader, "dev.cyr1en.promptpaper.hook.hooks.GeyserFormProvider", () -> apiProxy);
    var player = createPlayer();
    var submitted = new AtomicReference<String>();
    var closed = new AtomicInteger();

    assertTrue(provider.sendTextInputForm(player, FORM, submitted::set, closed::incrementAndGet));
    assertEquals(1, sentForms.size());
    var form = sentForms.get(0);
    assertSame(
        geyserLoader,
        form.getClass().getClassLoader(),
        "the form must be built from Geyser's cumulus copy, not the plugin loader's");
    assertTrue(geyserLoader.loadClass("org.geysermc.cumulus.form.Form").isInstance(form));
    assertFalse(floodgateLoader.loadClass("org.geysermc.cumulus.form.Form").isInstance(form));

    fireFormResult(geyserLoader, form, true, "geyser answer");
    assertEquals("geyser answer", submitted.get());

    assertTrue(provider.sendTextInputForm(player, FORM, v -> {}, closed::incrementAndGet));
    fireFormResult(geyserLoader, sentForms.get(1), false, null);
    assertEquals(1, closed.get());
  }

  @Test
  void floodgateProviderUsesFloodgateClassloaderCumulusEvenWhenGeyserLoadsFirst() throws Exception {
    var geyserLoader = pluginJarLoader(true);
    var floodgateLoader = pluginJarLoader(false);
    // Reverse order: the simulated plugin loader resolves cumulus through geyser first.
    var pluginLoader =
        new SimulatedPluginLoader(getClass().getClassLoader(), geyserLoader, floodgateLoader, true);

    var floodgateApiClass = floodgateLoader.loadClass("org.geysermc.floodgate.api.FloodgateApi");
    var sentForms = new CopyOnWriteArrayList<Object>();
    var closeCalls = new AtomicInteger();
    var apiProxy =
        Proxy.newProxyInstance(
            floodgateLoader,
            new Class<?>[] {floodgateApiClass},
            (proxy, method, args) -> {
              if (method.getName().equals("sendForm")) {
                sentForms.add(args[args.length - 1]);
                return true;
              }
              if (method.getName().equals("isFloodgatePlayer")) return true;
              if (method.getName().equals("closeForm")) {
                closeCalls.incrementAndGet();
                return true;
              }
              return defaultValue(method.getReturnType());
            });

    var provider =
        instantiateProvider(
            pluginLoader,
            "dev.cyr1en.promptpaper.hook.hooks.FloodgateFormProvider",
            () -> apiProxy);
    var player = createPlayer();
    var submitted = new AtomicReference<String>();
    var closed = new AtomicInteger();

    assertTrue(provider.supports(player));
    assertTrue(provider.sendTextInputForm(player, FORM, submitted::set, closed::incrementAndGet));
    assertEquals(1, sentForms.size());
    var form = sentForms.get(0);
    assertSame(
        floodgateLoader,
        form.getClass().getClassLoader(),
        "the form must be built from Floodgate's cumulus copy, not the plugin loader's");
    assertTrue(floodgateLoader.loadClass("org.geysermc.cumulus.form.Form").isInstance(form));
    assertFalse(geyserLoader.loadClass("org.geysermc.cumulus.form.Form").isInstance(form));

    fireFormResult(floodgateLoader, form, true, "floodgate answer");
    assertEquals("floodgate answer", submitted.get());

    provider.closeForm(player);
    assertEquals(1, closeCalls.get());
  }

  /** Child-first loader holding one plugin's API jar plus its own cumulus copy. */
  private static ChildFirstLoader pluginJarLoader(boolean geyser) {
    var urls =
        geyser
            ? new URL[] {
              jarUrl(GeyserApi.class),
              jarUrl(org.geysermc.api.GeyserApiBase.class),
              jarUrl(Form.class)
            }
            : new URL[] {jarUrl(FloodgateApi.class), jarUrl(Form.class)};
    return new ChildFirstLoader(urls, BedrockFormHooksAndServiceTest.class.getClassLoader());
  }

  private static URL jarUrl(Class<?> type) {
    try {
      return type.getProtectionDomain().getCodeSource().getLocation();
    } catch (Exception e) {
      throw new IllegalStateException("Cannot locate jar for " + type.getName(), e);
    }
  }

  private static BedrockFormProvider instantiateProvider(
      ClassLoader loader, String className, Supplier<?> apiSupplier) throws Exception {
    var providerClass = loader.loadClass(className);
    var ctor = providerClass.getDeclaredConstructor(Supplier.class);
    ctor.setAccessible(true);
    return (BedrockFormProvider) ctor.newInstance(apiSupplier);
  }

  /** Fires a valid or closed result through the form's own classloader cumulus impl. */
  private static void fireFormResult(ClassLoader loader, Object form, boolean valid, String input)
      throws Exception {
    var formImplClass = loader.loadClass("org.geysermc.cumulus.form.impl.FormImpl");
    var resultType = loader.loadClass("org.geysermc.cumulus.response.result.FormResponseResult");
    Object result;
    if (valid) {
      var responseClass =
          loader.loadClass("org.geysermc.cumulus.response.impl.CustomFormResponseImpl");
      var formResponseClass = loader.loadClass("org.geysermc.cumulus.response.FormResponse");
      var validClass =
          loader.loadClass("org.geysermc.cumulus.response.result.ValidFormResponseResult");
      var response =
          responseClass
              .getMethod("of", List.class, JsonArray.class, List.class)
              .invoke(null, List.of(input), new JsonArray(), List.of());
      result = validClass.getMethod("of", formResponseClass).invoke(null, response);
    } else {
      var closedClass =
          loader.loadClass("org.geysermc.cumulus.response.result.ClosedFormResponseResult");
      result = closedClass.getMethod("instance").invoke(null);
    }
    formImplClass.getMethod("callResultHandler", resultType).invoke(form, result);
  }

  private static Object defaultValue(Class<?> type) {
    if (!type.isPrimitive()) return null;
    if (type == boolean.class) return false;
    if (type == int.class) return 0;
    if (type == long.class) return 0L;
    if (type == double.class) return 0d;
    if (type == float.class) return 0f;
    if (type == short.class) return (short) 0;
    if (type == byte.class) return (byte) 0;
    if (type == char.class) return '\0';
    return null;
  }

  /** Child-first {@link URLClassLoader}: own URLs win over the parent for every class. */
  private static final class ChildFirstLoader extends URLClassLoader {
    ChildFirstLoader(URL[] urls, ClassLoader parent) {
      super(urls, parent);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      synchronized (getClassLoadingLock(name)) {
        Class<?> c = findLoadedClass(name);
        if (c == null) {
          try {
            c = findClass(name);
          } catch (ClassNotFoundException e) {
            c = super.loadClass(name, false);
          }
        }
        if (resolve) resolveClass(c);
        return c;
      }
    }
  }

  /**
   * Simulates CommandPrompter's plugin classloader under {@code join-classpath}: hook classes are
   * defined locally, Geyser API types delegate to the Geyser loader, Floodgate API types to the
   * Floodgate loader, and cumulus resolves to whichever plugin loaded first.
   */
  private static final class SimulatedPluginLoader extends ClassLoader {
    private final ChildFirstLoader geyserLoader;
    private final ChildFirstLoader floodgateLoader;
    private final boolean cumulusToGeyser;

    SimulatedPluginLoader(
        ClassLoader parent,
        ChildFirstLoader geyserLoader,
        ChildFirstLoader floodgateLoader,
        boolean cumulusToGeyser) {
      super(parent);
      this.geyserLoader = geyserLoader;
      this.floodgateLoader = floodgateLoader;
      this.cumulusToGeyser = cumulusToGeyser;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      synchronized (getClassLoadingLock(name)) {
        Class<?> c = findLoadedClass(name);
        if (c == null) {
          if (name.startsWith("dev.cyr1en.promptpaper.hook.hooks.")) {
            c = defineHookClass(name);
          } else if (name.startsWith("org.geysermc.geyser.")
              || name.startsWith("org.geysermc.api.")) {
            c = geyserLoader.loadClass(name);
          } else if (name.startsWith("org.geysermc.floodgate.")) {
            c = floodgateLoader.loadClass(name);
          } else if (name.startsWith("org.geysermc.cumulus.")) {
            c = (cumulusToGeyser ? geyserLoader : floodgateLoader).loadClass(name);
          } else {
            c = super.loadClass(name, false);
          }
        }
        if (resolve) resolveClass(c);
        return c;
      }
    }

    private Class<?> defineHookClass(String name) throws ClassNotFoundException {
      var path = name.replace('.', '/') + ".class";
      try (var in = getParent().getResourceAsStream(path)) {
        if (in == null) throw new ClassNotFoundException(name);
        var bytes = in.readAllBytes();
        return defineClass(name, bytes, 0, bytes.length);
      } catch (java.io.IOException e) {
        throw new ClassNotFoundException(name, e);
      }
    }
  }

  // endregion

  // region Hook activation

  @Test
  void geyserHookActivatesWithoutConfigFlagAndDetachesOnPluginDisable() {
    var manager =
        new HookManager(
            plugin,
            List.of(GeyserHook.DESCRIPTOR),
            name -> "Geyser-Spigot".equals(name),
            (l, p) -> {},
            l -> {});
    manager.enableAll();

    assertTrue(manager.isActive(GeyserHook.ID));
    assertEquals(1, manager.providers(BedrockFormProvider.class).size());

    manager.onPluginDisable("Geyser-Spigot");
    assertFalse(manager.isActive(GeyserHook.ID));
    assertTrue(manager.providers(BedrockFormProvider.class).isEmpty());
    manager.disableAll();
  }

  @Test
  void floodgateHookActivatesWithoutConfigFlagAndDetachesOnPluginDisable() {
    var manager =
        new HookManager(
            plugin,
            List.of(FloodgateHook.DESCRIPTOR),
            name -> "floodgate".equals(name),
            (l, p) -> {},
            l -> {});
    manager.enableAll();

    assertTrue(manager.isActive(FloodgateHook.ID));
    assertEquals(1, manager.providers(BedrockFormProvider.class).size());

    manager.onPluginDisable("floodgate");
    assertFalse(manager.isActive(FloodgateHook.ID));
    assertTrue(manager.providers(BedrockFormProvider.class).isEmpty());
    manager.disableAll();
  }

  @Test
  void geyserHookStaysInactiveWhenPluginDisabled() {
    var manager =
        new HookManager(
            plugin, List.of(GeyserHook.DESCRIPTOR), name -> false, (l, p) -> {}, l -> {});
    manager.enableAll();
    assertFalse(manager.isActive(GeyserHook.ID));
    manager.disableAll();
  }

  // endregion

  private static void fireValid(Form form, String input) throws Exception {
    fireResult(
        form,
        ValidFormResponseResult.of(
            CustomFormResponseImpl.of(
                List.of(
                    input == null ? org.geysermc.cumulus.util.AbsentComponent.instance() : input),
                new JsonArray(),
                List.of())));
  }

  private static void fireResult(Form form, FormResponseResult<?> result) throws Exception {
    @SuppressWarnings({"unchecked", "rawtypes"})
    var impl = (FormImpl) form;
    impl.callResultHandler((FormResponseResult) result);
  }
}

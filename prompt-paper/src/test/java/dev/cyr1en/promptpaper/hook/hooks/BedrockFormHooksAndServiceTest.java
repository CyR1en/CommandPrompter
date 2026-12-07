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
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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

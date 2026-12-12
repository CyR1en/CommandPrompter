package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.preset.*;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.dialog.AnswerEncoding;
import dev.cyr1en.promptpaper.validation.InputValidator;
import dev.cyr1en.promptui.DialogScreen;
import dev.cyr1en.promptui.ScreenResult;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DialogFieldValidationTest extends MockBukkitTest {
  private PromptEngine engine;
  private PresetRegistry registry;
  private ScreenManager manager;
  private TestDialog current;

  @BeforeEach
  void setupForm() {
    registry = mock(PresetRegistry.class);
    when(plugin.getPresetRegistry()).thenReturn(registry);
    engine = new PromptEngine(plugin, scheduler);
    manager =
        new ScreenManager(
            plugin,
            engine,
            new PromptFactory(plugin),
            scheduler,
            (player, tag, context) -> {
              current = new TestDialog(tag.isCompound() || tag.isPreset() ? 2 : 1);
              return current;
            });
  }

  private static final String INLINE_FIELDS =
      "<d:title:Order && d:text:Name -field-iv:name && d:body:Note && d:text:Count -field-iv:count -iv:common -sensitive>";

  private void registerForm() {
    registerForm("Name");
  }

  private void registerForm(String nameLabel) {
    var rows =
        List.of(
            new DialogRow(nameLabel, InputType.TEXT, List.of(), "name"),
            new DialogRow("Count", InputType.TEXT, List.of(), "count"));
    var form =
        new DialogPrompt(
            "dialog",
            "form",
            "Order",
            new DialogBaseConfig(List.of(), rows),
            new DialogTypeConfig(
                DialogType.CONFIRMATION,
                null,
                null,
                null,
                null,
                new ActionButtonConfig("OK", null, null),
                null),
            true,
            null,
            new PromptBehavior("common", null, null, Map.of(), null, true));
    when(registry.getSnapshot())
        .thenReturn(new PresetSnapshot(Map.of("form", form), Map.of(), Map.of(), Map.of()));
  }

  private InputValidator validator(Player player, String alias) {
    var validator = mock(InputValidator.class);
    when(promptConfig.hasValidator(alias)).thenReturn(true);
    when(promptConfig.getInputValidator(alias, player, plugin)).thenReturn(validator);
    return validator;
  }

  @ParameterizedTest
  @ValueSource(strings = {INLINE_FIELDS, "<@form>"})
  void unknownFieldValidatorPreventsSessionStart(String prompt) {
    registerForm();
    var player = createPlayer();
    validator(player, "common");
    validator(player, "name");
    assertTrue(engine.interceptResult(player, "order " + prompt).isRejectedFailClosed());
    assertFalse(engine.hasActiveSession(player));
    verify(i18n).get("command.error.missing_validator", player);
  }

  @ParameterizedTest
  @ValueSource(strings = {INLINE_FIELDS, "<@form>"})
  void fieldChecksUseNormalizedInputsAndTheCapturedDefinitionAndRetryTheWholeForm(String prompt) {
    registerForm();
    var player = createPlayer();
    var common = validator(player, "common");
    when(common.validate(any())).thenReturn(true);
    var name = validator(player, "name");
    when(name.validate("Alex")).thenReturn(true);
    var count = validator(player, "count");
    when(count.validate("2")).thenReturn(true);
    when(count.messageOnFail()).thenReturn("%count_error%");
    when(mockPlaceholders().expand(player, "%count_error%")).thenReturn("Enter a number");
    when(i18n.get("validation.dialog_field", player, Placeholder.of("index", "2")))
        .thenReturn(Component.text("Check field 2"));
    manager.startSession(player, "order <Store> " + prompt + " <Next>");
    current.answer("shop");
    assertTrue(
        engine
            .getInceptionArtifacts(player.getUniqueId())
            .orElseThrow()
            .planDefinition()
            .hasSensitiveInput());
    // A live registry edit after the prompt was displayed must not change its checks.
    when(registry.getSnapshot()).thenReturn(PresetSnapshot.empty());
    var rejected = current;
    current.answer("&aAlex", "bad");

    assertEquals("Check field 2 (Count) Enter a number", player.nextMessage());
    assertEquals(List.of("shop"), engine.getSession(player).orElseThrow().answers());
    assertTrue(manager.hasActiveScreen(player));
    verify(common).validate("Alex");
    verify(common).validate("bad");
    verify(name).validate("Alex");
    verify(count).validate("bad");

    assertNotSame(rejected, current);
    rejected.answer("Stale", "3");
    assertEquals(List.of("shop"), engine.getSession(player).orElseThrow().answers());
    current.answer("Alex", "2");
    var result = engine.submit(player, "done").orElseThrow();
    assertEquals(List.of("shop", "Alex", "2", "done"), result.answers());
    assertEquals("order shop Alex 2 done", result.assembledCommand());
  }

  @ParameterizedTest
  @ValueSource(strings = {INLINE_FIELDS, "<@form>"})
  void failingBlockCheckIdentifiesTheRowAndSkipsItsAdditionalValidator(String prompt) {
    registerForm();
    var player = createPlayer();
    when(i18n.get("validation.dialog_field", player, Placeholder.of("index", "1")))
        .thenReturn(Component.text("Check field 1"));
    var common = validator(player, "common");
    when(common.messageOnFail()).thenReturn("Blocked");
    var field = validator(player, "name");
    validator(player, "count");
    manager.startSession(player, "order " + prompt);
    current.answer("Alex", "2");
    assertEquals("Blocked", player.nextMessage());
    assertEquals("Check field 1 (Name)", player.nextMessage());
    assertTrue(engine.getSession(player).orElseThrow().answers().isEmpty());
    verifyNoInteractions(field);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<d:text:Owner %player_name% -field-iv:name && d:text:Count>",
        "<d:text:Price %math_1 + 2% -field-iv:name && d:text:Count>",
        "<@form>"
      })
  void dynamicLabelsUseOnlyTheFieldNumberWithoutExpandingTheRawLabel(String prompt) {
    registerForm("Owner: %player_name%");
    var player = createPlayer();
    var placeholders = mockPlaceholders();
    when(i18n.get("validation.dialog_field", player, Placeholder.of("index", "1")))
        .thenReturn(Component.text("Check field 1"));
    when(validator(player, "common").validate(any())).thenReturn(true);
    var name = validator(player, "name");
    validator(player, "count");
    manager.startSession(player, "order " + prompt);
    clearInvocations(placeholders);
    current.answer("bad", "2");

    verify(name).validate("bad");
    assertEquals("Check field 1", player.nextMessage());
    assertNull(player.nextMessage());
    verifyNoInteractions(placeholders);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Count 50%", "Rate 10% to 50%", "Rate 10%-50%"})
  void sharedTypeFailureKeepsStaticPercentageLabels(String label) {
    var player = createPlayer();
    when(i18n.get("validation.dialog_field", player, Placeholder.of("index", "2")))
        .thenReturn(Component.text("Check field 2"));
    manager.startSession(player, "order <d:text:Item && d:body:Note && d:text:" + label + " -str>");
    current.answer("Book", " ");
    assertEquals("Input cannot be empty.", player.nextMessage());
    assertEquals("Check field 2 (" + label + ")", player.nextMessage());
    assertTrue(engine.getSession(player).orElseThrow().answers().isEmpty());
  }

  private static final class TestDialog implements DialogScreen {
    private final int count;
    private Consumer<ScreenResult> callback;
    private boolean open;

    TestDialog(int count) {
      this.count = count;
    }

    void answer(String... values) {
      open = false;
      callback.accept(ScreenResult.answer(AnswerEncoding.encode(List.of(values))));
    }

    @Override
    public int effectiveAnswerCount() {
      return count;
    }

    @Override
    public void onResult(Consumer<ScreenResult> callback) {
      this.callback = callback;
    }

    @Override
    public void open() {
      open = true;
    }

    @Override
    public void close() {
      open = false;
    }

    @Override
    public boolean isOpen() {
      return open;
    }
  }
}

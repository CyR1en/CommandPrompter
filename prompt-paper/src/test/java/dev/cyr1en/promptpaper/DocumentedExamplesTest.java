package dev.cyr1en.promptpaper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.config.SnakeYamlDocument;
import dev.cyr1en.promptpaper.command.ConsoleDelegateCommand;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.dialog.AnswerEncoding;
import dev.cyr1en.promptui.DialogScreen;
import dev.cyr1en.promptui.ScreenResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.ArgumentCaptor;

/** Examples for players and admins, run with the default syntax and the bundled validators. */
class DocumentedExamplesTest extends MockBukkitTest {

  private static final String QUICK_START = "minecraft:tell <d:tab[5]:Recipient> <Message -str>";

  private static final String DELUXE_MENUS =
      """
      left_click_commands:
        - '[close]'
        - '[console] consoledelegate %player_name% minecraft:tell %player_name% Team preference <d:choice[Blue,Gold]:Team -iv:ss>'
      """;

  private static final String Z_MENU =
      """
      close-inventory: true
      console-commands:
        - 'consoledelegate %player% minecraft:tell %player% Party size <How many players? -iv:is>'
      """;

  private static final String JS_VALIDATOR =
      """
      Input-Validation:
        Stack-Size:
          Alias: stack
          JS-Expression: '%prompt_input% >= 1 && %prompt_input% <= 64'
          Err-Message: '&cEnter a number from 1 to 64.'
      """;

  private static final String DELIVERY =
      "minecraft:tell <d:tab[5]:Recipient> Delivery <d:title:Delivery && d:text:Item -field-iv:ss && d:text:Count -field-iv:is -str -timeout:60> <!minecraft:tell @s Sent {2} x {1} to {0}> <!!minecraft:tell @s Notice cancelled>";

  private static final String DELIVERY_PRESET =
      """
      {
        "type": "dialog",
        "id": "delivery",
        "title": "Delivery",
        "sanitize": true,
        "behavior": { "answer_type": "STRING", "timeout": 60 },
        "base": {
          "inputs": [
            { "label": "Item", "input_type": "text", "validator": "ss" },
            { "label": "Count", "input_type": "text", "validator": "is" }
          ]
        },
        "dialog_type": {
          "type": "confirmation",
          "confirm_action": { "label": "Send" },
          "cancel_action": { "label": "Cancel" }
        }
      }
      """;

  private static final String PLAYER_PICKER =
      """
      PlayerUI:
        Custom-Title: 'Choose a teammate'
        Size: 27
      """;

  private static final String TIMEOUTS =
      """
      Prompt-Timeout: 60
      Prompt-Timeout-Warnings: [30, 10, 5]
      """;

  @TempDir Path directory;
  private ScreenManager manager;
  private PromptEngine engine;
  private PlayerMock player;
  private ExecutionCoordinator coordinator;

  @BeforeEach
  void configure() throws IOException {
    when(plugin.getDataFolder()).thenReturn(directory.toFile());
    var loader = new PaperConfigLoader(plugin);
    when(plugin.getConfigLoader()).thenReturn(loader);
    var file = directory.resolve("presets.json");
    Files.writeString(file, "{\"prompts\":[" + DELIVERY_PRESET + "],\"post_commands\":[]}");
    var presets = new PresetRegistry(file.toFile(), null);
    presets.reload();
    when(plugin.getPresetRegistry()).thenReturn(presets);
    engine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    player = createPlayer("Alex");
    var factory = new PromptFactory(plugin);
    manager =
        new ScreenManager(
            plugin,
            engine,
            factory,
            scheduler,
            (p, tag, context) -> {
              if (!tag.isPreset() && !"d".equals(tag.key()))
                return factory.createFromTag(p, tag, context);
              // MockBukkit cannot render Paper dialogs. Only replace the UI, keeping validation and
              // routing.
              int count =
                  tag.isPreset()
                      ? ((DialogPrompt) presets.getPrompt(tag.displayText()).orElseThrow())
                          .renderedInputs()
                          .size()
                      : ScreenManager.answerBearingTags(tag).size();
              var dialog = mock(DialogScreen.class);
              when(dialog.isOpen()).thenReturn(true);
              when(dialog.effectiveAnswerCount()).thenReturn(count);
              return dialog;
            });
    when(plugin.getScreenManager()).thenReturn(manager);
    coordinator = mock(ExecutionCoordinator.class);
    manager.setExecutionCoordinator(coordinator);
  }

  private void writeTimeoutExample() throws IOException {
    Files.writeString(directory.resolve("config.yml"), TIMEOUTS);
  }

  private void answerDialog(String... answers) {
    var dialog = assertInstanceOf(DialogScreen.class, manager.getActiveScreen(player));
    ArgumentCaptor<Consumer<ScreenResult>> callback = ArgumentCaptor.captor();
    verify(dialog).onResult(callback.capture());
    callback.getValue().accept(ScreenResult.answer(AnswerEncoding.encode(List.of(answers))));
  }

  private InputCompletion completion() {
    var captured = ArgumentCaptor.forClass(InputCompletion.class);
    verify(coordinator).coordinate(same(player), captured.capture(), any());
    return captured.getValue();
  }

  private void startAsPlayer(String command) {
    player.addAttachment(plugin, "promptpaper.use", true);
    var result = manager.startSession(player, command);
    assertTrue(result.isStarted(), result::toString);
  }

  @Test
  void quickStartCombinesTheRecipientAndMessage() {
    startAsPlayer(QUICK_START);
    answerDialog("Sam");
    manager.handleChatInput(player, "Hello there");
    var result = completion();
    assertEquals(ExecuteAs.PLAYER, result.dispatchContext().executeAs());
    assertEquals("minecraft:tell Sam Hello there", result.assembledCommand());
  }

  @Test
  void theJavaScriptValidatorAcceptsOneTo64() throws IOException {
    Files.writeString(directory.resolve("prompt-config.yml"), JS_VALIDATOR);
    var stack = new PaperConfigLoader(plugin).snapshot().validators().bind("stack", player, plugin);
    for (var answer : List.of("1", "64")) assertTrue(stack.validate(answer), answer);
    for (var answer : List.of("0", "65", "many")) assertFalse(stack.validate(answer), answer);
  }

  @ParameterizedTest
  @ValueSource(strings = {"DeluxeMenus", "zMenu"})
  void menuActionsPromptTheClickerAndDispatchAsConsole(String menu) throws IOException {
    var file = directory.resolve("menu.yml");
    boolean deluxe = menu.equals("DeluxeMenus");
    Files.writeString(file, deluxe ? DELUXE_MENUS : Z_MENU);
    var yaml = new SnakeYamlDocument(file.toFile());
    var commands = yaml.getList(deluxe ? "left_click_commands" : "console-commands", String.class);
    if (deluxe) assertEquals("[close]", commands.getFirst());
    else assertTrue(yaml.getBoolean("close-inventory"));
    var action =
        ((String) commands.getLast())
            .replace(deluxe ? "%player_name%" : "%player%", player.getName());
    var prefix = (deluxe ? "[console] " : "") + "consoledelegate Alex ";
    assertTrue(action.startsWith(prefix), action);
    new ConsoleDelegateCommand(plugin)
        .startSession("CONSOLE", player, action.substring(prefix.length()));
    if (deluxe) {
      answerDialog("Blue");
    } else {
      manager.handleChatInput(player, "four");
      assertTrue(engine.hasActiveSession(player));
      manager.handleChatInput(player, "4");
    }
    var result = completion();
    assertEquals(ExecuteAs.CONSOLE, result.dispatchContext().executeAs());
    assertEquals(
        "minecraft:tell Alex " + (deluxe ? "Team preference Blue" : "Party size 4"),
        result.assembledCommand());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void inlineAndSavedDeliveryFormsHaveTheSameAnswerOrderAndActions(boolean preset)
      throws IOException {
    writeTimeoutExample();
    plugin.getConfigLoader().reload();
    var command = DELIVERY;
    var form = engine.getParser().parse(command).promptTags().get(1);
    if (preset) command = command.replace(form.rawTag(), "<@delivery>");
    startAsPlayer(command);
    answerDialog("Sam");
    assertEquals(
        60, engine.getSession(player).orElseThrow().currentPrompt().orElseThrow().timeout());
    performTicks(200);
    answerDialog("Paper", "two");
    assertTrue(player.nextMessage().contains("(Count)"));
    assertEquals(List.of("Sam"), engine.getSession(player).orElseThrow().answers());
    // The old form would warn here. The new form gets its own full countdown.
    performTicks(400);
    assertNull(player.nextMessage());
    performTicks(200);
    assertTrue(player.nextMessage().contains("30"));
    answerDialog("Paper", "2");
    var result = completion();
    assertEquals(List.of("Sam", "Paper", "2"), result.answers());
    assertEquals("minecraft:tell Sam Delivery Paper 2", result.assembledCommand());
    assertEquals(2, result.postCommands().size());
    var receipt = result.postCommands().getFirst();
    assertFalse(receipt.onCancel());
    assertEquals("minecraft:tell @s Sent {2} x {1} to {0}", receipt.command());
    assertTrue(result.postCommands().getLast().onCancel());
    assertEquals("minecraft:tell @s Notice cancelled", result.postCommands().getLast().command());
  }

  @Test
  void studioExamplesReloadTimeoutWarningsAndThePlayerPickerTogether() throws IOException {
    var loader = plugin.getConfigLoader();
    assertEquals(300, loader.getConfig().promptTimeout());
    assertTrue(loader.getConfig().promptTimeoutWarnings().isEmpty());
    assertEquals("", loader.getPromptConfig().playerUi().customTitle());
    assertEquals(54, loader.getPromptConfig().playerUi().size());

    writeTimeoutExample();
    Files.writeString(directory.resolve("prompt-config.yml"), PLAYER_PICKER);
    loader.reload();

    assertEquals(60, loader.getConfig().promptTimeout());
    assertEquals(List.of(30, 10, 5), loader.getConfig().promptTimeoutWarnings());
    var picker = loader.getPromptConfig().playerUi();
    assertEquals("Choose a teammate", picker.customTitle());
    assertEquals(27, picker.size());
  }
}

package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.mojang.brigadier.CommandDispatcher;
import dev.cyr1en.promptcore.ParserConfig;
import dev.cyr1en.promptcore.parser.CommandLineParser;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.factory.InlineTagMapper;
import dev.cyr1en.promptpaper.preset.*;
import dev.cyr1en.promptpaper.screen.ChatPromptScreen;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PresetCommandTest extends MockBukkitTest {
  @TempDir Path directory;
  PresetRegistry registry;
  PresetCommand command;
  CommandDispatcher<CommandSourceStack> dispatcher;
  CommandSourceStack source;
  PromptEngine engine;

  @BeforeEach
  void prepare() throws Exception {
    when(promptConfig.textCancelMessage()).thenReturn(" [Cancel]");
    when(promptConfig.textCancelHoverMessage()).thenReturn("Cancel this prompt");
    var file = directory.resolve("presets.json");
    Files.writeString(file, "{\"prompts\":[]}");
    registry = new PresetRegistry(file.toFile(), null);
    registry.reload();
    when(plugin.getPresetRegistry()).thenReturn(registry);
    engine = mock(PromptEngine.class);
    when(engine.getParser()).thenReturn(new CommandLineParser());
    when(plugin.getEngine()).thenReturn(engine);
    source = mock(CommandSourceStack.class);
    var sender = mock(CommandSender.class);
    when(sender.hasPermission("promptpaper.preset")).thenReturn(true);
    when(source.getSender()).thenReturn(sender);
    command = new PresetCommand(plugin);
    dispatcher = new CommandDispatcher<>();
    dispatcher.getRoot().addChild(new PromptRootCommand(plugin).build());
  }

  private int run(String arguments) throws Exception {
    return dispatcher.execute("commandprompter preset " + arguments, source);
  }

  @Test
  void addUpdateRemovePersistStructuredJson() throws Exception {
    assertEquals(1, run("add rename <a:Enter your new name -ds>"));
    var saved = assertInstanceOf(AnvilPrompt.class, registry.getPrompt("rename").orElseThrow());
    assertEquals("Enter your new name", saved.promptText());
    assertFalse(saved.sanitize());
    registry.reload();
    assertEquals(saved, registry.getPrompt("rename").orElseThrow());
    assertEquals(1, run("update rename <Enter your name>"));
    assertInstanceOf(ChatPrompt.class, registry.getPrompt("rename").orElseThrow());
    assertEquals(1, run("remove rename"));
    registry.reload();
    assertTrue(registry.getPromptIds().isEmpty());
  }

  @Test
  void onlyTheServersOwnPresetsAreSuggestedAndASharedOneIsNotRemoved() throws Exception {
    assertEquals(1, run("add mine <Name?>"));
    var file = directory.resolve("presets.json");
    registry.useShared(Files.readString(file).replace("mine", "shared").getBytes());
    assertTrue(registry.getPrompt("shared").isPresent());

    var typed = dispatcher.parse("commandprompter preset remove ", source);
    var suggested = dispatcher.getCompletionSuggestions(typed).get().getList();
    assertEquals(java.util.List.of("mine"), suggested.stream().map(s -> s.getText()).toList());

    var before = Files.readString(file);
    assertEquals(0, run("remove shared"));
    assertEquals(before, Files.readString(file));
    assertTrue(registry.getPrompt("shared").isPresent());
  }

  @Test
  void fieldValidatorsMustExistBeforeSavingAndRoundTripInInputOrder() throws Exception {
    var source =
        "add form <d:title:Order && d:text:Name -field-iv:name && d:body:Note && d:num[1,3]:Count -field-iv:count && d:choice[A,B]:Kind -field-iv:kind -iv:common>";
    when(validators.has("common")).thenReturn(true);
    when(validators.has("name")).thenReturn(true);
    when(validators.has("count")).thenReturn(true);
    assertEquals(0, run(source));
    assertTrue(registry.getPrompt("form").isEmpty());

    when(validators.has("kind")).thenReturn(true);
    assertEquals(1, run(source));
    registry.reload();
    var saved = assertInstanceOf(DialogPrompt.class, registry.getPrompt("form").orElseThrow());
    assertEquals(java.util.List.of("common", "name", "count", "kind"), saved.validatorAliases());
    assertEquals(
        java.util.List.of("Name", "Count", "Kind"),
        saved.renderedInputs().stream().map(DialogRow::label).toList());
  }

  @Test
  void savedChatPreservesConfiguredCancellationControls() throws Exception {
    var player = createPlayer();
    var tag = new CommandLineParser().parse("<What is your name?>").promptTags().getFirst();
    for (var enabled : new boolean[] {true, false}) {
      when(promptConfig.sendCancelText()).thenReturn(enabled);
      var inline = assertInstanceOf(ChatPrompt.class, InlineTagMapper.toPromptDefinition(tag));
      new ChatPromptScreen(plugin, player, inline).open();
      var inlineMessage = player.nextComponentMessage();

      var id = "chat" + enabled;
      assertEquals(1, run("add " + id + " <What is your name?>"));
      registry.reload();
      var saved = assertInstanceOf(ChatPrompt.class, registry.getPrompt(id).orElseThrow());
      assertEquals(
          new CancelBehavior(enabled, " [Cancel]", enabled, "Cancel this prompt"), saved.cancel());
      new ChatPromptScreen(plugin, player, saved).open();
      assertEquals(inlineMessage, player.nextComponentMessage());
    }
  }

  @Test
  void savedAnvilPreservesConfiguredLook() throws Exception {
    when(promptConfig.enableTitle()).thenReturn(true);
    when(promptConfig.customTitle()).thenReturn("&cRename item");
    when(promptConfig.anvilItem()).thenReturn("NAME_TAG");
    when(promptConfig.itemHoverText()).thenReturn("Type a name");
    when(promptConfig.itemCustomModelData()).thenReturn(7);
    when(promptConfig.itemDamage()).thenReturn(1);
    when(promptConfig.itemItemModel()).thenReturn("mypack:anvil/input");
    when(promptConfig.enableCancelItem()).thenReturn(true);
    when(promptConfig.anvilCancelItem()).thenReturn("BARRIER");
    when(promptConfig.cancelItemName()).thenReturn("&cCancel");
    when(promptConfig.cancelItemHoverText()).thenReturn("Click to cancel");
    when(promptConfig.cancelItemCustomModelData()).thenReturn(9);
    when(promptConfig.cancelItemItemModel()).thenReturn("mypack:anvil/cancel");

    assertEquals(1, run("add rename <a:Enter your new name>"));
    registry.reload();
    var saved = assertInstanceOf(AnvilPrompt.class, registry.getPrompt("rename").orElseThrow());
    assertEquals("&cRename item", saved.title());
    assertEquals(
        new AnvilButton(true, "", "NAME_TAG", "Type a name", 7, 1, "mypack:anvil/input"),
        saved.leftButton());
    assertEquals(
        new AnvilButton(
            true, "&cCancel", "BARRIER", "Click to cancel", 9, 0, "mypack:anvil/cancel"),
        saved.rightButton());

    // Blank or invalid YAML item models are omitted (saved as null) on preset update.
    when(promptConfig.itemItemModel()).thenReturn("");
    when(promptConfig.cancelItemItemModel()).thenReturn("Bad:Model");
    when(promptConfig.enableTitle()).thenReturn(false);
    assertEquals(1, run("update rename <a:Enter your new name>"));
    var untitled = assertInstanceOf(AnvilPrompt.class, registry.getPrompt("rename").orElseThrow());
    assertTrue(untitled.title().isBlank());
    assertFalse(untitled.title().isEmpty());
    assertNull(untitled.leftButton().itemModel());
    assertNull(untitled.rightButton().itemModel());
  }

  @Test
  void rejectsInvalidInlineDialogItemModelAndPreservesValidOne() throws Exception {
    var bytes = Files.readAllBytes(registry.getPromptsFile().toPath());
    var snapshot = registry.getSnapshot();

    assertEquals(0, run("add badmodel <d:body[item,item_model=Bad:Model]:PAPER && d:text:Name>"));
    assertArrayEquals(bytes, Files.readAllBytes(registry.getPromptsFile().toPath()));
    assertSame(snapshot, registry.getSnapshot());

    assertEquals(
        1,
        run(
            "add goodmodel <d:body[item_model=mypack:ui/badge,width=200]:PAPER &&"
                + " d:text:Name>"));
    registry.reload();
    var saved =
        assertInstanceOf(
            dev.cyr1en.promptpaper.preset.DialogPrompt.class,
            registry.getPrompt("goodmodel").orElseThrow());
    assertEquals(
        dev.cyr1en.promptpaper.preset.DialogBodyType.ITEM, saved.base().body().getFirst().type());
    assertEquals("mypack:ui/badge", saved.base().body().getFirst().itemModel());
  }

  @Test
  void rejectsInvalidInputWithoutChangingFileOrSnapshot() throws Exception {
    var bytes = Files.readAllBytes(registry.getPromptsFile().toPath());
    var snapshot = registry.getSnapshot();
    for (var input :
        new String[] {
          "plain text",
          "<one> <two>",
          "say <one>",
          "<one> trailing",
          "<@missing>",
          "<!say hello>",
          "<a:unfinished",
          "<unknown:hello>",
          "<first && d:text:second>",
          "<text -iv:missing>"
        }) {
      assertEquals(0, run("add bad " + input), input);
      assertArrayEquals(bytes, Files.readAllBytes(registry.getPromptsFile().toPath()));
      assertSame(snapshot, registry.getSnapshot());
    }
    assertEquals(0, run("update absent <text>"));
    assertEquals(0, run("remove absent"));
  }

  @Test
  void anInlinePrefixedIdIsAnOrdinaryPresetId() throws Exception {
    assertEquals(1, run("add inline-reason <text>"));
    registry.reload();
    assertFalse(registry.getPrompt("inline-reason").orElseThrow().inline());
  }

  @Test
  void duplicateAndMissingArgumentsAreRejected() throws Exception {
    assertEquals(1, run("add existing <text>"));
    assertEquals(0, run("add existing <replacement>"));
    assertThrows(
        com.mojang.brigadier.exceptions.CommandSyntaxException.class, () -> run("add missing"));
    assertThrows(
        com.mojang.brigadier.exceptions.CommandSyntaxException.class,
        () -> run("remove existing <extra>"));
  }

  @Test
  void permissionAndReloadGatePreventEdits() throws Exception {
    var sender = source.getSender();
    when(sender.hasPermission("promptpaper.preset")).thenReturn(false);
    assertThrows(
        com.mojang.brigadier.exceptions.CommandSyntaxException.class, () -> run("add nope <text>"));
    when(sender.hasPermission("promptpaper.admin")).thenReturn(true);
    assertEquals(1, run("add admin <text>"));
    when(engine.isReloadInProgress()).thenReturn(true);
    assertEquals(0, run("remove admin"));
    assertTrue(registry.getPrompt("admin").isPresent());
  }

  @Test
  void completesExistingPromptIdsAndAcceptsConfiguredDelimiters() throws Exception {
    when(engine.getParser()).thenReturn(new CommandLineParser(new ParserConfig("[", "]", "\\")));
    assertEquals(1, run("add reason [Why?]"));
    var results =
        dispatcher
            .getCompletionSuggestions(dispatcher.parse("commandprompter preset update re", source))
            .get();
    assertEquals(
        java.util.List.of("reason"), results.getList().stream().map(s -> s.getText()).toList());
  }

  @Test
  void aServerPickerCanBeSaved() throws Exception {
    assertEquals(1, run("add travel <srv:Where to?>"));
    assertEquals(1, run("add form <d:server:Where to?>"));
    registry.reload();

    var picker = assertInstanceOf(ServerUiPrompt.class, registry.getPrompt("travel").orElseThrow());
    assertEquals("Where to?", picker.promptText());
    var form = assertInstanceOf(DialogPrompt.class, registry.getPrompt("form").orElseThrow());
    assertEquals(InputType.SERVER, form.renderedInputs().getFirst().inputType());
  }
}

package dev.cyr1en.promptpaper.factory;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.BuiltInPromptType;
import dev.cyr1en.promptcore.ParserConfig;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.parser.CommandLineParser;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import dev.cyr1en.promptpaper.preset.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InlinePresetConversionTest {
  private static final Map<String, ScreenType> MAPPINGS =
      Map.of("ask", ScreenType.CHAT, "approve", ScreenType.CONFIRMATION, "pick", ScreenType.ITEM);

  /** Parses as the engine does, with the screen-mapping aliases resolved to their built-in type. */
  private static final CommandLineParser PARSER =
      new CommandLineParser(
          ParserConfig.ANGLE_BRACKETS,
          null,
          key ->
              java.util.Optional.ofNullable(MAPPINGS.get(key))
                  .map(type -> BuiltInPromptType.valueOf(type.name())));

  private PromptDefinition convert(String source) {
    var tag = PARSER.parse(source).promptTags().getFirst();
    var definition =
        InlineTagMapper.toPromptDefinition(
            tag,
            MAPPINGS,
            "saved",
            DialogConfig.legacy("Configured title", "Confirm", "Yes", "Cancel", "No"));
    var gson = PresetGson.presetGson();
    var json = gson.toJsonTree(definition);
    assertFalse(
        json.getAsJsonObject().has("prompt"), "Must persist structured fields, not inline source");
    var loaded = gson.fromJson(json, PromptDefinition.class);
    assertEquals(definition, loaded);
    return loaded;
  }

  @Test
  void onlyTheRuntimeConversionIsMarkedInlineAndJsonNeverCarriesTheMark() {
    var tag = PARSER.parse("<a:Name>").promptTags().getFirst();
    var runtime = InlineTagMapper.toPromptDefinition(tag, MAPPINGS);
    var saved =
        InlineTagMapper.toPromptDefinition(
            tag, MAPPINGS, "saved", DialogConfig.legacy("T", "C", "Y", "X", "N"));

    assertTrue(runtime.inline());
    assertFalse(saved.inline());
    var gson = PresetGson.presetGson();
    var json = gson.toJsonTree(runtime).getAsJsonObject();
    assertFalse(json.has("inline"), json.toString());
    json.addProperty("inline", true);
    assertFalse(gson.fromJson(json, PromptDefinition.class).inline());
  }

  @Test
  void savedSensitivePromptKeepsItsBehaviorAndOtherFlags() {
    var saved = convert("<ask:PIN -sensitive -allowargs -timeout:10>");
    var options = saved.behavior();
    assertTrue(options.sensitive());
    assertEquals(Map.of("allowargs", "true"), options.flags());
    var tag = options.apply(PARSER.parse("<@saved>").promptTags().getFirst(), true, null);
    assertTrue(tag.sensitive());
    assertTrue(tag.allowsArgs());
    assertEquals(10, tag.timeout());
    assertFalse(convert("<ask:Public -allowargs>").behavior().sensitive());
  }

  @Test
  void aSavedPlayerPromptStillFollows() {
    var saved = assertInstanceOf(PlayerUiPrompt.class, convert("<p:Who? -follow>"));
    assertTrue(saved.follow());
    assertEquals("Who?", saved.promptText());
    assertNull(saved.behavior(), "it has a field of its own");
    assertFalse(((PlayerUiPrompt) convert("<p:Who? -allowargs>")).follow());
  }

  @Test
  void everyBuiltInTypeRoundTripsThroughJson() {
    for (var entry :
        Map.of(
                "<Question>",
                "chat",
                "<a:Name>",
                "anvil",
                "<s:Question>",
                "sign",
                "<p:Pick>",
                "player_ui",
                "<d:text:Name>",
                "dialog",
                "<c:Proceed?>",
                "confirmation",
                "<i:Pick item>",
                "item")
            .entrySet()) {
      assertEquals(entry.getValue(), convert(entry.getKey()).type());
    }
  }

  @Test
  void confirmationAndItemPreserveTrailingBackslashInQuotedText() {
    for (var key : java.util.List.of("i", "pick")) {
      var item = assertInstanceOf(ItemPrompt.class, convert("<" + key + ":\"Path C:\\\\\">"));
      assertEquals("Path C:\\", item.promptText());
    }
    for (var key : java.util.List.of("c", "confirm", "confirmation", "approve")) {
      var confirmation =
          assertInstanceOf(ConfirmationPrompt.class, convert("<" + key + ":\"Path C:\\\\\">"));
      assertEquals("Path C:\\", confirmation.promptText());
    }
  }

  @Test
  void confirmationAliasKeepsTrailingGrammarFlags() {
    for (var key : java.util.List.of("c", "approve")) {
      var confirmation =
          assertInstanceOf(
              ConfirmationPrompt.class,
              convert("<" + key + ":Proceed? | Yes | No -value -mode:gui -sound:ui.button.click>"));
      assertEquals("Proceed?", confirmation.promptText());
      assertEquals("Yes", confirmation.confirmText());
      assertEquals("No", confirmation.cancelText());
      assertTrue(confirmation.valueMode(), key);
      assertEquals(dev.cyr1en.promptcore.ConfirmationMode.GUI, confirmation.mode(), key);
      assertEquals("ui.button.click", confirmation.sound(), key);
      assertNull(confirmation.behavior(), "grammar flags must not leak into custom flags");
    }
  }

  @Test
  void itemAliasKeepsTrailingGrammarFlags() {
    for (var key : java.util.List.of("i", "pick")) {
      var item =
          assertInstanceOf(
              ItemPrompt.class,
              convert("<" + key + ":Choose a block -source:catalog -cat:blocks -sound:ui.toast>"));
      assertEquals("Choose a block", item.promptText());
      assertEquals(dev.cyr1en.promptcore.ItemSource.CATALOG, item.source(), key);
      assertEquals("blocks", item.category(), key);
      assertEquals("ui.toast", item.sound(), key);
      assertNull(item.behavior(), "grammar flags must not leak into custom flags");
    }
  }

  @Test
  void aliasReadsUnrelatedFlagsLikeTheBuiltInKeyAndRejectsMalformedGrammarFlags() {
    var confirmation =
        assertInstanceOf(ConfirmationPrompt.class, convert("<approve:Proceed? -glow -value>"));
    assertTrue(confirmation.valueMode());
    assertEquals(convert("<c:Proceed? -glow -value>"), confirmation);
    assertThrows(
        IllegalArgumentException.class, () -> convert("<approve:Proceed? -mode:sideways>"));
    assertThrows(IllegalArgumentException.class, () -> convert("<pick:Pick -source:\"a b\">"));
    assertThrows(IllegalArgumentException.class, () -> convert("<pick:Pick -cat:Not_Valid>"));
  }

  @Test
  void bareTitleFlagUsesPromptTextNotGrammarSource() {
    for (var key : java.util.List.of("c", "approve")) {
      var confirmation =
          assertInstanceOf(
              ConfirmationPrompt.class,
              convert("<" + key + ":Disband town? | Yes | No -mode:gui -t>"));
      assertEquals("Disband town?", confirmation.titleDisplay().main(), key);
    }
    for (var key : java.util.List.of("i", "pick")) {
      var item =
          assertInstanceOf(ItemPrompt.class, convert("<" + key + ":Pick an item -source:hand -t>"));
      assertEquals("Pick an item", item.titleDisplay().main(), key);
    }
    var dialog = assertInstanceOf(DialogPrompt.class, convert("<d:title:Form && d:text:Name -t>"));
    assertEquals("Form", dialog.titleDisplay().main());
    var chat = assertInstanceOf(ChatPrompt.class, convert("<Your age? -t>"));
    assertEquals("Your age?", chat.titleDisplay().main());
  }

  @Test
  void dialogPreservesLayoutAndAllInputConstraints() {
    var dialog =
        assertInstanceOf(
            DialogPrompt.class,
            convert(
                "<d:title:Form && d:body[plain,300]:Instructions && d:choice[set,add]:Mode && d:num[0,24,2,6]:Amount && d:text[80,3,250]:Reason>"));
    assertEquals("Form", dialog.title());
    assertEquals("Instructions", dialog.base().body().getFirst().content());
    assertEquals(300, dialog.base().body().getFirst().width());
    assertEquals(3, dialog.base().inputs().size());
    assertEquals(
        java.util.List.of("set", "add"), dialog.base().inputs().get(0).constraintsAsStrings());
    var range = dialog.base().inputs().get(1).constraints();
    assertEquals(
        java.util.List.of(0f, 24f, 2f, 6f), range.stream().map(v -> v.getAsFloat()).toList());
    var text = dialog.base().inputs().get(2);
    assertEquals(80, text.maxLength());
    assertEquals(3, text.maxLines());
    assertEquals(250, text.width());
  }

  @Test
  void tabCompletionPersistsSourceAndThresholdWithoutConflictingActions() {
    var tab = assertInstanceOf(DialogPrompt.class, convert("<d:tab[12]:Choose>"));
    assertEquals("Choose", tab.title());
    assertEquals(ActionsSource.TAB_COMPLETION, tab.dialogType().actionsSource());
    assertEquals(12, tab.dialogType().maxButtons());
    assertTrue(tab.base().inputs().isEmpty());
    assertFalse(
        PresetGson.presetGson()
            .toJsonTree(tab)
            .getAsJsonObject()
            .getAsJsonObject("dialog_type")
            .has("actions"));
  }

  @Test
  void tabCompletionWithoutInstructionKeepsConfiguredTitle() {
    var tab = assertInstanceOf(DialogPrompt.class, convert("<d:tab:>"));
    assertEquals("Configured title", tab.title());
  }

  @Test
  void executionOptionsAndPlaceholdersSurviveJson() {
    var definition =
        assertInstanceOf(
            ChatPrompt.class,
            convert("<Hello %player_name% -ds -int -iv:whole -timeout:30 -breakIf:{0} == 5>"));
    assertEquals("Hello %player_name%", definition.promptText());
    assertFalse(definition.sanitize());
    var behavior = definition.behavior();
    assertEquals("whole", behavior.validatorAlias());
    assertEquals(PromptTag.AnswerType.INTEGER, behavior.answerType());
    assertEquals(30, behavior.timeout());
    // A screen-mappings alias reads its flags exactly as the built-in key does.
    assertEquals(convert("<Hello -theme:dark>"), convert("<ask:Hello -theme:dark>"));
    assertEquals("{0} == 5", behavior.breakIf());
  }

  @Test
  void inlineDialogBodyItemModelSurvivesConversionAndJsonSerialization() {
    var dialog =
        assertInstanceOf(
            DialogPrompt.class,
            convert("<d:body[item,item_model=mypack:ui/badge]:PAPER && d:text:Name>"));
    assertEquals(1, dialog.base().body().size());
    var itemBody = dialog.base().body().getFirst();
    assertEquals(DialogBodyType.ITEM, itemBody.type());
    assertEquals("PAPER", itemBody.material());
    assertEquals("mypack:ui/badge", itemBody.itemModel());
    var json =
        PresetGson.presetGson()
            .toJsonTree(dialog)
            .getAsJsonObject()
            .getAsJsonObject("base")
            .getAsJsonArray("body")
            .get(0)
            .getAsJsonObject();
    assertEquals("mypack:ui/badge", json.get("item_model").getAsString());

    // Order-independent: item_model before width still infers ITEM body type.
    var reordered =
        assertInstanceOf(
            DialogPrompt.class,
            convert("<d:body[item_model=mypack:ui/badge,width=200]:PAPER && d:text:Name>"));
    assertEquals(DialogBodyType.ITEM, reordered.base().body().getFirst().type());
    assertEquals("mypack:ui/badge", reordered.base().body().getFirst().itemModel());
  }

  @Test
  void aServerTagBecomesAServerPrompt() {
    var saved = assertInstanceOf(ServerUiPrompt.class, convert("<srv:Where to? -timeout:10>"));
    assertEquals("server_ui", saved.type());
    assertEquals("Where to?", saved.promptText());
    assertFalse(saved.sanitize());
    assertEquals(10, saved.behavior().timeout());
    assertNull(saved.nextButton());
  }

  @Test
  void aServerFieldKeepsItsKindAndItsValidator() {
    var saved =
        assertInstanceOf(
            DialogPrompt.class, convert("<d:server:Where to? -field-iv:open && d:text:Why?>"));
    var row = saved.renderedInputs().getFirst();
    assertEquals(InputType.SERVER, row.inputType());
    assertEquals("Where to?", row.label());
    assertEquals(List.of("open"), saved.validatorAliases());
  }
}

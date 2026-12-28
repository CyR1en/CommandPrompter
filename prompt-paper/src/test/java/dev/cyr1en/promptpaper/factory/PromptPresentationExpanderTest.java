package dev.cyr1en.promptpaper.factory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.JsonPrimitive;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.TitleConfig;
import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import dev.cyr1en.promptpaper.preset.ActionButtonConfig;
import dev.cyr1en.promptpaper.preset.AnvilButton;
import dev.cyr1en.promptpaper.preset.AnvilPrompt;
import dev.cyr1en.promptpaper.preset.CancelBehavior;
import dev.cyr1en.promptpaper.preset.ChatPrompt;
import dev.cyr1en.promptpaper.preset.DialogBaseConfig;
import dev.cyr1en.promptpaper.preset.DialogBodyConfig;
import dev.cyr1en.promptpaper.preset.DialogBodyType;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.DialogRow;
import dev.cyr1en.promptpaper.preset.DialogType;
import dev.cyr1en.promptpaper.preset.DialogTypeConfig;
import dev.cyr1en.promptpaper.preset.InputType;
import dev.cyr1en.promptpaper.preset.PlayerUiPrompt;
import dev.cyr1en.promptpaper.preset.PromptDefinition;
import dev.cyr1en.promptpaper.preset.ServerUiPrompt;
import dev.cyr1en.promptpaper.preset.SignPrompt;
import dev.cyr1en.promptpaper.preset.UIButton;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Direct unit coverage for {@link PromptPresentationExpander} — the single
 * presentation-materialization boundary. Uses a deterministic non-idempotent expander ({@code value
 * -> "[" + value + "]"}) so every assertion proves a field was expanded exactly once, and semantic
 * / parser fields can be asserted byte-for-byte unchanged.
 *
 * <p>No MockBukkit inventories are involved: the expander never touches Bukkit APIs, so a bare
 * mocked {@link Player} suffices.
 */
class PromptPresentationExpanderTest {

  private Player player;
  private PromptPresentationExpander expander;

  @BeforeEach
  void setUp() {
    player = mock(Player.class);
    expander = new PromptPresentationExpander((p, value) -> "[" + value + "]");
  }

  private PromptDefinition expand(PromptDefinition raw) {
    return expander.expand(player, raw);
  }

  // ------------------------------------------------------------------
  // Chat
  // ------------------------------------------------------------------

  @Test
  void chatExpandsPresentationFieldsExactlyOnce() {
    var raw =
        new ChatPrompt(
            "chat",
            "chat_id",
            "prompt %a%",
            new CancelBehavior(true, "cancel %b%", false, "hover %c%"),
            true,
            new TitleConfig("main %d%", "sub %e%", 40));

    var out = (ChatPrompt) expand(raw);

    assertEquals("[prompt %a%]", out.promptText());
    assertEquals("[cancel %b%]", out.cancel().message());
    assertEquals("[hover %c%]", out.cancel().hoverMessage());
    assertEquals("[main %d%]", out.titleDisplay().main());
    assertEquals("[sub %e%]", out.titleDisplay().sub());
    // Semantic fields byte-for-byte unchanged.
    assertEquals("chat", out.type());
    assertEquals("chat_id", out.id());
    assertTrue(out.sanitize());
    assertEquals(true, out.cancel().send());
    assertEquals(false, out.cancel().clickable());
    assertEquals(40, out.titleDisplay().ticks());
  }

  @Test
  void chatNullTitleDisplayAndEmptyCancelStringsStayRaw() {
    var raw =
        new ChatPrompt(
            "chat", "chat_id", "prompt %a%", new CancelBehavior(false, "", false, ""), false);

    var out = (ChatPrompt) expand(raw);

    assertEquals("[prompt %a%]", out.promptText());
    assertEquals("", out.cancel().message());
    assertEquals("", out.cancel().hoverMessage());
    assertNull(out.titleDisplay());
    assertTrue(!out.sanitize());
  }

  // ------------------------------------------------------------------
  // Anvil
  // ------------------------------------------------------------------

  @Test
  void anvilExpandsPresentationFieldsExactlyOnce() {
    var raw =
        new AnvilPrompt(
            "anvil",
            "anvil_id",
            "anvil %a%",
            "prompt %b%",
            new AnvilButton(true, "left %c%", "STONE", "left hover %d%", 7, 1, "mypack:%keep_l%"),
            new AnvilButton(
                true, "right %e%", "minecraft:DIAMOND", "right hover %f%", 9, 0, "mypack:%keep_r%"),
            false,
            new TitleConfig("main %g%", null, 50));

    var out = (AnvilPrompt) expand(raw);

    assertEquals("[anvil %a%]", out.title());
    assertEquals("[prompt %b%]", out.promptText());
    assertEquals("[left %c%]", out.leftButton().buttonText());
    assertEquals("[left hover %d%]", out.leftButton().buttonHoverText());
    assertEquals("[right %e%]", out.rightButton().buttonText());
    assertEquals("[right hover %f%]", out.rightButton().buttonHoverText());
    assertEquals("[main %g%]", out.titleDisplay().main());
    assertNull(out.titleDisplay().sub());
    // Semantic fields byte-for-byte unchanged.
    assertEquals("anvil", out.type());
    assertEquals("anvil_id", out.id());
    assertTrue(!out.sanitize());
    assertEquals("STONE", out.leftButton().buttonIcon());
    assertEquals("minecraft:DIAMOND", out.rightButton().buttonIcon());
    assertEquals(true, out.leftButton().show());
    assertEquals(7, out.leftButton().customModelData());
    assertEquals(1, out.leftButton().damage());
    assertEquals(0, out.rightButton().damage());
    assertEquals(9, out.rightButton().customModelData());
    assertEquals("mypack:%keep_l%", out.leftButton().itemModel());
    assertEquals("mypack:%keep_r%", out.rightButton().itemModel());
    assertEquals(50, out.titleDisplay().ticks());
  }

  // ------------------------------------------------------------------
  // Sign
  // ------------------------------------------------------------------

  @Test
  void signExpandsPromptTextAndEveryDefaultLine() {
    var raw =
        new SignPrompt(
            "sign",
            "sign_id",
            "prompt %a%",
            List.of("line one %b%", "line two %c%"),
            true,
            new TitleConfig("", "sub %d%", null));

    var out = (SignPrompt) expand(raw);

    assertEquals("[prompt %a%]", out.promptText());
    assertEquals(List.of("[line one %b%]", "[line two %c%]"), out.defaultLines());
    // Empty title main is preserved for the factory fallback; sub is expanded once.
    assertEquals("", out.titleDisplay().main());
    assertEquals("[sub %d%]", out.titleDisplay().sub());
    assertNull(out.titleDisplay().ticks());
    // Semantic fields byte-for-byte unchanged.
    assertEquals("sign", out.type());
    assertEquals("sign_id", out.id());
    assertTrue(out.sanitize());
  }

  @Test
  void signEmptyDefaultLinesStayEmpty() {
    var raw = new SignPrompt("sign", "sign_id", "prompt %a%", List.of(), true);
    var out = (SignPrompt) expand(raw);
    assertEquals("[prompt %a%]", out.promptText());
    assertTrue(out.defaultLines().isEmpty());
  }

  // ------------------------------------------------------------------
  // Player UI
  // ------------------------------------------------------------------

  @Test
  void playerUiExpandsPromptTextAndButtonsButNeverFilterOrIcons() {
    var raw =
        new PlayerUiPrompt(
            "player_ui",
            "pui_id",
            "prompt %a%",
            "world %filter%",
            new UIButton(
                true, 3, "cancel %b%", "BARRIER", "cancel hover %c%", 5, "mypack:%keep_c%"),
            new UIButton(true, 4, "prev %d%", "ARROW", "prev hover %e%", 6, "mypack:%keep_p%"),
            null,
            false,
            new TitleConfig("main %f%", null, 20));

    var out = (PlayerUiPrompt) expand(raw);

    assertEquals("[prompt %a%]", out.promptText());
    assertEquals("[cancel %b%]", out.cancelButton().buttonText());
    assertEquals("[cancel hover %c%]", out.cancelButton().buttonHoverText());
    assertEquals("[prev %d%]", out.previousButton().buttonText());
    assertEquals("[prev hover %e%]", out.previousButton().buttonHoverText());
    assertEquals("[main %f%]", out.titleDisplay().main());
    // Semantic fields byte-for-byte unchanged.
    assertEquals("world %filter%", out.filter());
    assertEquals("BARRIER", out.cancelButton().buttonIcon());
    assertEquals(3, out.cancelButton().slot());
    assertEquals(5, out.cancelButton().customModelData());
    assertEquals(true, out.cancelButton().show());
    assertEquals("ARROW", out.previousButton().buttonIcon());
    assertEquals(4, out.previousButton().slot());
    assertEquals(6, out.previousButton().customModelData());
    assertEquals("mypack:%keep_c%", out.cancelButton().itemModel());
    assertEquals("mypack:%keep_p%", out.previousButton().itemModel());
    // Null buttons stay null.
    assertNull(out.nextButton());
    assertTrue(!out.sanitize());
    assertEquals(20, out.titleDisplay().ticks());
  }

  // ------------------------------------------------------------------
  // Dialog (JSON preset model)
  // ------------------------------------------------------------------

  @Test
  void dialogExpandsPresentationFieldsButNeverConstraintsOrReturnValues() {
    var body = new DialogBodyConfig(DialogBodyType.PLAIN_MESSAGE, "body %a%", null, 1);
    var item = new DialogBodyConfig(DialogBodyType.ITEM, null, "STONE", 3, 64, "mypack:%keep_b%");
    var textRow = new DialogRow("label %b%", InputType.TEXT, null, "validator_%keep%");
    var numRow =
        new DialogRow(
            "num %c%",
            InputType.NUMBER, List.of(new JsonPrimitive(1), new JsonPrimitive(10)), 50, 2, 300);
    var base = new DialogBaseConfig(List.of(body, item), List.of(textRow, numRow));

    var action = new ActionButtonConfig("act %d%", "act tip %e%", "ret %f%");
    var exit = new ActionButtonConfig("exit %g%", null, "exit ret %h%");
    var confirm = new ActionButtonConfig("confirm %i%", "confirm tip %j%", null);
    var cancel = new ActionButtonConfig("cancel %k%", null, null);
    var dt =
        new DialogTypeConfig(
            DialogType.MULTI_ACTION, 3, List.of(action), null, exit, confirm, cancel);

    var raw =
        new DialogPrompt(
            "dialog", "dialog_id", "title %z%", base, dt, true, new TitleConfig("t %l%", null, 70));

    var out = (DialogPrompt) expand(raw);

    assertEquals("[title %z%]", out.title());
    assertEquals("[body %a%]", out.base().body().get(0).content());
    assertNull(out.base().body().get(1).content());
    assertEquals("mypack:%keep_b%", out.base().body().get(1).itemModel());
    assertEquals("STONE", out.base().body().get(1).material());
    assertEquals(3, out.base().body().get(1).amount());
    assertEquals(64, out.base().body().get(1).width());
    assertEquals("[label %b%]", out.base().inputs().get(0).label());
    assertEquals("validator_%keep%", out.base().inputs().get(0).validatorAlias());
    assertEquals("[num %c%]", out.base().inputs().get(1).label());
    assertEquals("[act %d%]", out.dialogType().actions().get(0).label());
    assertEquals("[act tip %e%]", out.dialogType().actions().get(0).tooltip());
    assertEquals("[exit %g%]", out.dialogType().exitAction().label());
    assertNull(out.dialogType().exitAction().tooltip());
    assertEquals("[confirm %i%]", out.dialogType().confirmAction().label());
    assertEquals("[confirm tip %j%]", out.dialogType().confirmAction().tooltip());
    assertEquals("[cancel %k%]", out.dialogType().cancelAction().label());
    assertNull(out.dialogType().cancelAction().tooltip());
    assertEquals("[t %l%]", out.titleDisplay().main());
    // Semantic / parser fields byte-for-byte unchanged.
    assertEquals("dialog", out.type());
    assertEquals("dialog_id", out.id());
    assertTrue(out.sanitize());
    // Dialog constraints / numeric limits / dimensions.
    assertEquals("1", out.base().inputs().get(1).constraintsAsStrings().get(0));
    assertEquals("10", out.base().inputs().get(1).constraintsAsStrings().get(1));
    assertEquals(50, out.base().inputs().get(1).maxLength());
    assertEquals(2, out.base().inputs().get(1).maxLines());
    assertEquals(300, out.base().inputs().get(1).width());
    assertEquals(InputType.NUMBER, out.base().inputs().get(1).inputType());
    // Action return values.
    assertEquals("ret %f%", out.dialogType().actions().get(0).returnValue());
    assertEquals("exit ret %h%", out.dialogType().exitAction().returnValue());
    assertNull(out.dialogType().confirmAction().returnValue());
    assertNull(out.dialogType().cancelAction().returnValue());
    // Dialog-type layout semantics.
    assertEquals(DialogType.MULTI_ACTION, out.dialogType().type());
    assertEquals(3, out.dialogType().columns());
    assertNull(out.dialogType().actionsSource());
    assertEquals(70, out.titleDisplay().ticks());
  }

  @Test
  void dialogPreservesNullBaseAndNullActions() {
    var dt =
        new DialogTypeConfig(
            DialogType.CONFIRMATION,
            null,
            null,
            null,
            null,
            new ActionButtonConfig("confirm %a%", null, null),
            null);
    var raw = new DialogPrompt("dialog", "dialog_id", "title %b%", null, dt, true);

    var out = (DialogPrompt) expand(raw);

    assertNull(out.base());
    assertEquals("[title %b%]", out.title());
    assertTrue(out.dialogType().actions().isEmpty());
    assertEquals("[confirm %a%]", out.dialogType().confirmAction().label());
    assertNull(out.dialogType().cancelAction());
  }

  // ------------------------------------------------------------------
  // Components that are not text
  // ------------------------------------------------------------------

  /**
   * One inline tag per screen type. Each has a title, a timeout, an answer type and a custom flag,
   * so the definition mapped from it has every optional component set.
   */
  private static List<PromptTag> oneTagPerScreenType() {
    var tags = new ArrayList<PromptTag>();
    for (var source :
        List.of(
            new String[] {"", null, "Name?"},
            new String[] {"a", null, "Name?"},
            new String[] {"s", null, "Name?"},
            new String[] {"p", null, "Who?"},
            new String[] {"d", "text", "Name?"},
            new String[] {"c", null, "Sure?"},
            new String[] {"i", null, "Which?"},
            new String[] {"srv", null, "Where?"})) {
      tags.add(
          new PromptTag(
              "<" + source[0] + ":" + source[2] + ">",
              source[0],
              source[1],
              source[2],
              false,
              null,
              PromptTag.AnswerType.STRING,
              List.of(),
              false,
              new TitleConfig("Main", "Sub", 40),
              30,
              Map.of("rarity", "rare"),
              null));
    }
    return tags;
  }

  /**
   * Screens show the configured defaults for an inline prompt and the definition's own presentation
   * for a preset, so the marker has to come out of the expander as it went in.
   */
  @Test
  void inlineMarkerSurvivesExpansionForEveryScreenType() {
    var dialogDefaults = DialogConfig.legacy("Dialog", "Confirm", "", "Cancel", "");
    var types = new ArrayList<String>();
    for (var tag : oneTagPerScreenType()) {
      var inline = InlineTagMapper.toPromptDefinition(tag);
      types.add(inline.type());
      assertTrue(inline.inline(), inline.type());
      assertTrue(expander.expandInline(player, inline).inline(), inline.type());
      assertTrue(expander.expandInline(player, inline, true).inline(), inline.type());

      var saved = InlineTagMapper.toPromptDefinition(tag, Map.of(), "saved", dialogDefaults);
      assertFalse(saved.inline(), saved.type());
      assertFalse(expander.expand(player, saved).inline(), saved.type());
    }
    assertEquals(
        List.of(
            "chat", "anvil", "sign", "player_ui", "dialog", "confirmation", "item", "server_ui"),
        types);
  }

  /**
   * The expander copies every record by hand, and a component it leaves out silently takes its
   * default. An expansion that changes no text must therefore return an equal definition.
   */
  @Test
  void expansionThatChangesNoTextKeepsEveryComponent() {
    var unchanged = new PromptPresentationExpander((p, value) -> value);
    for (var tag : oneTagPerScreenType()) {
      var inline = InlineTagMapper.toPromptDefinition(tag);
      assertNotNull(inline.behavior(), inline.type());
      assertNotNull(inline.titleDisplay(), inline.type());
      assertEquals(inline, unchanged.expand(player, inline), inline.type());
    }
  }

  // ------------------------------------------------------------------
  // Inline (compound) dialog tags
  // ------------------------------------------------------------------

  private void grantInlinePlaceholders() {
    when(player.hasPermission(PromptPresentationExpander.INLINE_PLACEHOLDER_PERMISSION))
        .thenReturn(true);
  }

  @Test
  void consoleAuthoredInlineTagIsExpandedWithoutRecipientPermission() {
    var recording = new PromptPresentationExpander((p, value) -> "[" + value + "]");
    var tag =
        new PromptTag(
            "<a:%player_name%>",
            "a",
            null,
            "%player_name%",
            true,
            null,
            PromptTag.AnswerType.NONE,
            List.of(),
            false,
            null);

    var inline =
        (AnvilPrompt) recording.expandInline(player, InlineTagMapper.toPromptDefinition(tag), true);
    var inlineDialog = recording.expandInlineDialog(player, tag, true);

    assertEquals("[%player_name%]", inline.promptText());
    assertEquals("[%player_name%]", inlineDialog.displayText());
  }

  @Test
  void inlineTagNeverReachesDelegateButPresetDefinitionStillDoes() {
    var calls = new ArrayList<String>();
    var recording =
        new PromptPresentationExpander(
            (p, value) -> {
              calls.add(value);
              return "[" + value + "]";
            });
    var tag =
        new PromptTag(
            "<a:%player_name%>",
            "a",
            null,
            "%player_name%",
            true,
            null,
            PromptTag.AnswerType.NONE,
            List.of(),
            false,
            new TitleConfig("%server_name%", "%player_uuid%", 20));

    var inline =
        (AnvilPrompt) recording.expandInline(player, InlineTagMapper.toPromptDefinition(tag));
    var inlineDialog = recording.expandInlineDialog(player, tag);

    assertEquals("%player_name%", inline.promptText());
    assertEquals("%server_name%", inline.titleDisplay().main());
    assertEquals("%player_uuid%", inline.titleDisplay().sub());
    assertEquals("%player_name%", inlineDialog.displayText());
    assertEquals("%server_name%", inlineDialog.title().main());
    assertTrue(calls.isEmpty(), "inline text must never reach the expansion delegate: " + calls);

    var preset =
        (ChatPrompt)
            recording.expand(
                player,
                new ChatPrompt(
                    "chat", "p", "%player_name%", new CancelBehavior(false, "", false, ""), true));

    assertEquals("[%player_name%]", preset.promptText());
    assertEquals(List.of("%player_name%"), calls);
  }

  @Test
  void inlineCompoundSubTagsNeverReachDelegate() {
    var calls = new ArrayList<String>();
    var recording =
        new PromptPresentationExpander(
            (p, value) -> {
              calls.add(value);
              return "[" + value + "]";
            });
    var row = new PromptTag("<d:text:%player_name%>", "d", "text", "%player_name%");
    var block =
        new PromptTag(
            "<d:text:%player_name%>",
            "d", null, "", true, null, PromptTag.AnswerType.NONE, List.of(row), false);

    var out = recording.expandInlineDialog(player, block);

    assertEquals("%player_name%", out.subTags().get(0).displayText());
    assertTrue(calls.isEmpty());
  }

  @Test
  void inlineTagIsExpandedForPlayersHoldingTheOptInPermission() {
    grantInlinePlaceholders();
    var tag = new PromptTag("<a:%player_name%>", "a", null, "%player_name%");

    var out = (AnvilPrompt) expander.expandInline(player, InlineTagMapper.toPromptDefinition(tag));

    assertEquals("[%player_name%]", out.promptText());
  }

  @Test
  void unexpandedInlineTextIsStillLengthBounded() {
    var text = "x".repeat(PromptPresentationExpander.MAX_DISPLAY_LENGTH + 10);
    var tag = new PromptTag("<a:" + text + ">", "a", null, text);

    var out = (AnvilPrompt) expander.expandInline(player, InlineTagMapper.toPromptDefinition(tag));

    assertEquals(PromptPresentationExpander.MAX_DISPLAY_LENGTH, out.promptText().length());
  }

  @Test
  void inlineDialogExpandsEverySubTagDisplayTextAndTitle() {
    grantInlinePlaceholders();
    var titleRow = new PromptTag("<d:title:Header %a%>", "d", "title", "Header %a%");
    var bodyRow = new PromptTag("<d:body:Note %b%>", "d", "body", "Note %b%");
    var textRow = new PromptTag("<d:text:Enter %c%>", "d", "text", "Enter %c%");
    var numRow = new PromptTag("<d:num[0,24]:Value %d%>", "d", "num[0,24]", "Value %d%");
    var choiceRow = new PromptTag("<d:choice[x,y]:Pick %e%>", "d", "choice[x,y]", "Pick %e%");
    var block =
        new PromptTag(
            "<d:title:Header %a% && d:text:Enter %c%>",
            "d",
            null,
            "",
            true,
            "req",
            PromptTag.AnswerType.INTEGER,
            List.of(titleRow, bodyRow, textRow, numRow, choiceRow),
            false,
            new TitleConfig("Main %f%", "Sub %g%", 60));

    var out = expander.expandInlineDialog(player, block);

    assertNotSame(block, out);
    assertEquals("[Header %a%]", out.subTags().get(0).displayText());
    assertEquals("[Note %b%]", out.subTags().get(1).displayText());
    assertEquals("[Enter %c%]", out.subTags().get(2).displayText());
    assertEquals("[Value %d%]", out.subTags().get(3).displayText());
    assertEquals("[Pick %e%]", out.subTags().get(4).displayText());
    assertEquals("[Main %f%]", out.title().main());
    assertEquals("[Sub %g%]", out.title().sub());
    assertEquals(60, out.title().ticks());
    // Compound block displayText is empty and stays empty (never mangled by expansion).
    assertEquals("", out.displayText());
    // Parser / semantic components byte-for-byte unchanged.
    assertEquals("<d:title:Header %a% && d:text:Enter %c%>", out.rawTag());
    assertEquals("d", out.key());
    assertNull(out.filter());
    assertEquals(true, out.sanitize());
    assertEquals("req", out.validatorAlias());
    assertEquals(PromptTag.AnswerType.INTEGER, out.type());
    assertTrue(!out.preset());
    // Sub-tag parser components unchanged.
    assertEquals("title", out.subTags().get(0).filter());
    assertEquals("num[0,24]", out.subTags().get(3).filter());
    assertEquals("choice[x,y]", out.subTags().get(4).filter());
  }

  @Test
  void confirmationExpandsPresentationFieldsExactlyOnce() {
    var raw =
        new dev.cyr1en.promptpaper.preset.ConfirmationPrompt(
            "confirmation",
            "confirm_id",
            dev.cyr1en.promptcore.ConfirmationMode.GUI,
            "title %a%",
            "prompt %b%",
            "yes %c%",
            "no %d%",
            true,
            "sound.key",
            true,
            new TitleConfig("main %e%", "sub %f%", 50));

    var out = (dev.cyr1en.promptpaper.preset.ConfirmationPrompt) expand(raw);

    assertEquals("[title %a%]", out.title());
    assertEquals("[prompt %b%]", out.promptText());
    assertEquals("[yes %c%]", out.confirmText());
    assertEquals("[no %d%]", out.cancelText());
    assertEquals("[main %e%]", out.titleDisplay().main());
    assertEquals("[sub %f%]", out.titleDisplay().sub());
    // Semantic fields byte-for-byte unchanged.
    assertEquals("confirmation", out.type());
    assertEquals("confirm_id", out.id());
    assertEquals(dev.cyr1en.promptcore.ConfirmationMode.GUI, out.mode());
    assertTrue(out.valueMode());
    assertEquals("sound.key", out.sound());
    assertTrue(out.sanitize());
    assertEquals(50, out.titleDisplay().ticks());
  }

  @Test
  void itemExpandsPresentationFieldsExactlyOnce() {
    var raw =
        new dev.cyr1en.promptpaper.preset.ItemPrompt(
            "item",
            "item_id",
            "prompt %a%",
            dev.cyr1en.promptcore.ItemSource.CATALOG,
            dev.cyr1en.promptcore.ItemOutputFormat.MATERIAL,
            "weapons",
            "minecraft:ui.button.click",
            false,
            new TitleConfig("main %b%", "sub %c%", 35),
            120);

    var out = (dev.cyr1en.promptpaper.preset.ItemPrompt) expand(raw);

    assertEquals("[prompt %a%]", out.promptText());
    assertEquals("[main %b%]", out.titleDisplay().main());
    assertEquals("[sub %c%]", out.titleDisplay().sub());
    // Semantic fields byte-for-byte unchanged.
    assertEquals("item", out.type());
    assertEquals("item_id", out.id());
    assertEquals(dev.cyr1en.promptcore.ItemSource.CATALOG, out.source());
    assertEquals(dev.cyr1en.promptcore.ItemOutputFormat.MATERIAL, out.output());
    assertEquals("weapons", out.category());
    assertEquals("minecraft:ui.button.click", out.sound());
    assertFalse(out.sanitize());
    assertEquals(35, out.titleDisplay().ticks());
    assertEquals(120, out.timeout());
  }

  @Test
  void inlineDialogWithoutTitleConfigKeepsNullTitle() {
    grantInlinePlaceholders();
    var tag = new PromptTag("<d:text:Enter %a%>", "d", "text", "Enter %a%");
    var out = expander.expandInlineDialog(player, tag);
    assertEquals("[Enter %a%]", out.displayText());
    assertNull(out.title());
    assertEquals("<d:text:Enter %a%>", out.rawTag());
  }

  @Test
  void inlineDialogEmptyMainIsPreservedForFactoryFallback() {
    grantInlinePlaceholders();
    var tag =
        new PromptTag(
            "<d:text:Enter %a%>",
            "d",
            "text",
            "Enter %a%",
            true,
            null,
            PromptTag.AnswerType.NONE,
            List.of(),
            false,
            new TitleConfig("", "sub %b%", 30));
    var out = expander.expandInlineDialog(player, tag);
    assertEquals("[Enter %a%]", out.displayText());
    assertEquals("", out.title().main());
    assertEquals("[sub %b%]", out.title().sub());
    assertEquals(30, out.title().ticks());
  }

  // ------------------------------------------------------------------
  // Display length bounding & safe warning emission
  // ------------------------------------------------------------------

  @Test
  void exact1024LengthStringIsPreservedUnchangedAndUnflagged() {
    var flagged = new AtomicBoolean(false);
    var exactExpander =
        new PromptPresentationExpander(
            (p, text) -> "A".repeat(1024), (p, orig, max) -> flagged.set(true));

    var raw =
        new ChatPrompt(
            "chat", "chat_id", "prompt", new CancelBehavior(false, "", false, ""), false);
    var out = (ChatPrompt) exactExpander.expand(player, raw);

    assertEquals(1024, out.promptText().length());
    assertEquals("A".repeat(1024), out.promptText());
    assertFalse(flagged.get(), "Exact 1024 length string must not trigger truncation warning");
  }

  @Test
  void overlongStringIsTruncatedTo1024AndFlaggedWithPlayerIdentityAndLengths() {
    var flaggedPlayer = new AtomicReference<Player>();
    var flaggedOrigLen = new AtomicInteger();
    var flaggedMaxLen = new AtomicInteger();

    var longExpander =
        new PromptPresentationExpander(
            (p, text) -> "X".repeat(2048),
            (p, orig, max) -> {
              flaggedPlayer.set(p);
              flaggedOrigLen.set(orig);
              flaggedMaxLen.set(max);
            });

    var raw =
        new ChatPrompt(
            "chat", "chat_id", "prompt", new CancelBehavior(true, "cancel_raw", false, ""), true);
    var out = (ChatPrompt) longExpander.expand(player, raw);

    assertEquals(1024, out.promptText().length());
    assertEquals("X".repeat(1024), out.promptText());
    assertEquals(player, flaggedPlayer.get());
    assertEquals(2048, flaggedOrigLen.get());
    assertEquals(1024, flaggedMaxLen.get());

    // Semantic fields preserved
    assertEquals("chat", out.type());
    assertEquals("chat_id", out.id());
    assertTrue(out.sanitize());
    assertTrue(out.cancel().send());
  }

  @Test
  void safeWarningEmitsOnlyPlayerIdentityAndLengthsWithoutExpansionContent() {
    org.mockito.Mockito.when(player.getName()).thenReturn("Alice");
    var warnings = new java.util.ArrayList<String>();

    var pluginMock = mock(dev.cyr1en.promptpaper.CommandPrompter.class);
    var loggerMock = mock(dev.cyr1en.promptpaper.util.PluginLogger.class);
    org.mockito.Mockito.when(pluginMock.getPluginLogger()).thenReturn(loggerMock);

    String secretContent = "SUPER_SECRET_PAYLOAD_CONTENT_THAT_SHOULD_NOT_LEAK";
    String hugeExpansion = secretContent + "Z".repeat(1500);
    var testHooks =
        dev.cyr1en.promptpaper.hook.HookManager.forTesting(pluginMock)
            .with(
                dev.cyr1en.promptpaper.hook.capability.PlaceholderProvider.class,
                (p, text) -> "%secret%".equals(text) ? hugeExpansion : text);
    org.mockito.Mockito.when(pluginMock.hooks()).thenReturn(testHooks);

    org.mockito.Mockito.doAnswer(
            invocation -> {
              String format = invocation.getArgument(0);
              Object identity = invocation.getArgument(1);
              Object orig = invocation.getArgument(2);
              Object max = invocation.getArgument(3);
              warnings.add(String.format(format, identity, orig, max));
              return null;
            })
        .when(loggerMock)
        .warn(
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any());

    var prodExpander = PromptPresentationExpander.forPlugin(pluginMock);
    var raw =
        new ChatPrompt(
            "chat", "chat_id", "%secret%", new CancelBehavior(false, "", false, ""), false);
    var out = (ChatPrompt) prodExpander.expand(player, raw);

    assertEquals(1024, out.promptText().length());
    assertEquals(1, warnings.size());
    String warningMsg = warnings.get(0);
    assertTrue(warningMsg.contains("Alice"), "Warning must contain player identity");
    assertTrue(
        warningMsg.contains(String.valueOf(hugeExpansion.length())),
        "Warning must contain original length");
    assertTrue(warningMsg.contains("1024"), "Warning must contain max length");
    assertFalse(warningMsg.contains(secretContent), "Warning must NOT contain expansion content");
  }

  @Test
  void serverUiExpandsPromptTextAndButtonsButNeverIcons() {
    var raw =
        new ServerUiPrompt(
            "server_ui",
            "srv_id",
            "prompt %a%",
            new UIButton(true, 3, "cancel %b%", "BARRIER", "hover %c%", 5, "mypack:%keep%"),
            null,
            new UIButton(true, 4, "next %d%", "ARROW", "", 6),
            false,
            null,
            null,
            false);

    var out = (ServerUiPrompt) expand(raw);

    assertEquals("[prompt %a%]", out.promptText());
    assertEquals("[cancel %b%]", out.cancelButton().buttonText());
    assertEquals("[hover %c%]", out.cancelButton().buttonHoverText());
    assertEquals("BARRIER", out.cancelButton().buttonIcon());
    assertEquals("mypack:%keep%", out.cancelButton().itemModel());
    assertNull(out.previousButton());
    assertEquals("[next %d%]", out.nextButton().buttonText());
    assertFalse(out.sanitize());
  }
}

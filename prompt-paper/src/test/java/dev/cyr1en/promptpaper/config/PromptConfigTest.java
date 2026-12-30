package dev.cyr1en.promptpaper.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.config.YamlDocument;
import dev.cyr1en.promptpaper.config.sub.ServerUiConfig;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PromptConfigTest {

  private PromptConfig makeDefaultCfg() {
    return makeDefaultCfg(mock(YamlDocument.class));
  }

  private static PromptConfig.Sections sections(YamlDocument document) {
    return PromptConfig.Sections.read(document, new JsRuntime(), warning -> {});
  }

  private PromptConfig makeDefaultCfg(YamlDocument rawConfig) {
    return new PromptConfig(
        sections(rawConfig),
        "",
        "%s",
        0,
        "",
        "&8%server%",
        54,
        256,
        1,
        "Feather",
        0,
        "",
        3,
        "&7◀◀ Previous",
        "Feather",
        0,
        "",
        7,
        "Next ▶▶",
        "&8%page%/%pages%",
        "Barrier",
        0,
        "",
        5,
        "&7Cancel ✘",
        "Name_Tag",
        0,
        "",
        9,
        "&6Search ⌕",
        "Barrier",
        8,
        "&7Clear search",
        "&6&lPlayer Search",
        "PAPER",
        0,
        "",
        "&6Enter Player Name",
        "PAPER",
        false,
        0,
        "",
        false,
        "BARRIER",
        "&cCancel",
        false,
        0,
        "",
        false,
        "&cClick to Cancel",
        false,
        "&cNo players found!",
        "",
        "&6ᴀ %s",
        "&cᤣ %s",
        true,
        "",
        "",
        false,
        "Paper",
        0,
        "",
        false,
        0,
        "",
        false,
        "Paper",
        false,
        0,
        "",
        false,
        "Barrier",
        "&cCancel",
        false,
        0,
        "",
        false,
        "&cClick to Cancel",
        true,
        "&7[&c&l✘&7]",
        "&7Click here to cancel command completion",
        "LOWEST",
        "bottom",
        "OAK_SIGN",
        "Prompt",
        "<green>Confirm</green>",
        "Confirm this action",
        "<red>Cancel</red>",
        "Cancel this action",
        256,
        false,
        4,
        200,
        "",
        0.0f,
        100.0f,
        1.0f,
        5,
        true,
        "gui",
        "&8Confirm Action",
        "LIME_CONCRETE",
        "&aConfirm",
        11,
        "",
        "RED_CONCRETE",
        "&cCancel",
        15,
        "",
        "PAPER",
        "&eInformation",
        13,
        "",
        "",
        "&aConfirm",
        "&cCancel",
        "",
        "",
        "",
        "",
        "",
        "",
        "",
        "",
        "Compass",
        "&7%players% online",
        "&aYou are here",
        "&cOffline");
  }

  @Test
  void screenMappingsReturnsDefaultsWhenSectionMissing() {
    var rawConfig = mock(YamlDocument.class);
    when(rawConfig.getKeys("screen-mappings")).thenReturn(Set.of());

    var cfg = makeDefaultCfg(rawConfig);

    var mappings = cfg.getScreenMappings();
    assertFalse(mappings.isEmpty());
    assertEquals(ScreenType.CHAT, mappings.get(""));
    assertEquals(ScreenType.ANVIL, mappings.get("a"));
    assertEquals(ScreenType.SIGN, mappings.get("s"));
    assertEquals(ScreenType.DIALOG, mappings.get("d"));
    assertEquals(ScreenType.PLAYER, mappings.get("p"));
    assertEquals(ScreenType.CONFIRMATION, mappings.get("c"));
    assertEquals(ScreenType.CONFIRMATION, mappings.get("confirm"));
    assertEquals(ScreenType.ITEM, mappings.get("i"));
    assertEquals(ScreenType.ITEM, mappings.get("item"));
  }

  @Test
  void screenMappingsReadsFromSectionAndPreservesBuiltins() {
    var rawConfig = mock(YamlDocument.class);
    when(rawConfig.getKeys("screen-mappings")).thenReturn(Set.of("custom1", "custom2"));
    when(rawConfig.getString("screen-mappings.custom1")).thenReturn("ANVIL");
    when(rawConfig.getString("screen-mappings.custom2")).thenReturn("SIGN");

    var cfg = makeDefaultCfg(rawConfig);

    var mappings = cfg.getScreenMappings();
    assertEquals(ScreenType.ANVIL, mappings.get("custom1"));
    assertEquals(ScreenType.SIGN, mappings.get("custom2"));
    // Preserves built-ins under partial custom mappings
    assertEquals(ScreenType.CHAT, mappings.get(""));
    assertEquals(ScreenType.ANVIL, mappings.get("a"));
    assertEquals(ScreenType.ANVIL, mappings.get("anvil"));
    assertEquals(ScreenType.SIGN, mappings.get("s"));
    assertEquals(ScreenType.SIGN, mappings.get("sign"));
    assertEquals(ScreenType.DIALOG, mappings.get("d"));
    assertEquals(ScreenType.DIALOG, mappings.get("dialog"));
    assertEquals(ScreenType.PLAYER, mappings.get("p"));
    assertEquals(ScreenType.PLAYER, mappings.get("player"));
    assertEquals(ScreenType.CONFIRMATION, mappings.get("c"));
    assertEquals(ScreenType.CONFIRMATION, mappings.get("confirm"));
    assertEquals(ScreenType.CONFIRMATION, mappings.get("confirmation"));
    assertEquals(ScreenType.ITEM, mappings.get("i"));
    assertEquals(ScreenType.ITEM, mappings.get("item"));
  }

  @Test
  void screenMappingsRejectsReservedKeyOverride() {
    var rawConfig = mock(YamlDocument.class);
    when(rawConfig.getKeys("screen-mappings")).thenReturn(Set.of("CONFIRM"));
    when(rawConfig.getString("screen-mappings.CONFIRM")).thenReturn("CHAT");

    assertThrows(IllegalArgumentException.class, () -> makeDefaultCfg(rawConfig));
  }

  @Test
  @SuppressWarnings("deprecation")
  void dialogDefaultsAppliedWhenSectionMissing() {
    var cfg = makeDefaultCfg();
    assertEquals("Prompt", cfg.dialogTitle());
    assertEquals("<green>Confirm</green>", cfg.dialogConfirmLabel());
    assertEquals("<red>Cancel</red>", cfg.dialogCancelLabel());
  }

  @Test
  void dialogConfigBuildsNestedRecordsFromFields() {
    var cfg = makeDefaultCfg();
    var dialog = cfg.dialogConfig();

    assertEquals("Prompt", dialog.title());
    assertEquals("<green>Confirm</green>", dialog.confirm().label());
    assertEquals("Confirm this action", dialog.confirm().tooltip());
    assertEquals("<red>Cancel</red>", dialog.cancel().label());
    assertEquals("Cancel this action", dialog.cancel().tooltip());

    var text = dialog.text();
    assertEquals(256, text.maxLength());
    assertFalse(text.multiline());
    assertEquals(4, text.multilineMaxLines());

    assertTrue(
        dialog.choice().defaultOptions().isEmpty(),
        "Choice defaults start empty when not configured");

    var number = dialog.number();
    assertEquals(0.0f, number.min());
    assertEquals(100.0f, number.max());
    assertEquals(1.0f, number.step());
    assertNull(number.initial());
    assertEquals(50.0f, number.effectiveInitial());
    assertTrue(dialog.closeInventoryOnOpen());
  }

  @Test
  void dialogConfigCustomValuesPropagate() {
    var cfg =
        new PromptConfig(
            sections(mock(YamlDocument.class)),
            "",
            "%s",
            0,
            "",
            "&8%server%",
            54,
            256,
            1,
            "Feather",
            0,
            "",
            3,
            "&7◀◀ Previous",
            "Feather",
            0,
            "",
            7,
            "Next ▶▶",
            "&8%page%/%pages%",
            "Barrier",
            0,
            "",
            5,
            "&7Cancel ✘",
            "Name_Tag",
            0,
            "",
            9,
            "&6Search ⌕",
            "Barrier",
            8,
            "&7Clear search",
            "&6&lPlayer Search",
            "PAPER",
            0,
            "",
            "&6Enter Player Name",
            "PAPER",
            false,
            0,
            "",
            false,
            "BARRIER",
            "&cCancel",
            false,
            0,
            "",
            false,
            "&cClick to Cancel",
            false,
            "&cNo players found!",
            "",
            "&6ᴀ %s",
            "&cᤣ %s",
            true,
            "",
            "",
            false,
            "Paper",
            0,
            "",
            false,
            0,
            "",
            false,
            "Paper",
            false,
            0,
            "",
            false,
            "Barrier",
            "&cCancel",
            false,
            0,
            "",
            false,
            "&cClick to Cancel",
            true,
            "&7[&c&l✘&7]",
            "&7Click here to cancel command completion",
            "LOWEST",
            "bottom",
            "OAK_SIGN",
            "Custom Title",
            "<blue>Yes</blue>",
            "Please confirm",
            "<red>No</red>",
            "Dismiss",
            512,
            true,
            8,
            200,
            "a,b,c",
            -10.0f,
            10.0f,
            0.5f,
            7,
            false,
            "dialog",
            "&eAre you sure?",
            "EMERALD_BLOCK",
            "&aYes",
            10,
            "",
            "REDSTONE_BLOCK",
            "&cNo",
            16,
            "",
            "BOOK",
            "&6Details",
            12,
            "",
            "",
            "&aYes",
            "&cNo",
            "minecraft:entity.experience_orb.pickup",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "Compass",
            "&7%players% online",
            "&aYou are here",
            "&cOffline");

    var dialog = cfg.dialogConfig();
    assertEquals("Custom Title", dialog.title());
    assertEquals("<blue>Yes</blue>", dialog.confirm().label());
    assertEquals("Please confirm", dialog.confirm().tooltip());
    assertEquals("<red>No</red>", dialog.cancel().label());
    assertEquals("Dismiss", dialog.cancel().tooltip());

    assertEquals(512, dialog.text().maxLength());
    assertTrue(dialog.text().multiline());
    assertEquals(8, dialog.text().multilineMaxLines());

    assertEquals(List.of("a", "b", "c"), dialog.choice().defaultOptions());

    assertEquals(-10.0f, dialog.number().min());
    assertEquals(10.0f, dialog.number().max());
    assertEquals(0.5f, dialog.number().step());
    assertFalse(dialog.closeInventoryOnOpen());
  }

  @Test
  void confirmationConfigDefaultsAndCustomValues() {
    var defaultCfg = makeDefaultCfg();
    var confirmCfg = defaultCfg.confirmationConfig();
    assertEquals(dev.cyr1en.promptcore.ConfirmationMode.GUI, confirmCfg.defaultMode());
    assertEquals("&8Confirm Action", confirmCfg.guiTitle());
    assertEquals("LIME_CONCRETE", confirmCfg.confirmItem().material());
    assertEquals("&aConfirm", confirmCfg.confirmItem().name());
    assertEquals(11, confirmCfg.confirmItem().slot());
    assertEquals("RED_CONCRETE", confirmCfg.cancelItem().material());
    assertEquals("&cCancel", confirmCfg.cancelItem().name());
    assertEquals(15, confirmCfg.cancelItem().slot());
    assertEquals("PAPER", confirmCfg.infoItem().material());
    assertEquals("&eInformation", confirmCfg.infoItem().name());
    assertEquals(13, confirmCfg.infoItem().slot());
    assertEquals("&aConfirm", confirmCfg.defaultConfirmLabel());
    assertEquals("&cCancel", confirmCfg.defaultCancelLabel());
    assertEquals("", confirmCfg.sound());
    assertEquals(confirmCfg, defaultCfg.confirmationScreenConfig());

    var customCfg =
        new PromptConfig(
            sections(mock(YamlDocument.class)),
            "",
            "%s",
            0,
            "",
            "&8%server%",
            54,
            256,
            1,
            "Feather",
            0,
            "",
            3,
            "&7◀◀ Previous",
            "Feather",
            0,
            "",
            7,
            "Next ▶▶",
            "&8%page%/%pages%",
            "Barrier",
            0,
            "",
            5,
            "&7Cancel ✘",
            "Name_Tag",
            0,
            "",
            9,
            "&6Search ⌕",
            "Barrier",
            8,
            "&7Clear search",
            "&6&lPlayer Search",
            "PAPER",
            0,
            "",
            "&6Enter Player Name",
            "PAPER",
            false,
            0,
            "",
            false,
            "BARRIER",
            "&cCancel",
            false,
            0,
            "",
            false,
            "&cClick to Cancel",
            false,
            "&cNo players found!",
            "",
            "&6ᴀ %s",
            "&cᤣ %s",
            true,
            "",
            "",
            false,
            "Paper",
            0,
            "",
            false,
            0,
            "",
            false,
            "Paper",
            false,
            0,
            "",
            false,
            "Barrier",
            "&cCancel",
            false,
            0,
            "",
            false,
            "&cClick to Cancel",
            true,
            "&7[&c&l✘&7]",
            "&7Click here to cancel command completion",
            "LOWEST",
            "bottom",
            "OAK_SIGN",
            "Prompt",
            "<green>Confirm</green>",
            "Confirm this action",
            "<red>Cancel</red>",
            "Cancel this action",
            256,
            false,
            4,
            200,
            "",
            0.0f,
            100.0f,
            1.0f,
            5,
            true,
            "dialog",
            "&eAre you sure?",
            "EMERALD_BLOCK",
            "&aYes",
            10,
            "mypack:ui/confirm",
            "REDSTONE_BLOCK",
            "&cNo",
            16,
            "mypack:ui/cancel",
            "BOOK",
            "&6Details",
            12,
            "mypack:ui/info",
            "mypack:ui/filler",
            "&aYes",
            "&cNo",
            "minecraft:entity.experience_orb.pickup",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "Compass",
            "&7%players% online",
            "&aYou are here",
            "&cOffline");

    var customConfirm = customCfg.confirmationConfig();
    assertEquals(dev.cyr1en.promptcore.ConfirmationMode.DIALOG, customConfirm.defaultMode());
    assertEquals("&eAre you sure?", customConfirm.guiTitle());
    assertEquals("EMERALD_BLOCK", customConfirm.confirmItem().material());
    assertEquals(10, customConfirm.confirmItem().slot());
    assertEquals("mypack:ui/confirm", customConfirm.confirmItem().itemModel());
    assertEquals("REDSTONE_BLOCK", customConfirm.cancelItem().material());
    assertEquals(16, customConfirm.cancelItem().slot());
    assertEquals("mypack:ui/cancel", customConfirm.cancelItem().itemModel());
    assertEquals("BOOK", customConfirm.infoItem().material());
    assertEquals(12, customConfirm.infoItem().slot());
    assertEquals("mypack:ui/info", customConfirm.infoItem().itemModel());
    assertEquals("mypack:ui/filler", customConfirm.fillerItemModel());
    assertEquals("&aYes", customConfirm.defaultConfirmLabel());
    assertEquals("&cNo", customConfirm.defaultCancelLabel());
    assertEquals("minecraft:entity.experience_orb.pickup", customConfirm.sound());
  }

  @Test
  void filterFormatDefaultsToPercentS() {
    var rawConfig = mock(YamlDocument.class);
    when(rawConfig.getKeys("PlayerUI.Filter-Format")).thenReturn(Set.of());

    var cfg = makeDefaultCfg(rawConfig);

    assertEquals("%s", cfg.getFilterFormat("World"));
  }

  @Test
  void commandPrompterConfigAcceptsTheWholeTimeoutRange() {
    var sections = CommandPrompterConfig.Sections.read(mock(YamlDocument.class));

    // 0 (disabled), 1, and 3600 are valid
    var cfg0 =
        new CommandPrompterConfig(
            sections, "[P] ", 0, "cancel", 256, true, false, true, true, true, "<.*?>", "<", ">",
            "{", "}", ":", "\\", true, List.of(), List.of(), true, 0, "en_US", false, true, 10);
    assertEquals(0, cfg0.promptTimeout());

    var cfg1 =
        new CommandPrompterConfig(
            sections, "[P] ", 1, "cancel", 256, true, false, true, true, true, "<.*?>", "<", ">",
            "{", "}", ":", "\\", true, List.of(), List.of(), true, 0, "en_US", false, true, 10);
    assertEquals(1, cfg1.promptTimeout());

    var cfg3600 =
        new CommandPrompterConfig(
            sections, "[P] ", 3600, "cancel", 256, true, false, true, true, true, "<.*?>", "<", ">",
            "{", "}", ":", "\\", true, List.of(), List.of(), true, 0, "en_US", false, true, 10);
    assertEquals(3600, cfg3600.promptTimeout());

    // A file cannot reach the constructor with -1 or 3601: the loader clamps the value and warns
    // (PaperConfigLoaderTest.outOfRangeIntegersAreClampedAndWarnedOnEveryLoadWithoutRewritingTheFile).
  }

  @Test
  void itemModelConfigNodesDefaultEmptyAndLoadFromYaml(
      @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
    var loader = new dev.cyr1en.promptcore.config.RecordConfigLoader(dir.toFile());
    var defaults = loader.getConfig(PromptConfig.class, PromptConfigTest::sections);
    assertEquals("", defaults.playerUi().customTitle());
    assertEquals("", defaults.playerUi().skullItemModel());
    assertEquals("", defaults.playerUi().previous().itemModel());
    assertEquals("", defaults.playerUi().next().itemModel());
    assertEquals("", defaults.playerUi().cancel().itemModel());
    assertEquals("", defaults.playerUi().search().itemModel());
    assertEquals("", defaults.playerUi().searchAnvil().itemModel());
    assertEquals("PAPER", defaults.playerUi().searchResult().material());
    assertFalse(defaults.playerUi().searchResult().hideTooltips());
    assertEquals(0, defaults.playerUi().searchResult().customModelData());
    assertEquals("", defaults.playerUi().searchResult().itemModel());
    assertFalse(defaults.playerUi().searchResult().enchanted());
    assertEquals("BARRIER", defaults.playerUi().searchCancel().material());
    assertEquals("&cCancel", defaults.playerUi().searchCancel().text());
    assertFalse(defaults.playerUi().searchCancel().hideTooltips());
    assertEquals(0, defaults.playerUi().searchCancel().customModelData());
    assertEquals("", defaults.playerUi().searchCancel().itemModel());
    assertFalse(defaults.playerUi().searchCancel().enchanted());
    assertEquals("&cClick to Cancel", defaults.playerUi().searchCancel().hoverText());
    assertEquals("", defaults.playerUi().emptyItemModel());
    assertEquals("", defaults.anvilGui().itemItemModel());
    assertEquals("", defaults.anvilGui().resultItemItemModel());
    assertEquals("", defaults.anvilGui().cancelItemItemModel());
    assertEquals("", defaults.confirmationConfig().confirmItem().itemModel());
    assertEquals("", defaults.confirmationConfig().cancelItem().itemModel());
    assertEquals("", defaults.confirmationConfig().infoItem().itemModel());
    assertEquals("", defaults.confirmationConfig().fillerItemModel());
    assertEquals("", defaults.itemUi().cancelItemModel());
    assertEquals("", defaults.itemUi().previousItemModel());
    assertEquals("", defaults.itemUi().nextItemModel());
    assertEquals("", defaults.itemUi().infoItemModel());
    assertEquals("", defaults.itemUi().pageInfoItemModel());
    assertEquals("", defaults.itemUi().fillerItemModel());
    assertEquals("", defaults.itemUi().emptyItemModel());

    java.nio.file.Files.writeString(
        dir.resolve("prompt-config.yml"),
        """
        PlayerUI:
          Custom-Title: '&6Pick (%player_name%)'
          Skull-Item-Model: mypack:pui/head
          Empty-Item-Model: mypack:pui/empty
          Previous:
            Item-Model: mypack:pui/prev
          Next:
            Item-Model: mypack:pui/next
          Cancel:
            Item-Model: mypack:pui/cancel
          Search:
            Item-Model: mypack:pui/search
            AnvilItem:
              ItemModel: mypack:pui/search_anvil
            ResultItem:
              Material: EMERALD
              HideTooltips: true
              CustomModelData: 101
              ItemModel: mypack:pui/search_result
              Enchanted: true
            CancelItem:
              Material: RED_DYE
              Text: '&cBack'
              HideTooltips: true
              CustomModelData: 202
              ItemModel: mypack:pui/search_cancel
              Enchanted: true
              HoverText: '&7Return to list'
        AnvilGUI:
          Item:
            Item-Model: mypack:anvil/input
          ResultItem:
            Item-Model: mypack:anvil/result
          CancelItem:
            Item-Model: mypack:anvil/cancel
        ConfirmationUI:
          GUI:
            Confirm-Item:
              Item-Model: mypack:confirm/yes
            Cancel-Item:
              Item-Model: mypack:confirm/no
            Info-Item:
              Item-Model: mypack:confirm/info
            Filler-Item:
              Item-Model: mypack:confirm/filler
        ItemUI:
          Cancel:
            Item-Model: mypack:item/cancel
          Previous:
            Item-Model: mypack:item/prev
          Next:
            Item-Model: mypack:item/next
          Info:
            Item-Model: mypack:item/info
          Page-Info:
            Item-Model: mypack:item/page_info
          Filler:
            Item-Model: mypack:item/filler
          Empty:
            Item-Model: mypack:item/empty
        """);

    var custom = loader.getConfig(PromptConfig.class, PromptConfigTest::sections);
    assertEquals("&6Pick (%player_name%)", custom.playerUi().customTitle());
    assertEquals("mypack:pui/head", custom.playerUi().skullItemModel());
    assertEquals("mypack:pui/prev", custom.playerUi().previous().itemModel());
    assertEquals("mypack:pui/next", custom.playerUi().next().itemModel());
    assertEquals("mypack:pui/cancel", custom.playerUi().cancel().itemModel());
    assertEquals("mypack:pui/search", custom.playerUi().search().itemModel());
    assertEquals("mypack:pui/search_anvil", custom.playerUi().searchAnvil().itemModel());
    assertEquals("EMERALD", custom.playerUi().searchResult().material());
    assertTrue(custom.playerUi().searchResult().hideTooltips());
    assertEquals(101, custom.playerUi().searchResult().customModelData());
    assertEquals("mypack:pui/search_result", custom.playerUi().searchResult().itemModel());
    assertTrue(custom.playerUi().searchResult().enchanted());
    assertEquals("RED_DYE", custom.playerUi().searchCancel().material());
    assertEquals("&cBack", custom.playerUi().searchCancel().text());
    assertTrue(custom.playerUi().searchCancel().hideTooltips());
    assertEquals(202, custom.playerUi().searchCancel().customModelData());
    assertEquals("mypack:pui/search_cancel", custom.playerUi().searchCancel().itemModel());
    assertTrue(custom.playerUi().searchCancel().enchanted());
    assertEquals("&7Return to list", custom.playerUi().searchCancel().hoverText());
    assertEquals("mypack:pui/empty", custom.playerUi().emptyItemModel());
    assertEquals("mypack:anvil/input", custom.anvilGui().itemItemModel());
    assertEquals("mypack:anvil/result", custom.anvilGui().resultItemItemModel());
    assertEquals("mypack:anvil/cancel", custom.anvilGui().cancelItemItemModel());
    assertEquals("mypack:confirm/yes", custom.confirmationConfig().confirmItem().itemModel());
    assertEquals("mypack:confirm/no", custom.confirmationConfig().cancelItem().itemModel());
    assertEquals("mypack:confirm/info", custom.confirmationConfig().infoItem().itemModel());
    assertEquals("mypack:confirm/filler", custom.confirmationConfig().fillerItemModel());
    assertEquals("mypack:item/cancel", custom.itemUi().cancelItemModel());
    assertEquals("mypack:item/prev", custom.itemUi().previousItemModel());
    assertEquals("mypack:item/next", custom.itemUi().nextItemModel());
    assertEquals("mypack:item/info", custom.itemUi().infoItemModel());
    assertEquals("mypack:item/page_info", custom.itemUi().pageInfoItemModel());
    assertEquals("mypack:item/filler", custom.itemUi().fillerItemModel());
    assertEquals("mypack:item/empty", custom.itemUi().emptyItemModel());
  }

  @Test
  void theServerPickerHasItsKeyAndCanGetOthers() {
    var rawConfig = mock(YamlDocument.class);
    when(rawConfig.getKeys("screen-mappings")).thenReturn(Set.of("hop"));
    when(rawConfig.getString("screen-mappings.hop")).thenReturn("Server");

    var mappings = makeDefaultCfg(rawConfig).getScreenMappings();
    assertEquals(ScreenType.SERVER, mappings.get("srv"));
    assertEquals(ScreenType.SERVER, mappings.get("hop"));
    assertFalse(mappings.containsKey("server"));
  }

  @Test
  void theServerPickerSettingsHaveDefaultsAndLoadFromYaml(
      @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
    var loader = new dev.cyr1en.promptcore.config.RecordConfigLoader(dir.toFile());
    assertEquals(
        new ServerUiConfig("Compass", "&7%players% online", "&aYou are here", "&cOffline"),
        loader.getConfig(PromptConfig.class, PromptConfigTest::sections).serverUi());

    java.nio.file.Files.writeString(
        dir.resolve("prompt-config.yml"),
        """
        ServerUI:
          Default-Icon: Clock
          Players-Line: ''
          Here-Line: Here
          Offline-Line: Down
        """);
    assertEquals(
        new ServerUiConfig("Clock", "", "Here", "Down"),
        loader.getConfig(PromptConfig.class, PromptConfigTest::sections).serverUi());
  }
}

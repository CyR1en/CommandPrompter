package dev.cyr1en.promptpaper.config;

import dev.cyr1en.promptcore.BuiltInPromptType;
import dev.cyr1en.promptcore.ConfirmationMode;
import dev.cyr1en.promptcore.config.RecordConfigLoader;
import dev.cyr1en.promptcore.config.YamlDocument;
import dev.cyr1en.promptcore.config.annotations.field.ConfigNode;
import dev.cyr1en.promptcore.config.annotations.field.IntegerConstraint;
import dev.cyr1en.promptcore.config.annotations.field.NodeComment;
import dev.cyr1en.promptcore.config.annotations.field.NodeDefault;
import dev.cyr1en.promptcore.config.annotations.field.NodeName;
import dev.cyr1en.promptcore.config.annotations.type.ConfigHeader;
import dev.cyr1en.promptcore.config.annotations.type.ConfigPath;
import dev.cyr1en.promptcore.config.annotations.type.Configuration;
import dev.cyr1en.promptcore.config.annotations.type.SectionComment;
import dev.cyr1en.promptcore.config.annotations.type.SectionComments;
import dev.cyr1en.promptpaper.config.sub.AnvilGuiConfig;
import dev.cyr1en.promptpaper.config.sub.ConfirmationScreenConfig;
import dev.cyr1en.promptpaper.config.sub.ControlItem;
import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import dev.cyr1en.promptpaper.config.sub.ItemUiConfig;
import dev.cyr1en.promptpaper.config.sub.PlayerUiConfig;
import dev.cyr1en.promptpaper.config.sub.SearchAnvilItem;
import dev.cyr1en.promptpaper.config.sub.ServerUiConfig;
import dev.cyr1en.promptpaper.config.sub.SignUiConfig;
import dev.cyr1en.promptpaper.config.sub.TextPromptConfig;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import dev.cyr1en.promptpaper.validation.ValidatorSet;
import dev.cyr1en.promptui.ItemModelUtil;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.bukkit.Material;

/**
 * Prompt syntax, screen mappings, and UI defaults loaded from {@code prompt-config.yml}.
 *
 * <p>This record holds every configurable aspect of the prompt system: Player UI layout, Anvil GUI
 * items, text-prompt cancel behaviour, sign UI material, dialog UI defaults, and input-validation
 * aliases. Grouped sub-records ({@link PlayerUiConfig}, {@link AnvilGuiConfig}, etc.) are produced
 * by accessor methods for ergonomic consumption.
 *
 * <p>The {@code screen-mappings} section maps command prefixes to {@link ScreenType} values.
 */
@Configuration
@ConfigPath("prompt-config.yml")
@ConfigHeader({"Prompts", "Configuration"})
@SectionComments({
  @SectionComment(
      path = "PlayerUI",
      comments = {"PlayerUI formatting"}),
  @SectionComment(
      path = "AnvilGUI",
      comments = {"AnvilUI formatting"}),
  @SectionComment(
      path = "AnvilGUI.Item",
      comments = {"The Left item to place on the Anvil GUI"}),
  @SectionComment(
      path = "AnvilGUI.ResultItem",
      comments = {"The Result item to place on the Anvil GUI"}),
  @SectionComment(
      path = "AnvilGUI.CancelItem",
      comments = {"The Cancel item to place on the Anvil GUI"}),
  @SectionComment(
      path = "TextPrompt",
      comments = {
        "Text Prompt Config",
        "Chat prompts are not meant for secrets such as passwords."
      }),
  @SectionComment(
      path = "SignUI",
      comments = {"Sign UI Settings"}),
  @SectionComment(
      path = "Input-Validation",
      comments = {
        "Input Validation",
        "",
        "A validator can also use JS-Expression, a JavaScript expression that must return true.",
        "The first server start with one downloads the JavaScript engine from Maven Central.",
        "The engine is loaded when the server starts with one in this file. On a server that",
        "started without one, a reload refuses a new one until a restart.",
        "Without the engine, JS validators reject every answer. Everything else works.",
        "",
        "Online-Player: true accepts only the name of a player who is online. In a command that",
        "belongs to the proxy, that is anyone on the network, otherwise anyone on this server.",
        "Online-Player: network accepts anyone on the network in every command."
      }),
  @SectionComment(
      path = "Input-Validation.Integer-Sample.Alias",
      comments = {"The alias of the input validation"}),
  @SectionComment(
      path = "Input-Validation.Integer-Sample.Regex",
      comments = {"Regex to use for the input validation"}),
  @SectionComment(
      path = "Input-Validation.Alpha-Sample.Alias",
      comments = {"The alias of the input validation"}),
  @SectionComment(
      path = "Input-Validation.Alpha-Sample.Regex",
      comments = {"Regex to use for the input validation"}),
  @SectionComment(
      path = "DialogUI",
      comments = {
        "Dialog UI Settings",
        "",
        "Used by the <d:...> prompt tag.",
        "No filter / unknown filter -> text field (single-line or multi-line).",
        "Available kinds",
        "  <d:num[a,b]:Display>, <d:num[a,b,s]:Display>, <d:num[a,b,s,i]:Display>",
        "  <d:choice[opt1,opt2,...]:Display> - single-select dropdown",
        "  <d:server:Display> - dropdown of the servers behind the proxy",
        "Compound form split sub-tags with ' && ' inside a single <d:...> block",
        "  <d:choice[set,add]:Sub && d:num[0,24]:Value>",
        "  renders ONE dialog with TWO input rows; block-level flags (-ds, -iv:alias, ...)",
        "  apply to the whole block. Add -field-iv:alias on a row for an additional check."
      }),
  @SectionComment(
      path = "DialogUI.Confirm-Button",
      comments = {"submit / dismiss button label+tooltip."}),
  @SectionComment(
      path = "DialogUI.Cancel-Button",
      comments = {"submit / dismiss button label+tooltip."}),
  @SectionComment(
      path = "ConfirmationUI",
      comments = {"Confirmation UI Settings"}),
  @SectionComment(
      path = "ItemUI",
      comments = {"Item Selector UI Settings"}),
  @SectionComment(
      path = "ServerUI",
      comments = {
        "Server picker <srv:...>, which needs CommandPrompter on the proxy.",
        "Its size and its buttons come from PlayerUI. An empty line is not shown."
      })
})
public record PromptConfig(
    Sections sections,

    // ============================== Player UI ==============================
    @ConfigNode
        @NodeName("PlayerUI.Custom-Title")
        @NodeDefault("")
        @NodeComment({
          "If not empty, overrides the inline PlayerUI inventory title (supports PlaceholderAPI)."
        })
        String playerUICustomTitle,
    @ConfigNode
        @NodeName("PlayerUI.Skull-Name-Format")
        @NodeDefault("&6%s")
        @NodeComment({"The display name format for the player heads"})
        String skullNameFormat,
    @ConfigNode @NodeName("PlayerUI.Skull-Custom-Model-Data") @NodeDefault("0")
        int skullCustomModelData,
    @ConfigNode
        @NodeName("PlayerUI.Skull-Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:ui/head); leave empty to disable (do not use '0').",
          "Overrides player skin rendering unless the custom model delegates to minecraft:head."
        })
        String skullItemModel,
    @ConfigNode
        @NodeName("PlayerUI.Server-Line")
        @NodeDefault("&8%server%")
        @NodeComment({
          "The line under a head in a list with players of other servers; leave empty to hide it"
        })
        String serverLine,
    @ConfigNode
        @NodeName("PlayerUI.Size")
        @NodeDefault("54")
        @NodeComment({"the size of the UI (multiple of 9, between 18-54)"})
        int playerUISize,
    @ConfigNode
        @NodeName("PlayerUI.Cache-Size")
        @NodeDefault("256")
        @NodeComment({"Size for the head cache"})
        int cacheSize,
    @ConfigNode
        @NodeName("PlayerUI.Cache-Delay")
        @NodeDefault("1")
        @IntegerConstraint(min = 0, max = 2400)
        @NodeComment({"Delay in ticks after the player joins before their head gets cached"})
        int cacheDelay,
    @ConfigNode @NodeName("PlayerUI.Previous.Item") @NodeDefault("Feather") String previousItem,
    @ConfigNode @NodeName("PlayerUI.Previous.Custom-Model-Data") @NodeDefault("0")
        int previousCustomModelData,
    @ConfigNode
        @NodeName("PlayerUI.Previous.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:ui/prev); leave empty to disable (do not use '0')."
        })
        String previousItemModel,
    @ConfigNode @NodeName("PlayerUI.Previous.Column") @NodeDefault("3") int previousColumn,
    @ConfigNode @NodeName("PlayerUI.Previous.Text") @NodeDefault("&7◀◀ Previous")
        String previousText,
    @ConfigNode @NodeName("PlayerUI.Next.Item") @NodeDefault("Feather") String nextItem,
    @ConfigNode @NodeName("PlayerUI.Next.Custom-Model-Data") @NodeDefault("0")
        int nextCustomModelData,
    @ConfigNode
        @NodeName("PlayerUI.Next.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:ui/next); leave empty to disable (do not use '0')."
        })
        String nextItemModel,
    @ConfigNode @NodeName("PlayerUI.Next.Column") @NodeDefault("7") int nextColumn,
    @ConfigNode @NodeName("PlayerUI.Next.Text") @NodeDefault("Next ▶▶") String nextText,
    @ConfigNode
        @NodeName("PlayerUI.Page-Line")
        @NodeDefault("&8%page%/%pages%")
        @NodeComment({"The line under Previous and Next; leave empty to hide it"})
        String pageLine,
    @ConfigNode @NodeName("PlayerUI.Cancel.Item") @NodeDefault("Barrier") String cancelItem,
    @ConfigNode @NodeName("PlayerUI.Cancel.Custom-Model-Data") @NodeDefault("0")
        int cancelCustomModelData,
    @ConfigNode
        @NodeName("PlayerUI.Cancel.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:ui/cancel); leave empty to disable (do not use"
              + " '0')."
        })
        String cancelItemModel,
    @ConfigNode @NodeName("PlayerUI.Cancel.Column") @NodeDefault("5") int cancelColumn,
    @ConfigNode @NodeName("PlayerUI.Cancel.Text") @NodeDefault("&7Cancel ✘") String cancelText,
    @ConfigNode @NodeName("PlayerUI.Search.Item") @NodeDefault("Name_Tag") String searchItem,
    @ConfigNode @NodeName("PlayerUI.Search.Custom-Model-Data") @NodeDefault("0")
        int searchCustomModelData,
    @ConfigNode
        @NodeName("PlayerUI.Search.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:ui/search); leave empty to disable (do not use"
              + " '0')."
        })
        String searchItemModel,
    @ConfigNode @NodeName("PlayerUI.Search.Column") @NodeDefault("9") int searchColumn,
    @ConfigNode @NodeName("PlayerUI.Search.Text") @NodeDefault("&6Search ⌕") String searchText,
    @ConfigNode
        @NodeName("PlayerUI.Search.Clear.Item")
        @NodeDefault("Barrier")
        @NodeComment({
          "The button that ends a search. It is there only while searching, and moves aside",
          "if another button has its column."
        })
        String searchClearItem,
    @ConfigNode @NodeName("PlayerUI.Search.Clear.Column") @NodeDefault("8") int searchClearColumn,
    @ConfigNode @NodeName("PlayerUI.Search.Clear.Text") @NodeDefault("&7Clear search")
        String searchClearText,
    @ConfigNode @NodeName("PlayerUI.Search.AnvilItem.Title") @NodeDefault("&6&lPlayer Search")
        String searchAnvilItemTitle,
    @ConfigNode @NodeName("PlayerUI.Search.AnvilItem.Material") @NodeDefault("PAPER")
        String searchAnvilItem,
    @ConfigNode @NodeName("PlayerUI.Search.AnvilItem.CustomModelData") @NodeDefault("0")
        int searchAnvilItemCustomModelData,
    @ConfigNode
        @NodeName("PlayerUI.Search.AnvilItem.ItemModel")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:ui/search_input); leave empty to disable (do not"
              + " use '0').",
        })
        String searchAnvilItemModel,
    @ConfigNode @NodeName("PlayerUI.Search.AnvilItem.Text") @NodeDefault("&6Enter Player Name")
        String searchAnvilItemText,
    @ConfigNode @NodeName("PlayerUI.Search.ResultItem.Material") @NodeDefault("PAPER")
        String searchResultItem,
    @ConfigNode
        @NodeName("PlayerUI.Search.ResultItem.HideTooltips")
        @NodeDefault("false")
        @NodeComment({"Hide tooltips of item (1.21.2 OR ABOVE)"})
        boolean searchResultItemHideTooltips,
    @ConfigNode @NodeName("PlayerUI.Search.ResultItem.CustomModelData") @NodeDefault("0")
        int searchResultItemCustomModelData,
    @ConfigNode
        @NodeName("PlayerUI.Search.ResultItem.ItemModel")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:ui/search_result); leave empty to disable (do not"
              + " use '0').",
        })
        String searchResultItemModel,
    @ConfigNode
        @NodeName("PlayerUI.Search.ResultItem.Enchanted")
        @NodeDefault("false")
        @NodeComment({"Do you want the item enchanted?"})
        boolean searchResultItemEnchanted,
    @ConfigNode @NodeName("PlayerUI.Search.CancelItem.Material") @NodeDefault("BARRIER")
        String searchCancelItem,
    @ConfigNode @NodeName("PlayerUI.Search.CancelItem.Text") @NodeDefault("&cCancel")
        String searchCancelItemText,
    @ConfigNode
        @NodeName("PlayerUI.Search.CancelItem.HideTooltips")
        @NodeDefault("false")
        @NodeComment({"Hide tooltips of item (1.21.2 OR ABOVE)"})
        boolean searchCancelItemHideTooltips,
    @ConfigNode @NodeName("PlayerUI.Search.CancelItem.CustomModelData") @NodeDefault("0")
        int searchCancelItemCustomModelData,
    @ConfigNode
        @NodeName("PlayerUI.Search.CancelItem.ItemModel")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:ui/search_cancel); leave empty to disable (do not"
              + " use '0').",
        })
        String searchCancelItemModel,
    @ConfigNode
        @NodeName("PlayerUI.Search.CancelItem.Enchanted")
        @NodeDefault("false")
        @NodeComment({"Do you want the item enchanted?"})
        boolean searchCancelItemEnchanted,
    @ConfigNode @NodeName("PlayerUI.Search.CancelItem.HoverText") @NodeDefault("&cClick to Cancel")
        String searchCancelItemHoverText,
    @ConfigNode
        @NodeName("PlayerUI.Sorted")
        @NodeDefault("false")
        @NodeComment({"Should the player heads be sorted?"})
        boolean sorted,
    @ConfigNode
        @NodeName("PlayerUI.Empty-Message")
        @NodeDefault("&cNo players found!")
        @NodeComment({"Message to be displayed when the head cache is empty"})
        String emptyMessage,
    @ConfigNode
        @NodeName("PlayerUI.Empty-Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key for the empty-state item; leave empty to disable (do not use"
              + " '0')."
        })
        String emptyItemModel,
    @ConfigNode @NodeName("PlayerUI.Filter-Format.World") @NodeDefault("&6\uD804\uDC4D %s")
        String worldFilterFormat,
    @ConfigNode @NodeName("PlayerUI.Filter-Format.Radial") @NodeDefault("&cᯤ %s")
        String radialFilterFormat,

    // ============================== Anvil UI ==============================
    @ConfigNode
        @NodeName("AnvilGUI.Enable-Title")
        @NodeDefault("true")
        @NodeComment({"Show the first line of the prompt (if with {br}) as title of Anvil GUI"})
        boolean enableTitle,
    @ConfigNode
        @NodeName("AnvilGUI.Custom-Title")
        @NodeDefault("")
        @NodeComment({"If title is enabled, and if custom title is not empty, use this instead"})
        String customTitle,
    @ConfigNode
        @NodeName("AnvilGUI.Prompt-Message")
        @NodeDefault("")
        @NodeComment({
          "Initial rename text and input item name; empty uses the inline prompt text.",
          "Legacy YAML alias: exactly BLANK also means empty (case-sensitive).",
          "Other strings are unchanged; JSON preset prompt_text uses literal text."
        })
        String promptMessage,
    @ConfigNode
        @NodeName("AnvilGUI.Enable-Cancel-Item")
        @NodeDefault("false")
        @NodeComment({"Show a cancel item on the right slot input slot."})
        boolean enableCancelItem,
    @ConfigNode @NodeName("AnvilGUI.Item.Material") @NodeDefault("Paper") String anvilItem,
    @ConfigNode
        @NodeName("AnvilGUI.Item.Damage")
        @NodeDefault("0")
        @IntegerConstraint(min = 0, max = Integer.MAX_VALUE)
        @NodeComment({
          "Durability damage; use 1 with IRON_SWORD and an IRON_INGOT cancel item for Bedrock"
        })
        int itemDamage,
    @ConfigNode @NodeName("AnvilGUI.Item.HoverText") @NodeDefault("") String itemHoverText,
    @ConfigNode
        @NodeName("AnvilGUI.Item.HideTooltips")
        @NodeDefault("false")
        @NodeComment({"Hide tooltips of item (1.21.2 OR ABOVE)"})
        boolean itemHideTooltips,
    @ConfigNode @NodeName("AnvilGUI.Item.Custom-Model-Data") @NodeDefault("0")
        int itemCustomModelData,
    @ConfigNode
        @NodeName("AnvilGUI.Item.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:anvil/input); leave empty to disable (do not use"
              + " '0').",
        })
        String itemItemModel,
    @ConfigNode
        @NodeName("AnvilGUI.Item.Enchanted")
        @NodeDefault("false")
        @NodeComment({"Do you want the item enchanted?"})
        boolean itemAnvilEnchanted,
    @ConfigNode @NodeName("AnvilGUI.ResultItem.Material") @NodeDefault("Paper")
        String anvilResultItem,
    @ConfigNode
        @NodeName("AnvilGUI.ResultItem.HideTooltips")
        @NodeDefault("false")
        @NodeComment({"Hide tooltips of item (1.21.2 OR ABOVE)"})
        boolean resultItemHideTooltips,
    @ConfigNode @NodeName("AnvilGUI.ResultItem.Custom-Model-Data") @NodeDefault("0")
        int resultItemCustomModelData,
    @ConfigNode
        @NodeName("AnvilGUI.ResultItem.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:anvil/result); leave empty to disable (do not use"
              + " '0').",
        })
        String resultItemItemModel,
    @ConfigNode
        @NodeName("AnvilGUI.ResultItem.Enchanted")
        @NodeDefault("false")
        @NodeComment({"Do you want the item enchanted?"})
        boolean resultItemAnvilEnchanted,
    @ConfigNode @NodeName("AnvilGUI.CancelItem.Material") @NodeDefault("Barrier")
        String anvilCancelItem,
    @ConfigNode @NodeName("AnvilGUI.CancelItem.Text") @NodeDefault("&cCancel")
        String cancelItemName,
    @ConfigNode
        @NodeName("AnvilGUI.CancelItem.HideTooltips")
        @NodeDefault("false")
        @NodeComment({"Hide tooltips of item (1.21.2 OR ABOVE)"})
        boolean cancelItemHideTooltips,
    @ConfigNode @NodeName("AnvilGUI.CancelItem.Custom-Model-Data") @NodeDefault("0")
        int cancelItemCustomModelData,
    @ConfigNode
        @NodeName("AnvilGUI.CancelItem.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:anvil/cancel); leave empty to disable (do not use"
              + " '0').",
        })
        String cancelItemItemModel,
    @ConfigNode
        @NodeName("AnvilGUI.CancelItem.Enchanted")
        @NodeDefault("false")
        @NodeComment({"Do you want the item enchanted?"})
        boolean cancelItemAnvilEnchanted,
    @ConfigNode @NodeName("AnvilGUI.CancelItem.HoverText") @NodeDefault("&cClick to Cancel")
        String cancelItemHoverText,

    // ============================== Text Prompt ==============================
    @ConfigNode
        @NodeName("TextPrompt.Clickable-Cancel")
        @NodeDefault("true")
        @NodeComment({"Enable clickable cancel"})
        boolean sendCancelText,
    @ConfigNode
        @NodeName("TextPrompt.Cancel-Message")
        @NodeDefault("&7[&c&l✘&7]")
        @NodeComment({"Clickable text message"})
        String textCancelMessage,
    @ConfigNode
        @NodeName("TextPrompt.Cancel-Hover-Message")
        @NodeDefault("&7Click here to cancel command completion")
        @NodeComment({"Message to show when a player hovers over the clickable cancel message."})
        String textCancelHoverMessage,
    @ConfigNode
        @NodeName("TextPrompt.Response-Listener-Priority")
        @NodeDefault("LOWEST")
        @NodeComment({
          "Priority of the built-in chat listener that reads prompt answers.",
          "Available Priority - LOWEST, LOW, NORMAL, HIGH, HIGHEST, MONITOR",
          "Not used when CarbonChat is hooked: the answer is then always taken at",
          "CarbonChat's earliest priority, which keeps it away from other subscribers."
        })
        String responseListenerPriority,

    // ============================== Sign UI ==============================
    @ConfigNode
        @NodeName("SignUI.Input-Field-Location")
        @NodeDefault("bottom")
        @NodeComment({
          "Which line should the answer be read from.",
          "Valid locations - top, top-aggregate, bottom, bottom-aggregate"
        })
        String inputFieldLocation,
    @ConfigNode @NodeName("SignUI.Material") @NodeDefault("OAK_SIGN") String signMaterial,

    // ============================== Dialog UI ==============================
    @ConfigNode
        @NodeName("DialogUI.Title")
        @NodeDefault("Prompt")
        @NodeComment({"the dialog window title."})
        String dialogTitle,
    @ConfigNode @NodeName("DialogUI.Confirm-Button.Label") @NodeDefault("<green>Confirm</green>")
        String dialogConfirmLabel,
    @ConfigNode @NodeName("DialogUI.Confirm-Button.Tooltip") @NodeDefault("Confirm this action")
        String dialogConfirmTooltip,
    @ConfigNode @NodeName("DialogUI.Cancel-Button.Label") @NodeDefault("<red>Cancel</red>")
        String dialogCancelLabel,
    @ConfigNode @NodeName("DialogUI.Cancel-Button.Tooltip") @NodeDefault("Cancel this action")
        String dialogCancelTooltip,
    @ConfigNode
        @NodeName("DialogUI.Defaults.Text.MaxLength")
        @NodeDefault("256")
        @IntegerConstraint(min = 1, max = 8192)
        @NodeComment({"max chars for text input."})
        int dialogTextMaxLength,
    @ConfigNode
        @NodeName("DialogUI.Defaults.Text.Multiline")
        @NodeDefault("false")
        @NodeComment({"allow multi-line text input."})
        boolean dialogTextMultiline,
    @ConfigNode
        @NodeName("DialogUI.Defaults.Text.MultilineMaxLines")
        @NodeDefault("4")
        @IntegerConstraint(min = 1, max = 16)
        @NodeComment({"line cap when multiline is true."})
        int dialogTextMultilineMaxLines,
    @ConfigNode
        @NodeName("DialogUI.Defaults.Text.Width")
        @NodeDefault("200")
        @IntegerConstraint(min = 1, max = 1024)
        @NodeComment({"Default width of text inputs in pixels (1-1024)."})
        int dialogTextWidth,
    @ConfigNode
        @NodeName("DialogUI.Defaults.Choice.Default-Options")
        @NodeDefault("")
        @NodeComment({
          "Default options for the <d:choice[...]:...> form when no",
          "explicit list is provided. Comma-separated. Empty by default."
        })
        String dialogChoiceDefaults,
    @ConfigNode
        @NodeName("DialogUI.Defaults.Number.Min")
        @NodeDefault("0")
        @NodeComment({
          "defaults for the <d:num...> variant.",
          "A slider starts at (min + max) / 2 unless the tag sets an initial",
          "value: <d:num[a,b,s,i]:Display>."
        })
        float dialogNumberMin,
    @ConfigNode @NodeName("DialogUI.Defaults.Number.Max") @NodeDefault("100") float dialogNumberMax,
    @ConfigNode @NodeName("DialogUI.Defaults.Number.Step") @NodeDefault("1") float dialogNumberStep,
    @ConfigNode
        @NodeName("DialogUI.Defaults.Tab.MaxButtons")
        @NodeDefault("5")
        @IntegerConstraint(min = 1, max = 256)
        @NodeComment({
          "threshold for the <d:tab:Display> form. When the",
          "completion count is at or below this number, the dialog shows a button",
          "grid. Larger lists use this many suggestions per searchable page."
        })
        int dialogTabMaxButtons,
    @ConfigNode
        @NodeName("DialogUI.Close-Inventory-On-Open")
        @NodeDefault("true")
        @NodeComment({
          "Close any open chest or menu inventory before showing a Dialog UI prompt.",
          "When false, Minecraft keeps the previous menu open behind the dialog and returns",
          "to it when the dialog closes."
        })
        boolean dialogCloseInventoryOnOpen,

    // ============================== Confirmation UI ==============================
    @ConfigNode
        @NodeName("ConfirmationUI.Default-Mode")
        @NodeDefault("gui")
        @NodeComment({
          "Default confirmation presentation mode: gui, dialog, chat",
          "Bedrock players get the GUI before chat even in chat mode, because they",
          "cannot click chat buttons."
        })
        String confirmationDefaultMode,
    @ConfigNode
        @NodeName("ConfirmationUI.GUI.Title")
        @NodeDefault("&8Confirm Action")
        @NodeComment({"Title for GUI confirmation screen"})
        String confirmationGuiTitle,
    @ConfigNode @NodeName("ConfirmationUI.GUI.Confirm-Item.Material") @NodeDefault("LIME_CONCRETE")
        String confirmationConfirmItemMaterial,
    @ConfigNode @NodeName("ConfirmationUI.GUI.Confirm-Item.Name") @NodeDefault("&aConfirm")
        String confirmationConfirmItemName,
    @ConfigNode
        @NodeName("ConfirmationUI.GUI.Confirm-Item.Slot")
        @NodeDefault("11")
        @IntegerConstraint(min = 0, max = 26)
        int confirmationConfirmItemSlot,
    @ConfigNode
        @NodeName("ConfirmationUI.GUI.Confirm-Item.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:confirm/yes); leave empty to disable (do not use"
              + " '0')."
        })
        String confirmationConfirmItemModel,
    @ConfigNode @NodeName("ConfirmationUI.GUI.Cancel-Item.Material") @NodeDefault("RED_CONCRETE")
        String confirmationCancelItemMaterial,
    @ConfigNode @NodeName("ConfirmationUI.GUI.Cancel-Item.Name") @NodeDefault("&cCancel")
        String confirmationCancelItemName,
    @ConfigNode
        @NodeName("ConfirmationUI.GUI.Cancel-Item.Slot")
        @NodeDefault("15")
        @IntegerConstraint(min = 0, max = 26)
        int confirmationCancelItemSlot,
    @ConfigNode
        @NodeName("ConfirmationUI.GUI.Cancel-Item.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:confirm/no); leave empty to disable (do not use"
              + " '0')."
        })
        String confirmationCancelItemModel,
    @ConfigNode @NodeName("ConfirmationUI.GUI.Info-Item.Material") @NodeDefault("PAPER")
        String confirmationInfoItemMaterial,
    @ConfigNode @NodeName("ConfirmationUI.GUI.Info-Item.Name") @NodeDefault("&eInformation")
        String confirmationInfoItemName,
    @ConfigNode
        @NodeName("ConfirmationUI.GUI.Info-Item.Slot")
        @NodeDefault("13")
        @IntegerConstraint(min = 0, max = 26)
        int confirmationInfoItemSlot,
    @ConfigNode
        @NodeName("ConfirmationUI.GUI.Info-Item.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key (e.g. mypack:confirm/info); leave empty to disable (do not use"
              + " '0')."
        })
        String confirmationInfoItemModel,
    @ConfigNode
        @NodeName("ConfirmationUI.GUI.Filler-Item.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key for filler panes; leave empty to disable (do not use '0')."
        })
        String confirmationFillerItemModel,
    @ConfigNode @NodeName("ConfirmationUI.Default-Confirm-Label") @NodeDefault("&aConfirm")
        String confirmationDefaultConfirmLabel,
    @ConfigNode @NodeName("ConfirmationUI.Default-Cancel-Label") @NodeDefault("&cCancel")
        String confirmationDefaultCancelLabel,
    @ConfigNode @NodeName("ConfirmationUI.Sound") @NodeDefault("") String confirmationSound,

    // ============================== Item Selector UI ==============================
    @ConfigNode
        @NodeName("ItemUI.Cancel.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key for the cancel button; leave empty to disable (do not use '0')."
        })
        String itemUiCancelItemModel,
    @ConfigNode
        @NodeName("ItemUI.Previous.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key for the previous-page button; leave empty to disable (do not use"
              + " '0')."
        })
        String itemUiPreviousItemModel,
    @ConfigNode
        @NodeName("ItemUI.Next.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key for the next-page button; leave empty to disable (do not use"
              + " '0')."
        })
        String itemUiNextItemModel,
    @ConfigNode
        @NodeName("ItemUI.Info.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key for the info item; leave empty to disable (do not use '0')."
        })
        String itemUiInfoItemModel,
    @ConfigNode
        @NodeName("ItemUI.Page-Info.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key for the page-info item; leave empty to disable (do not use '0')."
        })
        String itemUiPageInfoItemModel,
    @ConfigNode
        @NodeName("ItemUI.Filler.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key for filler and divider panes; leave empty to disable (do not use"
              + " '0')."
        })
        String itemUiFillerItemModel,
    @ConfigNode
        @NodeName("ItemUI.Empty.Item-Model")
        @NodeDefault("")
        @NodeComment({
          "Optional item_model key for the empty-catalog item; leave empty to disable (do not use"
              + " '0')."
        })
        String itemUiEmptyItemModel,

    // ============================== Server picker ==============================
    @ConfigNode
        @NodeName("ServerUI.Default-Icon")
        @NodeDefault("Compass")
        @NodeComment({"For servers without an icon in the config.yml of the proxy"})
        String serverUiDefaultIcon,
    @ConfigNode @NodeName("ServerUI.Players-Line") @NodeDefault("&7%players% online")
        String serverUiPlayersLine,
    @ConfigNode @NodeName("ServerUI.Here-Line") @NodeDefault("&aYou are here")
        String serverUiHereLine,
    @ConfigNode @NodeName("ServerUI.Offline-Line") @NodeDefault("&cOffline")
        String serverUiOfflineLine) {

  /**
   * What {@code prompt-config.yml} holds besides the nodes of the record, read once while the file
   * loads.
   *
   * @param screenMappings the type of every screen key, built-in keys included
   * @param filterFormats the formats under {@code PlayerUI.Filter-Format}
   * @param validators the validators of {@code Input-Validation}
   * @param itemModelWarnings one warning for each unusable {@code Item-Model} value
   * @param clampedValues how many integers in the file are outside their allowed range
   * @param mistake why the file cannot be used, or null. The record throws it after its own checks,
   *     so a file with several mistakes names a wrong value before a wrong section.
   */
  public record Sections(
      Map<String, ScreenType> screenMappings,
      SectionEntries<String> filterFormats,
      ValidatorSet validators,
      List<String> itemModelWarnings,
      int clampedValues,
      RuntimeException mistake) {

    /**
     * Reads the sections of a document that has its defaults. No script is compiled here.
     *
     * @param js the runtime of the {@code JS-Expression} validators
     * @param warn receives one message for each entry that cannot be used as written
     */
    public static Sections read(YamlDocument document, JsRuntime js, Consumer<String> warn) {
      Map<String, ScreenType> screenMappings = Map.of();
      ValidatorSet validators = null;
      RuntimeException mistake = null;
      try {
        validateConfiguredRegexes(document);
        validateUniqueValidatorAliases(document);
        screenMappings = readScreenMappings(document, warn);
        validators = ValidatorSet.read(document, js, warn);
      } catch (RuntimeException e) {
        mistake = e;
      }
      return new Sections(
          screenMappings,
          SectionEntries.read(document, "PlayerUI.Filter-Format", document::getString),
          validators,
          readItemModelWarnings(document),
          RecordConfigLoader.clampedValues(document, PromptConfig.class),
          mistake);
    }
  }

  private static final List<String> ITEM_MODEL_NODES =
      List.of(
          "PlayerUI.Skull-Item-Model",
          "PlayerUI.Previous.Item-Model",
          "PlayerUI.Next.Item-Model",
          "PlayerUI.Cancel.Item-Model",
          "PlayerUI.Search.Item-Model",
          "PlayerUI.Search.AnvilItem.ItemModel",
          "PlayerUI.Search.ResultItem.ItemModel",
          "PlayerUI.Search.CancelItem.ItemModel",
          "PlayerUI.Empty-Item-Model",
          "AnvilGUI.Item.Item-Model",
          "AnvilGUI.ResultItem.Item-Model",
          "AnvilGUI.CancelItem.Item-Model",
          "ConfirmationUI.GUI.Confirm-Item.Item-Model",
          "ConfirmationUI.GUI.Cancel-Item.Item-Model",
          "ConfirmationUI.GUI.Info-Item.Item-Model",
          "ConfirmationUI.GUI.Filler-Item.Item-Model",
          "ItemUI.Cancel.Item-Model",
          "ItemUI.Previous.Item-Model",
          "ItemUI.Next.Item-Model",
          "ItemUI.Info.Item-Model",
          "ItemUI.Page-Info.Item-Model",
          "ItemUI.Filler.Item-Model",
          "ItemUI.Empty.Item-Model");

  private static String sanitizeItemModel(String raw) {
    return ItemModelUtil.isValid(raw) ? raw : "";
  }

  /** Validate values that are consumed by UI builders before a new config can be published. */
  public PromptConfig {
    Objects.requireNonNull(sections, "sections");
    skullItemModel = sanitizeItemModel(skullItemModel);
    previousItemModel = sanitizeItemModel(previousItemModel);
    nextItemModel = sanitizeItemModel(nextItemModel);
    cancelItemModel = sanitizeItemModel(cancelItemModel);
    searchItemModel = sanitizeItemModel(searchItemModel);
    searchAnvilItemModel = sanitizeItemModel(searchAnvilItemModel);
    searchResultItemModel = sanitizeItemModel(searchResultItemModel);
    searchCancelItemModel = sanitizeItemModel(searchCancelItemModel);
    emptyItemModel = sanitizeItemModel(emptyItemModel);
    itemItemModel = sanitizeItemModel(itemItemModel);
    resultItemItemModel = sanitizeItemModel(resultItemItemModel);
    cancelItemItemModel = sanitizeItemModel(cancelItemItemModel);
    confirmationConfirmItemModel = sanitizeItemModel(confirmationConfirmItemModel);
    confirmationCancelItemModel = sanitizeItemModel(confirmationCancelItemModel);
    confirmationInfoItemModel = sanitizeItemModel(confirmationInfoItemModel);
    confirmationFillerItemModel = sanitizeItemModel(confirmationFillerItemModel);
    itemUiCancelItemModel = sanitizeItemModel(itemUiCancelItemModel);
    itemUiPreviousItemModel = sanitizeItemModel(itemUiPreviousItemModel);
    itemUiNextItemModel = sanitizeItemModel(itemUiNextItemModel);
    itemUiInfoItemModel = sanitizeItemModel(itemUiInfoItemModel);
    itemUiPageInfoItemModel = sanitizeItemModel(itemUiPageInfoItemModel);
    itemUiFillerItemModel = sanitizeItemModel(itemUiFillerItemModel);
    itemUiEmptyItemModel = sanitizeItemModel(itemUiEmptyItemModel);
    if (playerUISize != 18
        && playerUISize != 27
        && playerUISize != 36
        && playerUISize != 45
        && playerUISize != 54) {
      throw new IllegalArgumentException(
          "PlayerUI.Size must be one of 18, 27, 36, 45, or 54; got " + playerUISize);
    }
    if (!Float.isFinite(dialogNumberMin)
        || !Float.isFinite(dialogNumberMax)
        || !Float.isFinite(dialogNumberStep)
        || dialogNumberMin >= dialogNumberMax
        || dialogNumberStep <= 0.0f
        || !Float.isFinite((dialogNumberMin + dialogNumberMax) / 2.0f)) {
      throw new IllegalArgumentException(
          "DialogUI.Defaults.Number must have finite values with min < max and step > 0"
              + " (min="
              + dialogNumberMin
              + ", max="
              + dialogNumberMax
              + ", step="
              + dialogNumberStep
              + ")");
    }
    try {
      ConfirmationMode.valueOf(confirmationDefaultMode.toUpperCase(Locale.ROOT));
    } catch (RuntimeException e) {
      throw new IllegalArgumentException(
          "ConfirmationUI.Default-Mode must be one of gui, dialog, chat; got: "
              + confirmationDefaultMode,
          e);
    }
    if (confirmationConfirmItemSlot < 0
        || confirmationConfirmItemSlot > 26
        || confirmationCancelItemSlot < 0
        || confirmationCancelItemSlot > 26
        || confirmationInfoItemSlot < 0
        || confirmationInfoItemSlot > 26) {
      throw new IllegalArgumentException(
          "ConfirmationUI GUI item slots must be between 0 and 26 (got confirm="
              + confirmationConfirmItemSlot
              + ", cancel="
              + confirmationCancelItemSlot
              + ", info="
              + confirmationInfoItemSlot
              + ")");
    }
    if (confirmationConfirmItemSlot == confirmationCancelItemSlot
        || confirmationConfirmItemSlot == confirmationInfoItemSlot
        || confirmationCancelItemSlot == confirmationInfoItemSlot) {
      throw new IllegalArgumentException(
          "ConfirmationUI GUI item slots must be distinct (confirm="
              + confirmationConfirmItemSlot
              + ", cancel="
              + confirmationCancelItemSlot
              + ", info="
              + confirmationInfoItemSlot
              + "; a slot outside 0-26 is clamped to 0 or 26, with a warning)");
    }
    validateSignMaterial(signMaterial);
    if (sections.mistake() != null) throw sections.mistake();
  }

  public static final Set<String> RESERVED_SCREEN_KEYS = BuiltInPromptType.allAliases();

  private static Map<String, ScreenType> readScreenMappings(
      YamlDocument rawConfig, Consumer<String> warn) {
    var map = new HashMap<String, ScreenType>();
    map.put("", ScreenType.CHAT);
    map.put("a", ScreenType.ANVIL);
    map.put("anvil", ScreenType.ANVIL);
    map.put("s", ScreenType.SIGN);
    map.put("sign", ScreenType.SIGN);
    map.put("d", ScreenType.DIALOG);
    map.put("dialog", ScreenType.DIALOG);
    map.put("p", ScreenType.PLAYER);
    map.put("player", ScreenType.PLAYER);
    map.put("c", ScreenType.CONFIRMATION);
    map.put("confirm", ScreenType.CONFIRMATION);
    map.put("confirmation", ScreenType.CONFIRMATION);
    map.put("i", ScreenType.ITEM);
    map.put("item", ScreenType.ITEM);
    map.put("srv", ScreenType.SERVER);

    Set<String> keys = rawConfig.getKeys("screen-mappings");
    if (keys == null || keys.isEmpty()) return Map.copyOf(map);
    for (String key : keys) {
      if (key == null) continue;
      String normalized = key.trim().toLowerCase(Locale.ROOT);
      if (normalized.equals("srv")) {
        // Files from before the server picker can have this key, and must still load.
        warn.accept(
            "Ignoring the screen-mappings entry '"
                + key
                + "' in prompt-config.yml: <srv:...> is the server picker now. Rename the entry, and"
                + " its tags in your commands.");
        continue;
      }
      if (RESERVED_SCREEN_KEYS.contains(normalized)) {
        throw new IllegalArgumentException(
            "Cannot override reserved screen mapping key: '" + key + "'");
      }
      String val = rawConfig.getString(YamlDocument.path("screen-mappings", key));
      if (val == null || val.isBlank()) {
        throw new IllegalArgumentException(
            "Screen mapping for key '" + key + "' must specify a valid ScreenType");
      }
      try {
        map.put(normalized, ScreenType.valueOf(val.trim().toUpperCase(Locale.ROOT)));
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException(
            "Invalid ScreenType '" + val + "' for screen mapping key '" + key + "'", e);
      }
    }
    return Map.copyOf(map);
  }

  /**
   * Resolves {@code SignUI.Material} with the same {@link Material#matchMaterial} lookup the sign
   * screen uses, so any spelling it accepts ({@code oak_sign}, {@code minecraft:oak_sign}) loads,
   * and a name it cannot resolve to a sign fails the load instead of silently becoming oak.
   */
  private static void validateSignMaterial(String signMaterial) {
    var material = signMaterial == null ? null : Material.matchMaterial(signMaterial);
    if (material == null || material.isLegacy() || !material.name().endsWith("_SIGN")) {
      throw new IllegalArgumentException(
          "SignUI.Material must name a sign material such as OAK_SIGN; got: " + signMaterial);
    }
  }

  private static void validateRegex(String path, String regex) {
    if (regex == null) {
      throw new IllegalArgumentException(
          "Configured validator regex '" + path + "' must not be null");
    }
    try {
      Pattern.compile(regex);
    } catch (RuntimeException e) {
      throw new IllegalArgumentException(
          "Invalid configured validator regex at '" + path + "': " + regex, e);
    }
  }

  private static void validateConfiguredRegexes(YamlDocument rawConfig) {
    Set<String> aliases = rawConfig.getKeys("Input-Validation");
    if (aliases == null) return;
    for (String alias : aliases) {
      if (alias == null || alias.isBlank()) continue;
      String basePath = YamlDocument.path("Input-Validation", alias);
      Set<String> fields = rawConfig.getKeys(basePath);
      if (fields == null || !fields.contains("Regex")) continue;
      String regex = rawConfig.getString(basePath + ".Regex");
      if (regex != null && !regex.isBlank()) {
        validateRegex(basePath + ".Regex", regex);
      }
    }
  }

  /**
   * Rejects two {@code Input-Validation} sections that share an {@code Alias}, so an alias always
   * resolves to exactly one section instead of combining checks from several.
   */
  private static void validateUniqueValidatorAliases(YamlDocument rawConfig) {
    Set<String> sections = rawConfig.getKeys("Input-Validation");
    if (sections == null) return;
    var owners = new HashMap<String, String>();
    for (String section : sections) {
      if (section == null) continue;
      String alias = rawConfig.getString(YamlDocument.path("Input-Validation", section, "Alias"));
      if (alias == null || alias.isEmpty()) continue;
      String previous = owners.putIfAbsent(alias, section);
      if (previous != null) {
        throw new IllegalArgumentException(
            "Input-Validation sections '"
                + previous
                + "' and '"
                + section
                + "' both use the alias '"
                + alias
                + "'; each alias must be defined once");
      }
    }
  }

  // ============================== Screen Mappings ==============================

  /**
   * Returns the immutable prefix-to-type map of the {@code screen-mappings} section.
   *
   * <p>Preserves all built-in mappings (empty→CHAT, a/anvil→ANVIL, s/sign→SIGN, d/dialog→DIALOG,
   * p/player→PLAYER, c/confirm/confirmation→CONFIRMATION, i/item→ITEM, srv→SERVER) while allowing
   * partial custom mappings. Reserved built-in keys cannot be overridden in any case variant.
   */
  public Map<String, ScreenType> getScreenMappings() {
    return sections.screenMappings();
  }

  // ============================== Sub-records ==============================

  /** Grouped Player UI configuration. */
  public PlayerUiConfig playerUi() {
    return new PlayerUiConfig(
        skullNameFormat,
        skullCustomModelData,
        playerUISize,
        cacheSize,
        cacheDelay,
        new ControlItem(
            previousItem, previousCustomModelData, previousColumn, previousText, previousItemModel),
        new ControlItem(nextItem, nextCustomModelData, nextColumn, nextText, nextItemModel),
        new ControlItem(
            cancelItem, cancelCustomModelData, cancelColumn, cancelText, cancelItemModel),
        new ControlItem(
            searchItem, searchCustomModelData, searchColumn, searchText, searchItemModel),
        new SearchAnvilItem(
            searchAnvilItemTitle,
            searchAnvilItem,
            searchAnvilItemCustomModelData,
            searchAnvilItemText,
            searchAnvilItemModel),
        sorted,
        emptyMessage,
        worldFilterFormat,
        radialFilterFormat,
        skullItemModel,
        emptyItemModel,
        new PlayerUiConfig.SearchResultItem(
            searchResultItem,
            searchResultItemHideTooltips,
            searchResultItemCustomModelData,
            searchResultItemModel,
            searchResultItemEnchanted),
        new PlayerUiConfig.SearchCancelItem(
            searchCancelItem,
            searchCancelItemText,
            searchCancelItemHideTooltips,
            searchCancelItemCustomModelData,
            searchCancelItemModel,
            searchCancelItemEnchanted,
            searchCancelItemHoverText),
        playerUICustomTitle);
  }

  /** Grouped Anvil GUI configuration. */
  public AnvilGuiConfig anvilGui() {
    return new AnvilGuiConfig(
        enableTitle,
        customTitle,
        promptMessage,
        enableCancelItem,
        anvilItem,
        itemDamage,
        itemHoverText,
        itemHideTooltips,
        itemCustomModelData,
        itemAnvilEnchanted,
        anvilResultItem,
        resultItemHideTooltips,
        resultItemCustomModelData,
        resultItemAnvilEnchanted,
        anvilCancelItem,
        cancelItemName,
        cancelItemHideTooltips,
        cancelItemCustomModelData,
        cancelItemAnvilEnchanted,
        cancelItemHoverText,
        null,
        itemItemModel,
        resultItemItemModel,
        cancelItemItemModel);
  }

  /** Grouped Sign UI configuration. */
  public SignUiConfig signUi() {
    return new SignUiConfig(inputFieldLocation, signMaterial);
  }

  /** Grouped text-prompt configuration. */
  public TextPromptConfig textPrompt() {
    return new TextPromptConfig(
        sendCancelText, textCancelMessage, textCancelHoverMessage, responseListenerPriority);
  }

  /** Builds grouped dialog configuration from {@code DialogUI}. */
  public DialogConfig dialogConfig() {
    return new DialogConfig(
        dialogTitle,
        new DialogConfig.ConfirmButton(dialogConfirmLabel, dialogConfirmTooltip),
        new DialogConfig.CancelButton(dialogCancelLabel, dialogCancelTooltip),
        new DialogConfig.TextDefaults(
            dialogTextMaxLength, dialogTextMultiline, dialogTextMultilineMaxLines, dialogTextWidth),
        new DialogConfig.ChoiceDefaults(
            dialogChoiceDefaults == null || dialogChoiceDefaults.isBlank()
                ? java.util.List.of()
                : java.util.Arrays.stream(dialogChoiceDefaults.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList()),
        new DialogConfig.NumberDefaults(dialogNumberMin, dialogNumberMax, dialogNumberStep, null),
        new DialogConfig.TabDefaults(dialogTabMaxButtons),
        dialogCloseInventoryOnOpen);
  }

  /** Grouped confirmation screen configuration. Reads from the {@code ConfirmationUI:} section. */
  public ConfirmationScreenConfig confirmationConfig() {
    var mode = ConfirmationMode.valueOf(confirmationDefaultMode.toUpperCase(Locale.ROOT));
    return new ConfirmationScreenConfig(
        mode,
        confirmationGuiTitle,
        new ConfirmationScreenConfig.ConfirmationItem(
            confirmationConfirmItemMaterial,
            confirmationConfirmItemName,
            confirmationConfirmItemSlot,
            confirmationConfirmItemModel),
        new ConfirmationScreenConfig.ConfirmationItem(
            confirmationCancelItemMaterial,
            confirmationCancelItemName,
            confirmationCancelItemSlot,
            confirmationCancelItemModel),
        new ConfirmationScreenConfig.ConfirmationItem(
            confirmationInfoItemMaterial,
            confirmationInfoItemName,
            confirmationInfoItemSlot,
            confirmationInfoItemModel),
        confirmationDefaultConfirmLabel,
        confirmationDefaultCancelLabel,
        confirmationSound,
        confirmationFillerItemModel);
  }

  /** Alias for {@link #confirmationConfig()}. */
  public ConfirmationScreenConfig confirmationScreenConfig() {
    return confirmationConfig();
  }

  /** Grouped item selector UI chrome configuration. Reads from the {@code ItemUI:} section. */
  public ItemUiConfig itemUi() {
    return new ItemUiConfig(
        itemUiCancelItemModel,
        itemUiPreviousItemModel,
        itemUiNextItemModel,
        itemUiInfoItemModel,
        itemUiPageInfoItemModel,
        itemUiFillerItemModel,
        itemUiEmptyItemModel);
  }

  /** Grouped server picker configuration. Reads from the {@code ServerUI:} section. */
  public ServerUiConfig serverUi() {
    return new ServerUiConfig(
        serverUiDefaultIcon, serverUiPlayersLine, serverUiHereLine, serverUiOfflineLine);
  }

  /**
   * Returns one warning per configured {@code Item-Model} node in {@code prompt-config.yml} whose
   * raw value is non-blank and syntactically invalid. Invalid values are normalized to {@code ""}
   * in memory without rewriting the file, so the warning repeats on every load and never spams
   * during GUI rendering.
   */
  public List<String> itemModelWarnings() {
    return sections.itemModelWarnings();
  }

  private static List<String> readItemModelWarnings(YamlDocument rawConfig) {
    var warnings = new ArrayList<String>();
    for (var node : ITEM_MODEL_NODES) {
      var rawObj = rawConfig.get(node);
      if (rawObj == null) continue;
      String raw = rawObj instanceof String s ? s : String.valueOf(rawObj);
      if (!raw.isBlank() && !ItemModelUtil.isValid(raw)) {
        warnings.add(
            "prompt-config.yml: '"
                + node
                + "' has invalid item_model '"
                + ItemModelUtil.summarize(raw)
                + "'; ignoring.");
      }
    }
    return List.copyOf(warnings);
  }

  // ============================== Dialog Settings (legacy) ==============================
  /**
   * @deprecated use {@link #dialogConfig()}
   */
  @Deprecated
  public String dialogTitle() {
    return dialogConfig().title();
  }

  /**
   * @deprecated use {@link #dialogConfig()}
   */
  @Deprecated
  public String dialogConfirmLabel() {
    return dialogConfig().confirm().label();
  }

  /**
   * @deprecated use {@link #dialogConfig()}
   */
  @Deprecated
  public String dialogConfirmTooltip() {
    return dialogConfig().confirm().tooltip();
  }

  /**
   * @deprecated use {@link #dialogConfig()}
   */
  @Deprecated
  public String dialogCancelLabel() {
    return dialogConfig().cancel().label();
  }

  /**
   * @deprecated use {@link #dialogConfig()}
   */
  @Deprecated
  public String dialogCancelTooltip() {
    return dialogConfig().cancel().tooltip();
  }

  // ============================== Filter Format ==============================

  /**
   * Returns the display format for a player-UI filter key (e.g. {@code "World"}, {@code "Radial"}).
   *
   * @param key the filter key
   * @return a {@code %s} placeholder format string
   */
  public String getFilterFormat(String key) {
    String val = sections.filterFormats().get(key);
    return val != null ? val : "%s";
  }
}

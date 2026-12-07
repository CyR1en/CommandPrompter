package dev.cyr1en.promptpaper.config.sub;

/**
 * Grouped configuration for the Player UI prompt screen.
 *
 * <p>Returned by {@code PromptConfig.playerUi()}. The underlying fields are still loaded as flat
 * {@code @ConfigNode}s; this record is a pure ergonomic view.
 */
public record PlayerUiConfig(
    String skullNameFormat,
    int skullCustomModelData,
    int size,
    int cacheSize,
    int cacheDelay,
    ControlItem previous,
    ControlItem next,
    ControlItem cancel,
    ControlItem search,
    SearchAnvilItem searchAnvil,
    boolean sorted,
    String emptyMessage,
    String worldFilterFormat,
    String radialFilterFormat,
    String skullItemModel,
    String emptyItemModel,
    SearchResultItem searchResult,
    SearchCancelItem searchCancel,
    String customTitle) {

  private static final SearchResultItem DEFAULT_SEARCH_RESULT =
      new SearchResultItem("PAPER", false, 0, "", false);
  private static final SearchCancelItem DEFAULT_SEARCH_CANCEL =
      new SearchCancelItem("BARRIER", "&cCancel", false, 0, "", false, "&cClick to Cancel");

  public PlayerUiConfig(
      String skullNameFormat,
      int skullCustomModelData,
      int size,
      int cacheSize,
      int cacheDelay,
      ControlItem previous,
      ControlItem next,
      ControlItem cancel,
      ControlItem search,
      SearchAnvilItem searchAnvil,
      boolean sorted,
      String emptyMessage,
      String worldFilterFormat,
      String radialFilterFormat) {
    this(
        skullNameFormat,
        skullCustomModelData,
        size,
        cacheSize,
        cacheDelay,
        previous,
        next,
        cancel,
        search,
        searchAnvil,
        sorted,
        emptyMessage,
        worldFilterFormat,
        radialFilterFormat,
        "",
        "",
        DEFAULT_SEARCH_RESULT,
        DEFAULT_SEARCH_CANCEL,
        "");
  }

  public PlayerUiConfig(
      String skullNameFormat,
      int skullCustomModelData,
      int size,
      int cacheSize,
      int cacheDelay,
      ControlItem previous,
      ControlItem next,
      ControlItem cancel,
      ControlItem search,
      SearchAnvilItem searchAnvil,
      boolean sorted,
      String emptyMessage,
      String worldFilterFormat,
      String radialFilterFormat,
      String skullItemModel,
      String emptyItemModel) {
    this(
        skullNameFormat,
        skullCustomModelData,
        size,
        cacheSize,
        cacheDelay,
        previous,
        next,
        cancel,
        search,
        searchAnvil,
        sorted,
        emptyMessage,
        worldFilterFormat,
        radialFilterFormat,
        skullItemModel,
        emptyItemModel,
        DEFAULT_SEARCH_RESULT,
        DEFAULT_SEARCH_CANCEL,
        "");
  }

  public PlayerUiConfig(
      String skullNameFormat,
      int skullCustomModelData,
      int size,
      int cacheSize,
      int cacheDelay,
      ControlItem previous,
      ControlItem next,
      ControlItem cancel,
      ControlItem search,
      SearchAnvilItem searchAnvil,
      boolean sorted,
      String emptyMessage,
      String worldFilterFormat,
      String radialFilterFormat,
      String skullItemModel,
      String emptyItemModel,
      SearchResultItem searchResult,
      SearchCancelItem searchCancel) {
    this(
        skullNameFormat,
        skullCustomModelData,
        size,
        cacheSize,
        cacheDelay,
        previous,
        next,
        cancel,
        search,
        searchAnvil,
        sorted,
        emptyMessage,
        worldFilterFormat,
        radialFilterFormat,
        skullItemModel,
        emptyItemModel,
        searchResult,
        searchCancel,
        "");
  }

  public PlayerUiConfig {
    if (size != 18 && size != 27 && size != 36 && size != 45 && size != 54) {
      throw new IllegalArgumentException(
          "Player UI inventory size must be one of 18, 27, 36, 45, or 54; got " + size);
    }
    if (size / 9 - 1 <= 0) {
      throw new IllegalArgumentException("Player UI page size must be greater than zero");
    }
  }

  /** Output item rendered in the Player UI search anvil result slot. */
  public record SearchResultItem(
      String material,
      boolean hideTooltips,
      int customModelData,
      String itemModel,
      boolean enchanted) {}

  /** Cancel item rendered in the Player UI search anvil second input slot. */
  public record SearchCancelItem(
      String material,
      String text,
      boolean hideTooltips,
      int customModelData,
      String itemModel,
      boolean enchanted,
      String hoverText) {}
}

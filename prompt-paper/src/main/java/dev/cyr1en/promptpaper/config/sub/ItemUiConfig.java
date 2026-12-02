package dev.cyr1en.promptpaper.config.sub;

/** Grouped configuration for the Item Selector UI chrome item models. */
public record ItemUiConfig(
    String cancelItemModel,
    String previousItemModel,
    String nextItemModel,
    String infoItemModel,
    String pageInfoItemModel,
    String fillerItemModel,
    String emptyItemModel) {

  public static ItemUiConfig empty() {
    return new ItemUiConfig("", "", "", "", "", "", "");
  }
}

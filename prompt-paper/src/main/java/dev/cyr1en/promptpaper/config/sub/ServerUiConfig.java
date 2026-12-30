package dev.cyr1en.promptpaper.config.sub;

/** What the server picker shows. Its size and buttons come from {@link PlayerUiConfig}. */
public record ServerUiConfig(
    String defaultIcon, String playersLine, String hereLine, String offlineLine) {}

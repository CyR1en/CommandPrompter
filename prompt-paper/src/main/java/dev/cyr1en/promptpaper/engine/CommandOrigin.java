package dev.cyr1en.promptpaper.engine;

/** Who wrote a command line with prompts in it, which decides where the finished command runs. */
public enum CommandOrigin {
  /**
   * The player typed it and this server received it, or a menu or another plugin ran it for them.
   */
  SERVER,
  /** The console wrote it with {@code /consoledelegate} or {@code /playerdelegate}. */
  DELEGATE,
  /**
   * The player typed it, and the command belongs to the proxy, which handed the line over. The
   * finished command goes back there.
   */
  PROXY
}

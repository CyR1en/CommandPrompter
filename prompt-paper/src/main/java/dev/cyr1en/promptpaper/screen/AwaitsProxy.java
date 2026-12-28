package dev.cyr1en.promptpaper.screen;

/** A screen that asks the proxy for what it shows, so it can end before it has shown anything. */
public interface AwaitsProxy {
  /** The prompt is over. An answer that is still on its way must not open anything. */
  void stopWaiting();
}

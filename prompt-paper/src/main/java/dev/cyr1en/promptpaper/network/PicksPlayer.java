package dev.cyr1en.promptpaper.network;

/** A screen whose answer is the name of a player the viewer picked, not one they typed. */
public interface PicksPlayer {
  /** The pick behind the answer this screen gave, or null when there is none. */
  PickedPlayer picked();
}

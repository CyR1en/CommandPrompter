package dev.cyr1en.promptproxy;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * The lines with a tag that a player typed on one server and that are not finished yet. There may
 * be several, because a player can type another one while a prompt is open. Each lets the server
 * finish one command.
 */
final class TypedLines {
  /** The oldest gives way, so lines that never come back do not add up. */
  static final int LIMIT = 8;

  private final Deque<Typed> newestFirst = new ArrayDeque<>();

  synchronized void remember(Typed typed) {
    newestFirst.addFirst(typed);
    if (newestFirst.size() > LIMIT) newestFirst.removeLast();
  }

  /** Whether the player typed this with only its tags filled in. That uses up what they typed. */
  synchronized boolean finish(String line) {
    for (var typed : newestFirst) {
      if (typed.fits(line)) return newestFirst.removeFirstOccurrence(typed);
    }
    return false;
  }

  /** Moves everything here, so that no line counts in both places. */
  void takeFrom(TypedLines earlier) {
    Deque<Typed> taken;
    synchronized (earlier) {
      taken = new ArrayDeque<>(earlier.newestFirst);
      earlier.newestFirst.clear();
    }
    synchronized (this) {
      newestFirst.addAll(taken);
    }
  }
}

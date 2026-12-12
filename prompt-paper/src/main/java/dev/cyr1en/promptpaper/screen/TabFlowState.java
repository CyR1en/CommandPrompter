package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptpaper.preset.ActionsSource;
import dev.cyr1en.promptpaper.preset.DialogType;
import dev.cyr1en.promptpaper.preset.DialogTypeConfig;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/** One player's completion snapshot for a single dialog open. Searches never query Bukkit again. */
record TabFlowState(List<String> completions, boolean fallback, int maxButtons) {

  TabFlowState {
    completions = List.copyOf(completions);
  }

  static TabFlowState resolveOnce(
      DialogTypeConfig dialogType, int maxButtons, Supplier<List<String>> completions) {
    if (dialogType.type() != DialogType.MULTI_ACTION
        || dialogType.actionsSource() != ActionsSource.TAB_COMPLETION) {
      return new TabFlowState(List.of(), false, maxButtons);
    }
    return resolveOnce(maxButtons, completions);
  }

  static TabFlowState resolveOnce(int maxButtons, Supplier<List<String>> completions) {
    var snapshot = List.copyOf(completions.get());
    return new TabFlowState(snapshot, snapshot.isEmpty(), maxButtons);
  }

  boolean searchable() {
    return completions.size() > maxButtons;
  }

  Page search(String query) {
    var needle = query.strip().toLowerCase(Locale.ROOT);
    var matches =
        needle.isEmpty()
            ? completions
            : completions.stream()
                .filter(value -> value.toLowerCase(Locale.ROOT).contains(needle))
                .toList();
    return new Page(query, matches, maxButtons, 0);
  }

  /** A filtered page keeps the original spelling and order of the server's suggestions. */
  record Page(String query, List<String> matches, int size, int offset) {
    List<String> visible() {
      return matches.subList(offset, offset + Math.min(size, matches.size() - offset));
    }

    boolean hasPrevious() {
      return offset > 0;
    }

    boolean hasNext() {
      return matches.size() - offset > size;
    }

    Page previous() {
      return hasPrevious() ? new Page(query, matches, size, offset - size) : this;
    }

    Page next() {
      return hasNext() ? new Page(query, matches, size, offset + size) : this;
    }
  }

  /** Search and navigation produce no answers. Both a selection and manual entry submit one. */
  int multiActionArity() {
    return 1;
  }

  boolean[] typedAnswers(boolean manualEntry) {
    return fallback || manualEntry ? new boolean[] {true} : null;
  }
}

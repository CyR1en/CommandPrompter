package dev.cyr1en.promptpaper.screen;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Paper keeps registered callbacks until expiry. Reuse one per button position and replace only the
 * handlers for the current page. The client returns the page's input key with every action,
 * including an empty string when the player hasn't typed anything.
 */
final class TabPageActions<V, A> {
  private final BiFunction<V, String, String> getText;
  private final List<A> slots = new ArrayList<>();
  private final List<Consumer<V>> handlers = new ArrayList<>();
  private String inputKey;

  TabPageActions(BiFunction<V, String, String> getText) {
    this.getText = getText;
  }

  void beginPage() {
    handlers.clear();
    inputKey = "tab_search_" + UUID.randomUUID().toString().replace("-", "");
  }

  String inputKey() {
    return inputKey;
  }

  A bind(Consumer<V> handler, Function<Consumer<V>, A> register) {
    int slot = handlers.size();
    handlers.add(handler);
    if (slot == slots.size()) {
      slots.add(register.apply(view -> dispatch(slot, view)));
    }
    return slots.get(slot);
  }

  private void dispatch(int slot, V view) {
    // Check on the player scheduler. An earlier click may already have replaced this page.
    if (slot < handlers.size() && getText.apply(view, inputKey) != null)
      handlers.get(slot).accept(view);
  }

  void clear() {
    handlers.clear();
    slots.clear();
  }
}

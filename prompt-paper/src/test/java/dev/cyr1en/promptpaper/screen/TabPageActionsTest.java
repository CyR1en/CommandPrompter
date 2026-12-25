package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class TabPageActionsTest {
  private final TabPageActions<Map<String, String>, Integer> actions =
      new TabPageActions<>(Map::get);
  private final List<Consumer<Map<String, String>>> callbacks = new ArrayList<>();
  private final List<String> received = new ArrayList<>();

  private Integer register(Consumer<Map<String, String>> callback) {
    callbacks.add(callback);
    return callbacks.size() - 1;
  }

  private Map<String, String> response(String value) {
    return Map.of(actions.inputKey(), value);
  }

  @Test
  void repeatedPageChangesOnlyRegisterEnoughCallbacksForTheLargestPage() {
    actions.beginPage();
    var first = actions.bind(view -> fail("Old handler called"), this::register);
    var oldResponse = response("old query");
    for (int i = 0; i < 100; i++) {
      actions.beginPage();
      String answer = "choice " + i;
      assertEquals(first, actions.bind(view -> received.add(answer), this::register));
      actions.bind(view -> received.add("next"), this::register);
      if (i % 2 == 0) actions.bind(view -> received.add("previous"), this::register);
    }
    assertEquals(3, callbacks.size());
    callbacks.getFirst().accept(oldResponse);
    callbacks.getLast().accept(response(""));
    assertTrue(received.isEmpty(), "ignore old pages and positions absent from the current page");

    var current = response("");
    callbacks.getFirst().accept(current);
    assertEquals(List.of("choice 99"), received);
    actions.clear();
    callbacks.getFirst().accept(current);
    assertEquals(1, received.size());
  }

  @Test
  void emptyInputAllowsNavigationButAnotherClickFromTheSamePageIsStale() {
    actions.beginPage();
    actions.bind(
        view -> {
          received.add("next");
          actions.beginPage();
          actions.bind(ignored -> received.add("choice"), this::register);
        },
        this::register);
    var first = response("");
    var next = callbacks.getFirst();
    next.accept(first);
    next.accept(first);
    assertEquals(List.of("next"), received);
    next.accept(response(""));
    assertEquals(List.of("next", "choice"), received);
    assertEquals(1, callbacks.size());
  }
}

package dev.cyr1en.promptpaper.screen.dialog;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DialogInputKindTest {

  @Test
  void nullFilterReturnsText() {
    assertEquals(DialogInputKind.TEXT, DialogInputKind.parse(null));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "'' | TEXT",
        "text | TEXT",
        "Text | TEXT",
        "text[100] | TEXT",
        "slider | TEXT",
        "num | NUMBER",
        "Num | NUMBER",
        "number | NUMBER",
        "numberrange | NUMBER",
        "num[malformed | NUMBER",
        "choice | CHOICE",
        "Choice[opt1,opt2] | CHOICE",
        "choice[tab,foo,bar] | CHOICE",
        "tab | TAB",
        "tab[5] | TAB",
        "Tab | TAB",
        "TAB | TAB",
        "Tab[42] | TAB",
        "server | SERVER",
        "Server | SERVER",
        "servers | TEXT"
      })
  void parsesFilterTokensCaseInsensitivelyAndBracketAware(String filter, DialogInputKind expected) {
    assertEquals(expected, DialogInputKind.parse(filter));
  }
}

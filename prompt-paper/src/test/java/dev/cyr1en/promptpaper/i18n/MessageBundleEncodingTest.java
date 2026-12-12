package dev.cyr1en.promptpaper.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class MessageBundleEncodingTest {

  private static final List<String> LOCALES =
      List.of(
          "en_US", "es_ES", "fr_FR", "ja_JP", "ko_KR", "pirate", "pl_PL", "pt_BR", "tl_PH",
          "zh_CN");

  private static final Pattern PLACEHOLDER = Pattern.compile("%[a-zA-Z0-9_]+%");

  @Test
  void allLocalesSupplyEveryMessageAndPreservePlaceholders() throws IOException {
    var english = readBundle("en_US");
    for (var locale : LOCALES) {
      var translated = readBundle(locale);
      assertEquals(english.stringPropertyNames(), translated.stringPropertyNames(), locale);
      for (var key : english.stringPropertyNames()) {
        var message = translated.getProperty(key);
        var location = locale + " " + key;
        assertFalse(message.isBlank(), location);
        assertEquals(placeholders(english.getProperty(key)), placeholders(message), location);
      }
    }
  }

  // Read the resource itself so the English fallback cannot hide an untranslated message.
  private Properties readBundle(String locale) throws IOException {
    var name = "/messages_" + locale + ".properties";
    try (var in = getClass().getResourceAsStream(name)) {
      assertNotNull(in, name);
      var messages = new Properties();
      messages.load(new InputStreamReader(in, StandardCharsets.UTF_8));
      return messages;
    }
  }

  // Keep repeated occurrences, but allow translators to reorder the placeholders.
  private static List<String> placeholders(String message) {
    return PLACEHOLDER.matcher(message).results().map(MatchResult::group).sorted().toList();
  }

  @Test
  void bundlesAreValidUtf8WithoutReplacementCharacters() throws IOException {
    for (var locale : LOCALES) {
      var name = "/messages_" + locale + ".properties";
      try (var in = getClass().getResourceAsStream(name)) {
        assertNotNull(in, name);
        var text =
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(in.readAllBytes()))
                .toString();
        var lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
          assertEquals(-1, lines[i].indexOf('�'), name + ":" + (i + 1) + " contains U+FFFD");
        }
      }
    }
  }

  @Test
  void japaneseAnswerTooLongSaysCharacterCount() throws IOException {
    try (var in = getClass().getResourceAsStream("/messages_ja_JP.properties")) {
      assertNotNull(in);
      var text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      assertTrue(text.contains("validation.answer_too_long=<red>入力が最大文字数（%max%文字）を超えています。</red>"));
    }
  }
}

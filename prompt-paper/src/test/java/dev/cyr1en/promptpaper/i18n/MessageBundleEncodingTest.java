package dev.cyr1en.promptpaper.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class MessageBundleEncodingTest {

  private static final List<String> LOCALES =
      List.of(
          "en_US", "es_ES", "fr_FR", "ja_JP", "ko_KR", "pirate", "pl_PL", "pt_BR", "tl_PH",
          "zh_CN");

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

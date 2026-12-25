package dev.cyr1en.promptpaper.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import java.nio.file.Files;
import java.nio.file.Path;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PaperI18nTest extends MockBukkitTest {

  @Test
  void localeRendersSectionSignColorsPreservesAmpersandsAndFallsBackWhenExpansionThrows(
      @TempDir Path data) throws Exception {
    var locales = Files.createDirectory(data.resolve("locales"));
    Files.writeString(
        locales.resolve("messages_en_US.properties"),
        "test.papi=%locale_token%\ntest.amp=R&D ?a=1&b=2\n");
    var locale =
        new PaperI18n(
            "en_US",
            data.toFile(),
            getClass().getClassLoader(),
            server.getLogger(),
            (player, text) -> hooks.placeholders().expandLocale(player, text));
    var player = createPlayer();
    var placeholders = mockPlaceholders();
    when(placeholders.expand(player, "%locale_token%"))
        .thenReturn("§bAqua", "P&L &6literal")
        .thenThrow(new IllegalStateException("private expansion payload"))
        .thenThrow(new LinkageError("private expansion payload"));

    assertEquals(Component.text("R&D ?a=1&b=2"), locale.get("test.amp"));
    assertEquals(Component.text("Aqua", NamedTextColor.AQUA), locale.get("test.papi", player));
    assertEquals(Component.text("P&L &6literal"), locale.get("test.papi", player));
    assertEquals(Component.text("%locale_token%"), locale.get("test.papi", player));
    assertEquals(Component.text("%locale_token%"), locale.get("test.papi", player));
  }
}

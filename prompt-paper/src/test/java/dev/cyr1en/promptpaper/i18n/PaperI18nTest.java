package dev.cyr1en.promptpaper.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import java.nio.file.Files;
import java.nio.file.Path;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.plugin.PluginManager;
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
        new PaperI18n("en_US", data.toFile(), getClass().getClassLoader(), server.getLogger());
    var player = createPlayer();
    var plugins = mock(PluginManager.class);
    when(plugins.isPluginEnabled("PlaceholderAPI")).thenReturn(true);
    try (var bukkit = mockStatic(Bukkit.class, CALLS_REAL_METHODS);
        var delegate = mockStatic(PapiDelegate.class)) {
      bukkit.when(Bukkit::getPluginManager).thenReturn(plugins);
      delegate
          .when(() -> PapiDelegate.expand(player, "%locale_token%"))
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
}

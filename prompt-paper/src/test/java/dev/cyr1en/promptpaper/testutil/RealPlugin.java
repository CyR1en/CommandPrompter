package dev.cyr1en.promptpaper.testutil;

import static org.mockito.Mockito.mockConstruction;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.validation.JsRuntime;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;
import org.bstats.bukkit.Metrics;
import org.bukkit.plugin.PluginDescriptionFile;
import org.mockbukkit.mockbukkit.ServerMock;

/** The plugin's real main class on a MockBukkit server, without an engine for JavaScript. */
public final class RealPlugin {
  private RealPlugin() {}

  /**
   * Loads it. It does nothing until {@link #enable}.
   *
   * @param files the texts of the files its folder already has, by name
   */
  public static CommandPrompter load(ServerMock server, Map<String, String> files)
      throws IOException {
    var name = CommandPrompter.class.getName();
    var plugin =
        (CommandPrompter)
            server
                .getPluginManager()
                .loadPlugin(
                    CommandPrompter.class,
                    new PluginDescriptionFile("CommandPrompterPaper", "test", name),
                    new Object[] {JsRuntime.withoutEngine()});
    var folder = Files.createDirectories(plugin.getDataFolder().toPath());
    for (var file : files.entrySet()) {
      Files.writeString(folder.resolve(file.getKey()), file.getValue());
    }
    return plugin;
  }

  public static CommandPrompter enable(CommandPrompter plugin) {
    // bStats refuses to run where it is not relocated.
    try (var metrics = mockConstruction(Metrics.class)) {
      plugin.getServer().getPluginManager().enablePlugin(plugin);
    }
    return plugin;
  }
}

package dev.cyr1en.promptpaper.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptnetwork.Link;
import dev.cyr1en.promptpaper.MockBukkitTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import org.bukkit.Bukkit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NetworkKeyTest extends MockBukkitTest {
  @TempDir Path folder;

  private byte[] read(String environment) throws IOException {
    return NetworkKey.read(
        folder.resolve("network.key"), environment, folder.resolve("paper-global.yml"));
  }

  @Test
  void theKeyFileComesFirstThenTheEnvironmentThenPapersFile() throws IOException {
    assertNull(read(null));
    Files.writeString(
        folder.resolve("paper-global.yml"),
        "proxies:\n  velocity:\n    enabled: true\n    secret: from-paper\n");
    assertArrayEquals(Link.key("from-paper"), read(null));
    assertArrayEquals(Link.key("from-paper"), read(""), "Paper ignores an empty one too");
    assertArrayEquals(Link.key("from-environment"), read("from-environment"));
    Files.writeString(folder.resolve("network.key"), "\n from-file \r\n");
    assertArrayEquals(Link.key("from-file"), read("from-environment"));
  }

  @Test
  void emptySecretsAreNone() throws IOException {
    Files.writeString(folder.resolve("paper-global.yml"), "proxies: {velocity: {secret: ''}}");
    assertNull(read(null));
    Files.writeString(folder.resolve("network.key"), " \n");
    assertNull(read("from-environment"), "a file that is there is meant");
  }

  @Test
  void aFileThatCannotBeReadIsNamedWithoutWhatIsInIt() throws IOException {
    var logged = new ArrayList<String>();
    var handler =
        new Handler() {
          @Override
          public void publish(LogRecord entry) {
            logged.add(entry.getMessage() + entry.getThrown());
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    Bukkit.getLogger().addHandler(handler);
    try {
      Files.writeString(
          folder.resolve("paper-global.yml"), "proxies: {velocity: {secret: \"TOPSECRET\"x}}");
      var broken = assertThrows(IOException.class, () -> read(null));
      assertTrue(broken.getMessage().contains("paper-global.yml"), broken::getMessage);
      assertFalse(broken.getMessage().contains("TOPSECRET"), broken::getMessage);
      assertNull(broken.getCause());
      assertEquals(List.of(), logged);

      Files.createDirectory(folder.resolve("network.key"));
      var folderInstead = assertThrows(IOException.class, () -> read(null));
      assertTrue(folderInstead.getMessage().contains("network.key"), folderInstead::getMessage);
    } finally {
      Bukkit.getLogger().removeHandler(handler);
    }
  }
}

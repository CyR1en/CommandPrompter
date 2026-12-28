package dev.cyr1en.promptpaper.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.cyr1en.promptnetwork.Link;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NetworkKeyTest {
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
}

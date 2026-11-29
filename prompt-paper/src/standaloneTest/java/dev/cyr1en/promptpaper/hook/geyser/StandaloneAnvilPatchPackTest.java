package dev.cyr1en.promptpaper.hook.geyser;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StandaloneAnvilPatchPackTest {
  @TempDir Path directory;

  @Test
  void truncatedPackFromAnInterruptedWriteIsReplaced() throws Exception {
    byte[] pack = "complete resource pack".getBytes(StandardCharsets.UTF_8);
    Path first = StandaloneAnvilPatch.writePack(directory, pack);
    assertArrayEquals(pack, Files.readAllBytes(first));

    Files.write(first, new byte[] {pack[0], pack[1]});
    Path second = StandaloneAnvilPatch.writePack(directory, pack);

    assertEquals(first, second);
    assertArrayEquals(pack, Files.readAllBytes(second));
    try (var files = Files.list(directory)) {
      assertEquals(1, files.count(), "no temporary file may be left behind");
    }
  }

  @Test
  void matchingPackIsReusedWithoutRewriting() throws Exception {
    byte[] pack = "complete resource pack".getBytes(StandardCharsets.UTF_8);
    Path first = StandaloneAnvilPatch.writePack(directory, pack);
    Files.setLastModifiedTime(first, java.nio.file.attribute.FileTime.fromMillis(0));

    Path second = StandaloneAnvilPatch.writePack(directory, pack);

    assertEquals(java.nio.file.attribute.FileTime.fromMillis(0), Files.getLastModifiedTime(second));
  }
}

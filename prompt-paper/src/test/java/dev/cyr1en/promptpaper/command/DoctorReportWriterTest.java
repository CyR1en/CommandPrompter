package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DoctorReportWriterTest {
  @TempDir Path root;

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void replacementCannotRedirectRetriesOrProduceAFalseSaveConfirmation(boolean useLink)
      throws Exception {
    var folder = Files.createDirectory(root.resolve("plugin"));
    var moved = root.resolve("original");
    var outside = useLink ? Files.createDirectory(root.resolve("outside")) : folder;
    var target = root.resolve("link-target");
    try (var parent = Files.newDirectoryStream(root)) {
      assumeTrue(parent instanceof SecureDirectoryStream<?>, "Requires directory-relative access");
      var secure = (SecureDirectoryStream<Path>) parent;
      Files.createSymbolicLink(folder.resolve("doctor-42.json"), target);
      try (var pinned =
          secure.newDirectoryStream(folder.getFileName(), LinkOption.NOFOLLOW_LINKS)) {
        var writer = new DoctorReportWriter(folder, pinned);
        Files.move(folder, moved);
        if (useLink) Files.createSymbolicLink(folder, outside);
        else Files.createDirectory(folder);
        assertThrows(IOException.class, () -> writer.write(report(5), 42));
      }
    }
    assertEquals(target, Files.readSymbolicLink(moved.resolve("doctor-42.json")));
    assertFalse(Files.exists(target));
    assertEquals(5, sessions(moved.resolve("doctor-42-1.json")));
    try (var files = Files.list(outside)) {
      assertTrue(files.findAny().isEmpty());
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void childClosesBeforeParentAndPreservesTheOriginalFailure() throws Exception {
    var folder = root.resolve("plugin");
    SecureDirectoryStream<Path> parent = mock(SecureDirectoryStream.class);
    SecureDirectoryStream<Path> child = mock(SecureDirectoryStream.class);
    var view = mock(BasicFileAttributeView.class);
    var readFailure = new IOException("read");
    var closeFailure = new IOException("close");
    when(parent.newDirectoryStream(folder.getFileName(), LinkOption.NOFOLLOW_LINKS))
        .thenReturn(child);
    when(child.getFileAttributeView(BasicFileAttributeView.class)).thenReturn(view);
    when(view.readAttributes()).thenThrow(readFailure);
    doThrow(closeFailure).when(parent).close();
    var report = report(3);
    try (var files = mockStatic(Files.class)) {
      files.when(() -> Files.newDirectoryStream(root)).thenReturn(parent);
      var failure = assertThrows(IOException.class, () -> report.export(folder));
      assertSame(readFailure, failure);
      assertArrayEquals(new Throwable[] {closeFailure}, failure.getSuppressed());
    }
    var order = inOrder(child, parent);
    order.verify(child).close();
    order.verify(parent).close();
  }

  @Test
  void concurrentExportsInTheSameMillisecondKeepBothSnapshots() throws Exception {
    var start = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first = pool.submit(() -> exportTogether(start, 3));
      var second = pool.submit(() -> exportTogether(start, 7));
      var a = first.get();
      var b = second.get();
      assertEquals(Set.of("doctor-42.json", "doctor-42-1.json"), Set.of(a, b));
      assertEquals(3, sessions(root.resolve(a)));
      assertEquals(7, sessions(root.resolve(b)));
    }
  }

  private String exportTogether(CyclicBarrier start, int sessions) throws Exception {
    start.await(30, TimeUnit.SECONDS);
    return DoctorReportWriter.export(root, report(sessions), 42);
  }

  @Test
  void exhaustingAllNamesFailsWithoutOverwritingExistingFiles() throws Exception {
    for (int i = 0; i < DoctorReportWriter.MAX_ATTEMPTS; i++) {
      var name = i == 0 ? "doctor-42.json" : "doctor-42-" + i + ".json";
      Files.writeString(root.resolve(name), "keep");
    }
    assertThrows(IOException.class, () -> DoctorReportWriter.export(root, report(9), 42));
    try (var files = Files.list(root)) {
      var reports = files.toList();
      assertEquals(DoctorReportWriter.MAX_ATTEMPTS, reports.size());
      for (var file : reports) assertEquals("keep", Files.readString(file));
    }
  }

  @Test
  void portableFilesystemStillCreatesANewReportAndPreservesCollisions() throws Exception {
    try (var zip =
        FileSystems.newFileSystem(root.resolve("portable.zip"), Map.of("create", "true"))) {
      var folder = Files.createDirectory(zip.getPath("/plugin"));
      try (var parent = Files.newDirectoryStream(folder.getParent())) {
        assertFalse(parent instanceof SecureDirectoryStream<?>);
      }
      Files.writeString(folder.resolve("doctor-42.json"), "keep");
      assertEquals("doctor-42-1.json", DoctorReportWriter.export(folder, report(2), 42));
      assertEquals("keep", Files.readString(folder.resolve("doctor-42.json")));
      assertEquals(2, sessions(folder.resolve("doctor-42-1.json")));
    }
  }

  private static DoctorReport report(int sessions) {
    return new DoctorReport(
        "3.4.0",
        "26.1.2",
        74,
        null,
        List.of(),
        false,
        DoctorReport.BedrockForms.DISABLED,
        sessions,
        0,
        null,
        null,
        DoctorReport.Validation.INCOMPLETE,
        null);
  }

  private static int sessions(Path file) throws IOException {
    return JsonParser.parseString(Files.readString(file))
        .getAsJsonObject()
        .get("activeSessions")
        .getAsInt();
  }
}

package dev.cyr1en.promptpaper.command;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.Set;

/** Opens the plugin data folder once for an export, including any filename retries. */
final class DoctorReportWriter {
  private static final Gson JSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();
  static final int MAX_ATTEMPTS = 32;

  private final Path folder;
  private final SecureDirectoryStream<Path> directory;
  private final Object folderKey;

  static String export(Path dataFolder, DoctorReport report, long timestamp) throws IOException {
    var folder = dataFolder.toAbsolutePath().normalize();
    if (folder.getParent() == null) throw new IOException("Missing plugin directory parent");
    // The server's plugins directory is trusted. Close its child first, even on failure.
    try (var parent = Files.newDirectoryStream(folder.getParent());
        var directory =
            parent instanceof SecureDirectoryStream<Path> secure
                ? secure.newDirectoryStream(folder.getFileName(), NOFOLLOW_LINKS)
                : null) {
      return new DoctorReportWriter(folder, directory).write(report, timestamp);
    }
  }

  DoctorReportWriter(Path folder, SecureDirectoryStream<Path> directory) throws IOException {
    this.folder = folder;
    this.directory = directory;
    folderKey =
        directory == null
            ? readFolderKey()
            : directory
                .getFileAttributeView(BasicFileAttributeView.class)
                .readAttributes()
                .fileKey();
  }

  String write(DoctorReport report, long timestamp) throws IOException {
    var contents = JSON.toJson(report) + "\n";
    var base = "doctor-" + timestamp;
    for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
      var name = base + (attempt == 0 ? "" : "-" + attempt) + ".json";
      SeekableByteChannel file;
      try {
        file = create(name);
      } catch (FileAlreadyExistsException collision) {
        continue;
      }
      try (file;
          var writer = Channels.newWriter(file, StandardCharsets.UTF_8)) {
        if (directory == null) checkFolder();
        writer.write(contents);
      }
      // A pinned directory can be renamed while the file is open. Only report a confirmed save.
      checkFolder();
      return name;
    }
    throw new IOException("No unused doctor report filename");
  }

  private SeekableByteChannel create(String name) throws IOException {
    if (directory != null) {
      var relative = folder.getFileSystem().getPath(name);
      return directory.newByteChannel(relative, Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS));
    }
    // Portable path-based access cannot pin a directory. Check both sides of the exclusive open.
    checkFolder();
    return Files.newByteChannel(folder.resolve(name), CREATE_NEW, WRITE);
  }

  private void checkFolder() throws IOException {
    if (!Objects.equals(folderKey, readFolderKey())) throw new IOException("Data folder changed");
  }

  private Object readFolderKey() throws IOException {
    var attributes = Files.readAttributes(folder, BasicFileAttributes.class, NOFOLLOW_LINKS);
    if (!attributes.isDirectory()) throw new IOException("Plugin data directory unavailable");
    return attributes.fileKey();
  }
}

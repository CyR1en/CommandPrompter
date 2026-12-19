package dev.cyr1en.promptpaper;

import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;
import io.papermc.paper.plugin.loader.library.ClassPathLibrary;
import io.papermc.paper.plugin.loader.library.LibraryStore;
import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.repository.RemoteRepository;

/**
 * Adds the JavaScript engine to the plugin's classpath when {@code prompt-config.yml} has a {@code
 * JS-Expression} validator. The server downloads it from Maven Central once and keeps it in its
 * {@code libraries} folder. Without such a validator nothing is downloaded or loaded.
 */
public final class CommandPrompterLoader implements PluginLoader {

  @Override
  public void classloader(PluginClasspathBuilder builder) {
    var context = builder.getContext();
    if (!declaresJsValidator(context.getDataDirectory().resolve("prompt-config.yml"))) return;
    builder.addLibrary(optional(CommandPrompterLoader::registerScriptEngine, context.getLogger()));
  }

  /** Adds the engine and everything it depends on. */
  private static void registerScriptEngine(LibraryStore store) {
    var resolver = new MavenLibraryResolver();
    resolver.addRepository(
        new RemoteRepository.Builder(
                "central", "default", MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR)
            .build());
    resolver.addDependency(
        new Dependency(new DefaultArtifact("org.openjdk.nashorn:nashorn-core:15.4"), null));
    resolver.register(store);
  }

  /**
   * Wraps a library so that its failure is logged and costs only the engine. The server refuses the
   * whole plugin when registering a library throws.
   */
  static ClassPathLibrary optional(ClassPathLibrary library, ComponentLogger logger) {
    return store -> {
      try {
        library.register(store);
      } catch (Exception | LinkageError e) {
        logger.warn(
            "The JavaScript engine could not be fetched, so JS validators will not work. Everything"
                + " else will. {}",
            rootCause(e).toString());
      }
    };
  }

  /**
   * Returns whether a line that is not a comment mentions {@code JS-Expression}. The key in a
   * comment at the end of a line counts too, which costs at most a download nobody needs.
   */
  static boolean declaresJsValidator(Path config) {
    if (!Files.isRegularFile(config)) return false;
    try (var lines = Files.lines(config)) {
      return lines
          .map(String::strip)
          .anyMatch(line -> !line.startsWith("#") && line.contains("JS-Expression"));
    } catch (IOException | UncheckedIOException unreadable) {
      return false;
    }
  }

  private static Throwable rootCause(Throwable failure) {
    var cause = failure;
    while (cause.getCause() != null) cause = cause.getCause();
    return cause;
  }
}

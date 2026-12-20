package dev.cyr1en.promptpaper;

import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;
import io.papermc.paper.plugin.loader.library.ClassPathLibrary;
import io.papermc.paper.plugin.loader.library.LibraryStore;
import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.repository.RemoteRepository;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Adds the JavaScript engine to the plugin's classpath when {@code prompt-config.yml} has a {@code
 * JS-Expression} validator. The server downloads it from Maven Central once and keeps it in its
 * {@code libraries} folder. Without such a validator nothing is downloaded or loaded.
 */
public final class CommandPrompterLoader implements PluginLoader {

  /** The engine the server fetches. The build file gives the tests the same version. */
  static final String SCRIPT_ENGINE = "org.openjdk.nashorn:nashorn-core:15.4";

  /** How long a server start waits for the engine. */
  static final Duration FETCH_LIMIT = Duration.ofSeconds(30);

  private final ClassPathLibrary scriptEngine;
  private final Duration fetchLimit;

  /** The server creates the loader through this constructor. */
  public CommandPrompterLoader() {
    this(CommandPrompterLoader::registerScriptEngine, FETCH_LIMIT);
  }

  CommandPrompterLoader(ClassPathLibrary scriptEngine, Duration fetchLimit) {
    this.scriptEngine = scriptEngine;
    this.fetchLimit = fetchLimit;
  }

  @Override
  public void classloader(PluginClasspathBuilder builder) {
    var context = builder.getContext();
    if (!declaresJsValidator(context.getDataDirectory().resolve("prompt-config.yml"))) return;
    builder.addLibrary(optional(within(fetchLimit, scriptEngine), context.getLogger()));
  }

  /** Adds the engine and everything it depends on. */
  private static void registerScriptEngine(LibraryStore store) {
    var resolver = new MavenLibraryResolver();
    resolver.addRepository(
        new RemoteRepository.Builder(
                "central", "default", MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR)
            .build());
    resolver.addDependency(new Dependency(new DefaultArtifact(SCRIPT_ENGINE), null));
    resolver.register(store);
  }

  /**
   * Gives a library a limited time. The server registers libraries on its main thread while it
   * starts, and the resolver's own timeouts let a network that drops packets hold that up for
   * minutes. The library runs on a thread of its own. Past the limit the start goes on without it
   * and the thread is left to finish, so a slow download still reaches the {@code libraries} folder
   * for the next start. What it finds after the limit never reaches the server's store.
   */
  static ClassPathLibrary within(Duration limit, ClassPathLibrary library) {
    return store -> {
      var found = new CopyOnWriteArrayList<Path>();
      var fetch = new FutureTask<Void>(() -> library.register(found::add), null);
      var thread = new Thread(fetch, "CommandPrompter engine fetch");
      thread.setDaemon(true);
      thread.start();
      try {
        fetch.get(limit.toMillis(), TimeUnit.MILLISECONDS);
      } catch (ExecutionException e) {
        if (e.getCause() instanceof RuntimeException failure) throw failure;
        if (e.getCause() instanceof Error failure) throw failure;
        throw new IllegalStateException(e.getCause());
      } catch (TimeoutException e) {
        throw new IllegalStateException(
            new TimeoutException(
                "the download did not finish in " + limit.toSeconds() + " seconds"));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
      found.forEach(store::addLibrary);
    };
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
   * Returns whether {@code Input-Validation} in {@code config} has a section with both a non-blank
   * scalar {@code Alias} and a non-blank scalar {@code JS-Expression}. Parses YAML so quoted and
   * escaped keys such as {@code "JS\x2dExpression"} are recognised while comments, sections skipped
   * by {@code ValidatorSet}, and keys outside {@code Input-Validation} are ignored.
   */
  static boolean declaresJsValidator(Path config) {
    if (!Files.isRegularFile(config)) return false;
    try {
      var text = Files.readString(config, StandardCharsets.UTF_8);
      var loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
      if (!(loaded instanceof Map<?, ?> root)) return false;
      if (!(root.get("Input-Validation") instanceof Map<?, ?> sections)) return false;
      for (var section : sections.values()) {
        if (!(section instanceof Map<?, ?> entries)) continue;
        if (isNonBlankScalar(entries.get("Alias"))
            && isNonBlankScalar(entries.get("JS-Expression"))) {
          return true;
        }
      }
      return false;
    } catch (IOException | RuntimeException unreadable) {
      return false;
    }
  }

  private static boolean isNonBlankScalar(Object value) {
    return value != null
        && !(value instanceof Map<?, ?>)
        && !(value instanceof Iterable<?>)
        && !value.toString().isBlank();
  }

  private static Throwable rootCause(Throwable failure) {
    var cause = failure;
    while (cause.getCause() != null) cause = cause.getCause();
    return cause;
  }
}

package dev.cyr1en.promptpaper;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import io.papermc.paper.plugin.bootstrap.PluginProviderContext;
import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.library.ClassPathLibrary;
import io.papermc.paper.plugin.loader.library.LibraryLoadingException;
import io.papermc.paper.plugin.loader.library.LibraryStore;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.openjdk.nashorn.api.scripting.NashornScriptEngineFactory;

class CommandPrompterLoaderTest {

  private static final String JS_VALIDATOR =
      "Input-Validation:\n  Range:\n    Alias: range\n    JS-Expression: '%prompt_input% > 1'\n";

  @TempDir Path directory;

  private Path config(String text) throws IOException {
    return Files.writeString(directory.resolve("prompt-config.yml"), text);
  }

  private static boolean declares(Path config) {
    return CommandPrompterLoader.declaresJsValidator(config);
  }

  @Test
  void onlyDecodedJsExpressionKeysUnderInputValidationDeclareAJsValidator() throws IOException {
    assertFalse(declares(directory.resolve("missing.yml")));
    assertFalse(declares(directory));
    assertFalse(declares(config("")));
    assertFalse(declares(config("# JS-Expression: 'true'\n    # JS-Expression: 'true'\n")));
    assertFalse(declares(config("Alias: a # or use JS-Expression\n")));
    assertFalse(declares(config("Other:\n  Range:\n    JS-Expression: 'true'\n")));
    assertFalse(
        declares(config("Input-Validation:\n  Range:\n    Alias: range\n    JS-Expression: ''\n")));
    assertFalse(
        declares(config("Input-Validation:\n  Range:\n    Alias: range\n    JS-Expression:\n")));
    assertFalse(
        declares(
            config("Input-Validation:\n  Range:\n    Alias: range\n    JS-Expression: [a, b]\n")));
    assertFalse(declares(config("Input-Validation:\n  NoAlias:\n    JS-Expression: 'true'\n")));
    assertFalse(
        declares(
            config(
                "Input-Validation:\n  BlankAlias:\n    Alias: '   '\n    JS-Expression: 'true'\n")));
    assertFalse(
        declares(
            config("Input-Validation:\n  NullAlias:\n    Alias:\n    JS-Expression: 'true'\n")));
    assertFalse(
        declares(
            config(
                "Input-Validation:\n  ListAlias:\n    Alias: [a, b]\n    JS-Expression: 'true'\n")));
    assertFalse(declares(config("Input-Validation: [unclosed\n")));

    assertTrue(declares(config(JS_VALIDATOR)));
    assertTrue(declares(config("Input-Validation: {A: {Alias: a, 'JS-Expression': 'true'}}")));
    assertTrue(
        declares(
            config(
                "Input-Validation:\n  Range:\n    Alias: range\n"
                    + "    \"JS\\x2dExpression\": '%prompt_input% > 1'\n")));
    assertTrue(
        declares(
            config(
                "\"Input\\x2dValidation\":\n  Range:\n    Alias: range\n"
                    + "    \"JS\\u002dExpression\": '%prompt_input% > 1'\n")));
    assertTrue(
        declares(
            config(
                "defaults: &js\n  JS-Expression: 'true'\n"
                    + "Input-Validation:\n  Range:\n    <<: *js\n    Alias: range\n")));
  }

  @Test
  void aFileThatIsNotUtf8DeclaresNoJsValidator() throws IOException {
    var config = directory.resolve("prompt-config.yml");
    Files.write(
        config,
        new byte[] {
          'J', 'S', '-', 'E', 'x', 'p', 'r', 'e', 's', 's', 'i', 'o', 'n', (byte) 0xC3, '\n'
        });

    assertFalse(declares(config));
  }

  @Test
  void aNewInstallationDeclaresNoJsValidator() throws IOException {
    var plugin = mock(CommandPrompter.class);
    when(plugin.getDataFolder()).thenReturn(directory.toFile());
    when(plugin.getLogger()).thenReturn(Logger.getLogger("CommandPrompterPaper"));
    new PaperConfigLoader(plugin);

    var config = directory.resolve("prompt-config.yml");
    assertTrue(Files.readString(config).contains("JS-Expression"), "the comment explains it");
    assertFalse(declares(config));
  }

  @Test
  void theServerIsAskedForALibraryOnlyWhenAJsValidatorIsConfigured() throws IOException {
    var context = mock(PluginProviderContext.class);
    when(context.getDataDirectory()).thenReturn(directory);
    when(context.getLogger()).thenReturn(ComponentLogger.logger("CommandPrompterPaper"));
    var builder = mock(PluginClasspathBuilder.class);
    when(builder.getContext()).thenReturn(context);
    var loader = new CommandPrompterLoader();

    loader.classloader(builder);
    config("Input-Validation:\n  Digits:\n    Alias: is\n    Regex: '[0-9]+'\n");
    loader.classloader(builder);
    verify(builder, never()).addLibrary(any());

    config(JS_VALIDATOR);
    loader.classloader(builder);
    verify(builder, times(1)).addLibrary(any());
  }

  /** The library the loader hands to the server for a configuration with a JS validator. */
  private ClassPathLibrary handedToTheServer(
      ClassPathLibrary scriptEngine, Duration limit, ComponentLogger logger) throws IOException {
    config(JS_VALIDATOR);
    var context = mock(PluginProviderContext.class);
    when(context.getDataDirectory()).thenReturn(directory);
    when(context.getLogger()).thenReturn(logger);
    var builder = mock(PluginClasspathBuilder.class);
    when(builder.getContext()).thenReturn(context);
    new CommandPrompterLoader(scriptEngine, limit).classloader(builder);
    var handed = ArgumentCaptor.forClass(ClassPathLibrary.class);
    verify(builder).addLibrary(handed.capture());
    return handed.getValue();
  }

  private static List<Object> reasonsWarnedOn(ComponentLogger logger) {
    var reasons = new ArrayList<Object>();
    org.mockito.Mockito.doAnswer(call -> reasons.add(call.getArgument(1)))
        .when(logger)
        .warn(anyString(), any(Object.class));
    return reasons;
  }

  @Test
  void anEngineFetchedInTimeReachesTheServer() throws IOException {
    var logger = mock(ComponentLogger.class);
    var reasons = reasonsWarnedOn(logger);
    var engine = Path.of("libraries/engine.jar");
    var store = mock(LibraryStore.class);

    handedToTheServer(found -> found.addLibrary(engine), Duration.ofSeconds(30), logger)
        .register(store);

    verify(store).addLibrary(engine);
    assertEquals(List.of(), reasons);
  }

  @Test
  void anEngineFetchThatFailsCostsOnlyTheEngine() throws IOException {
    var logger = mock(ComponentLogger.class);
    var reasons = reasonsWarnedOn(logger);
    var store = mock(LibraryStore.class);
    ClassPathLibrary unreachable =
        found -> {
          throw new LibraryLoadingException(
              "Error resolving libraries", new IOException("no route to the repository"));
        };

    var handed = handedToTheServer(unreachable, Duration.ofSeconds(30), logger);

    assertDoesNotThrow(() -> handed.register(store));
    assertEquals(1, reasons.size());
    assertTrue(reasons.getFirst().toString().contains("no route to the repository"));
    verifyNoInteractions(store);
  }

  @Test
  void anEngineFetchThatNeverAnswersHoldsTheStartOnlyForTheLimit() throws Exception {
    var logger = mock(ComponentLogger.class);
    var reasons = reasonsWarnedOn(logger);
    var store = mock(LibraryStore.class);
    var answer = new CountDownLatch(1);
    var finishedLate = new CountDownLatch(1);
    ClassPathLibrary silent =
        found -> {
          try {
            answer.await();
          } catch (InterruptedException e) {
            throw new IllegalStateException(e);
          }
          found.addLibrary(Path.of("libraries/engine.jar"));
          finishedLate.countDown();
        };

    var handed = handedToTheServer(silent, Duration.ofMillis(100), logger);
    assertTimeoutPreemptively(Duration.ofSeconds(10), () -> handed.register(store));

    assertEquals(1, reasons.size());
    assertTrue(reasons.getFirst().toString().contains("did not finish"), reasons::toString);

    answer.countDown();
    assertTrue(finishedLate.await(10, TimeUnit.SECONDS), "the fetch goes on in the background");
    verifyNoInteractions(store);
  }

  @Test
  void theServerFetchesTheEngineVersionTheTestsRunOn() throws URISyntaxException {
    var testedJar =
        Path.of(
                NashornScriptEngineFactory.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .getFileName()
            .toString();
    var coordinates = CommandPrompterLoader.SCRIPT_ENGINE.split(":");

    assertEquals(coordinates[1] + "-" + coordinates[2] + ".jar", testedJar);
  }

  @Test
  void aLibraryThatFailsInAnyWayIsLoggedOnceAndDoesNotReachTheServer() {
    var failures =
        List.<ClassPathLibrary>of(
            store -> {
              throw new LibraryLoadingException(
                  "Error resolving libraries", new IOException("no route to the repository"));
            },
            store -> {
              throw new IllegalStateException("no route to the repository");
            },
            store -> {
              throw new NoClassDefFoundError("no route to the repository");
            });
    for (var failure : failures) {
      var logger = mock(ComponentLogger.class);
      var reasons = new ArrayList<Object>();
      org.mockito.Mockito.doAnswer(call -> reasons.add(call.getArgument(1)))
          .when(logger)
          .warn(anyString(), any(Object.class));

      assertDoesNotThrow(
          () -> CommandPrompterLoader.optional(failure, logger).register(mock(LibraryStore.class)));

      assertEquals(1, reasons.size());
      assertTrue(reasons.getFirst().toString().contains("no route to the repository"));
    }
  }
}

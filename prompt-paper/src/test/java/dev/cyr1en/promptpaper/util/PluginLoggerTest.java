package dev.cyr1en.promptpaper.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PluginLoggerTest {

  private ComponentLogger componentLogger;
  private PluginLogger logger;

  @BeforeEach
  void setUp() {
    componentLogger = mock(ComponentLogger.class);
    logger = new PluginLogger(null, componentLogger);
  }

  private Component capturedWarn() {
    var captor = ArgumentCaptor.forClass(Component.class);
    verify(componentLogger).warn(captor.capture());
    return captor.getValue();
  }

  private Component capturedInfo() {
    var captor = ArgumentCaptor.forClass(Component.class);
    verify(componentLogger).info(captor.capture());
    return captor.getValue();
  }

  private static String plain(Component component) {
    return PlainTextComponentSerializer.plainText().serialize(component);
  }

  @Test
  void concatenatedTextWithHugeFormatWidthIsLoggedLiterally() {
    var payload = "Gate preset ID contains invalid characters: %2147483647s x";
    assertTimeoutPreemptively(Duration.ofSeconds(5), () -> logger.warn("Parse failed: " + payload));
    assertEquals("[CommandPrompter] >> Parse failed: " + payload, plain(capturedWarn()));
  }

  @Test
  void concatenatedTextIsNotParsedAsMiniMessage() {
    logger.info("Raw tag: <newline><red>x</red> <lang:foo>");
    assertEquals(
        "[CommandPrompter] >> Raw tag: <newline><red>x</red> <lang:foo>", plain(capturedInfo()));
  }

  @Test
  void lineBreaksInConcatenatedTextCannotForgeConsoleLines() {
    logger.warn("Player text: x %n[12:00:00 INFO]: fake\n[12:00:01 INFO]: fake2\r\u2028\u001B[31m");
    var text = plain(capturedWarn());
    assertFalse(text.contains("\n"), text);
    assertFalse(text.contains("\r"), text);
    assertFalse(text.contains("\u2028"), text);
    assertFalse(text.contains("\u001B"), text);
    assertTrue(
        text.contains("x %n[12:00:00 INFO]: fake\\n[12:00:01 INFO]: fake2\\r\\u2028\\u001B[31m"),
        text);
  }

  @Test
  void templateArgumentsAreFormattedAndInsertedAsPlainText() {
    logger.warn(
        "Truncated for player %s (length: %d, max: %d)", "<red>%n%2147483647s\nX", 2000, 1024);
    assertEquals(
        "[CommandPrompter] >> Truncated for player <red>%n%2147483647s\\nX (length: 2000, max: 1024)",
        plain(capturedWarn()));
  }

  @Test
  void templateMarkupIsRenderedAndArgumentsInheritItsStyle() {
    logger.info("Loaded presets: <green>%s prompts</green>, %s %%", 3, "<gold>");
    var component = capturedInfo();
    assertEquals("[CommandPrompter] >> Loaded presets: 3 prompts, <gold> %", plain(component));
    var body = component.children().getLast();
    assertEquals(
        "Loaded presets: <green>3 prompts</green>, \\<gold> %",
        net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().serialize(body));
  }

  @Test
  void explicitIndexesAndMissingArgumentsAreHandled() {
    logger.info("%2$s-%1$s %s %s", "a", "b");
    assertEquals("[CommandPrompter] >> b-a a b", plain(capturedInfo()));
  }

  @Test
  void tooFewArgumentsRenderNull() {
    logger.info("%s and %s", "one");
    assertEquals("[CommandPrompter] >> one and null", plain(capturedInfo()));
  }

  @Test
  void mismatchedConversionFallsBackToArgumentText() {
    logger.info("count=%d", "not-a-number");
    assertEquals("[CommandPrompter] >> count=not-a-number", plain(capturedInfo()));
  }
}

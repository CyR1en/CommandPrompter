package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptui.ScreenResult;
import io.papermc.paper.math.Position;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.block.Sign;
import org.bukkit.block.TileState;
import org.bukkit.block.sign.Side;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SignPromptScreenTest extends MockBukkitTest {

  /** Records the lines of the sign it is shown, and may refuse to open the editor. */
  private final class SignPlayer extends TestPlayerMock {
    private List<String> shownLines;
    private RuntimeException refusal;

    private SignPlayer() {
      super(SignPromptScreenTest.this.server, "Signer");
      SignPromptScreenTest.this.server.addPlayer(this);
    }

    @Override
    public void sendBlockUpdate(Location location, TileState state) {
      shownLines =
          ((Sign) state)
              .getSide(Side.FRONT).lines().stream()
                  .map(PlainTextComponentSerializer.plainText()::serialize)
                  .toList();
    }

    @Override
    public void openVirtualSign(Position position, Side side) {
      if (refusal != null) throw refusal;
    }
  }

  @BeforeEach
  void setUpSign() {
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.inputFieldLocation()).thenReturn("bottom");
    lenient().when(promptConfig.signMaterial()).thenReturn("OAK_SIGN");
  }

  @Test
  void constructorStoresValues() {
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Enter:", java.util.List.of(), true));
    assertNotNull(screen);
    assertFalse(screen.isOpen());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  void defaultLinesFollowTheInlineFlagNotTheIdPrefix(boolean inline) {
    var player = new SignPlayer();

    new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign",
                "inline-looking",
                "Enter:",
                List.of("Preset line"),
                true,
                null,
                null,
                inline))
        .open();

    assertEquals(!inline, player.shownLines.contains("Preset line"));
  }

  @Test
  void signThatFailsToOpenIsReplacedByChatAndItsAnswerCounts() {
    var player = new SignPlayer();
    player.refusal = new IllegalStateException("no editor");
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "First:{br}Last:", List.of(), true));
    var result = new AtomicReference<ScreenResult>();
    screen.onResult(result::set);

    screen.open();

    assertTrue(screen.isOpen());
    var chat = assertInstanceOf(ChatPromptScreen.class, screen.wrapped);
    chat.handleInput("Ada Lovelace");
    assertEquals("Ada Lovelace", result.get().answer(), "chat text has no labels to read");
  }

  @Test
  void handleResultWithAnswerFiresCallback() {
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Enter value", java.util.List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer("myAnswer"));
    assertNotNull(resultRef.get());
    assertEquals("myAnswer", resultRef.get().answer());
  }

  @Test
  void handleResultWithoutSanitizePreservesColorCodes() {
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Enter value", java.util.List.of(), false));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer("§cHello"));
    assertNotNull(resultRef.get());
    assertEquals("§cHello", resultRef.get().answer());
    assertFalse(resultRef.get().cancelled());
  }

  @Test
  void handleResultWithCancelFiresCallback() {
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Enter value", java.util.List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.cancel());
    assertNotNull(resultRef.get());
    assertTrue(resultRef.get().cancelled());
  }

  @Test
  void handleResultWithCancelKeywordReturnsCancel() {
    var player = createPlayer();
    when(config.cancelKeyword()).thenReturn("cancel");
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Enter value", java.util.List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer("cancel"));
    assertNotNull(resultRef.get());
    assertTrue(resultRef.get().cancelled());
  }

  @Test
  void handleResultWithoutOpenIsNoop() {
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Enter value", java.util.List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);

    screen.handleResult(ScreenResult.answer("value"));
    assertNull(resultRef.get());
  }

  @Test
  void multiArgKeepsAllFourEditableLabels() {
    var player = new SignPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "name:{br}age:{br}email:{br}city:", List.of(), true));
    var result = new AtomicReference<ScreenResult>();
    screen.onResult(result::set);

    screen.open();
    assertEquals(List.of("name:", "age:", "email:", "city:"), player.shownLines);
    screen.handleResult(ScreenResult.answer("name:John\nage:30\nemail:john@test.com\ncity:Denver"));
    assertEquals("John 30 john@test.com Denver", result.get().answer());
  }

  @Test
  void handleResultWithMultiArgExtractsValues() {
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "name:{br}age:{br}email:", java.util.List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    var multiLine = "name:John\nage:30\nemail:john@test.com\n";
    screen.handleResult(ScreenResult.answer(multiLine));
    assertNotNull(resultRef.get());
    assertEquals("John 30 john@test.com", resultRef.get().answer());
  }

  @Test
  void handleResultNonMultiArgPreservesInput() {
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Enter value{br}Confirm", java.util.List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer("hello"));
    assertNotNull(resultRef.get());
    assertEquals("hello", resultRef.get().answer());
  }

  @Test
  void arrangeLinesHandlesAllLocations() {
    String[] parts = new String[] {"Prompt 1", "Prompt 2", "Prompt 3"};

    // top location
    assertArrayEquals(
        new String[] {"", "Prompt 1", "", ""}, SignPromptScreen.arrangeLines(parts, 1, "top"));
    assertArrayEquals(
        new String[] {"", "Prompt 1", "Prompt 2", ""},
        SignPromptScreen.arrangeLines(parts, 2, "top"));
    assertArrayEquals(
        new String[] {"", "Prompt 1", "Prompt 2", "Prompt 3"},
        SignPromptScreen.arrangeLines(parts, 3, "top"));

    // top-aggregate location
    assertArrayEquals(
        new String[] {"", "", "", "Prompt 1"},
        SignPromptScreen.arrangeLines(parts, 1, "top-aggregate"));
    assertArrayEquals(
        new String[] {"", "", "Prompt 1", "Prompt 2"},
        SignPromptScreen.arrangeLines(parts, 2, "top-aggregate"));
    assertArrayEquals(
        new String[] {"", "Prompt 1", "Prompt 2", "Prompt 3"},
        SignPromptScreen.arrangeLines(parts, 3, "top-aggregate"));

    // bottom location
    assertArrayEquals(
        new String[] {"Prompt 1", "", "", ""}, SignPromptScreen.arrangeLines(parts, 1, "bottom"));
    assertArrayEquals(
        new String[] {"Prompt 1", "Prompt 2", "", ""},
        SignPromptScreen.arrangeLines(parts, 2, "bottom"));
    assertArrayEquals(
        new String[] {"Prompt 1", "Prompt 2", "Prompt 3", ""},
        SignPromptScreen.arrangeLines(parts, 3, "bottom"));

    // bottom-aggregate location
    assertArrayEquals(
        new String[] {"Prompt 1", "", "", ""},
        SignPromptScreen.arrangeLines(parts, 1, "bottom-aggregate"));
    assertArrayEquals(
        new String[] {"Prompt 1", "Prompt 2", "", ""},
        SignPromptScreen.arrangeLines(parts, 2, "bottom-aggregate"));
    assertArrayEquals(
        new String[] {"Prompt 1", "Prompt 2", "Prompt 3", ""},
        SignPromptScreen.arrangeLines(parts, 3, "bottom-aggregate"));

    // fallback default location
    assertArrayEquals(
        new String[] {"Prompt 1", "", "", ""}, SignPromptScreen.arrangeLines(parts, 1, null));
  }

  @Test
  void handleResultTopExtractsFirstLine() {
    when(promptConfig.inputFieldLocation()).thenReturn("top");
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Enter value", java.util.List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer("myInput\nEnter value\n\n"));
    assertNotNull(resultRef.get());
    assertEquals("myInput", resultRef.get().answer());
  }

  @Test
  void handleResultBottomExtractsFourthLine() {
    when(promptConfig.inputFieldLocation()).thenReturn("bottom");
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Enter value{br}Confirm", java.util.List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer("Enter value\nConfirm\n\nmyInput"));
    assertNotNull(resultRef.get());
    assertEquals("myInput", resultRef.get().answer());
  }

  @Test
  void handleResultTopAggregateExtractsNonPromptLines() {
    when(promptConfig.inputFieldLocation()).thenReturn("top-aggregate");
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Prompt 1{br}Prompt 2", java.util.List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer("first\nsecond\nPrompt 1\nPrompt 2"));
    assertNotNull(resultRef.get());
    assertEquals("first second", resultRef.get().answer());
  }

  @Test
  void handleResultBottomAggregateExtractsNonPromptLines() {
    when(promptConfig.inputFieldLocation()).thenReturn("bottom-aggregate");
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Prompt 1", java.util.List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer("Prompt 1\nfirst\nsecond\nthird"));
    assertNotNull(resultRef.get());
    assertEquals("first second third", resultRef.get().answer());
  }

  @Test
  void handleResultPresetWithDefaultLinesFiltersPromptLines() {
    var player = createPlayer();
    var preset =
        new dev.cyr1en.promptpaper.preset.SignPrompt(
            "sign", "preset-sign", "Enter value", List.of("Line 1", "Line 2", "", ""), true);
    var screen = new SignPromptScreen(plugin, player, preset);
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer("Line 1\nLine 2\ncustom1\ncustom2"));
    assertNotNull(resultRef.get());
    assertEquals("custom1 custom2", resultRef.get().answer());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"Player:\nAmount: 100\n\n", "Player:\nAmount:\n\n", "Amount: 100\n\n\n"})
  void multiArgWithABlankOrMissingFieldIsABlankInput(String typed) {
    var player = createPlayer();
    var screen =
        new SignPromptScreen(
            plugin,
            player,
            new dev.cyr1en.promptpaper.preset.SignPrompt(
                "sign", "inline-test", "Player:{br}Amount:", List.of(), true));
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer(typed));

    assertTrue(resultRef.get().cancelled(), "a shifted answer must never be submitted");
    assertEquals(dev.cyr1en.promptcore.CancelReason.BLANK_INPUT, resultRef.get().cancelReason());
  }

  @Test
  void presetDefaultLinesWithALabelledPromptTextReadTheTypedLine() {
    var player = createPlayer();
    var preset =
        new dev.cyr1en.promptpaper.preset.SignPrompt(
            "sign", "pin_prompt", "PIN:", List.of("^^^^^^^", "Enter PIN", "=======", ""), true);
    var screen = new SignPromptScreen(plugin, player, preset);
    var resultRef = new AtomicReference<ScreenResult>();
    screen.onResult(resultRef::set);
    screen.open();

    screen.handleResult(ScreenResult.answer("^^^^^^^\nEnter PIN\n=======\n1234"));

    assertFalse(resultRef.get().cancelled());
    assertEquals("1234", resultRef.get().answer());
  }
}

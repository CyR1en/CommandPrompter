package dev.cyr1en.promptpaper.screen;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptcore.parser.CommandLineParser;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.CommandPrompterConfig;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

class ScreenAnswerValidatorTest extends MockBukkitTest {
  private static final NetworkNames NOBODY = new NetworkNames(CommandOrigin.SERVER, Set.of());

  private final CommandLineParser parser = new CommandLineParser();

  @Test
  void normalizationPrecedesLengthCheckAndUsesReloadedLimit() {
    var player = createPlayer();
    var validator = new ScreenAnswerValidator(plugin, new PromptEngine(plugin, scheduler));
    var tag = parser.parse("say <text>").promptTags().getFirst();
    when(config.maxAnswerLength()).thenReturn(3);
    var raw = "a\r\n\u0001b";

    assertEquals("a b", validator.validate(player, raw, tag, 0, false, NOBODY));

    var reloaded = mock(CommandPrompterConfig.class);
    when(reloaded.maxAnswerLength()).thenReturn(2);
    when(configLoader.getConfig()).thenReturn(reloaded);
    assertNull(validator.validate(player, raw, tag, 0, false, NOBODY));
  }

  @Test
  void aLineBreakCannotIntroduceAnotherDelegatedArgument() {
    var player = createPlayer();
    when(i18n.get("validation.delegated_single_argument", player))
        .thenReturn(Component.text("Single argument only."));
    var validator = new ScreenAnswerValidator(plugin, new PromptEngine(plugin, scheduler));
    var tag = parser.parse("say <text>").promptTags().getFirst();
    assertNull(validator.validate(player, "a\nb", tag, 0, true, NOBODY));
    assertEquals("Single argument only.", player.nextMessage());
  }

  @Test
  void breakDecisionUsesTheWholeCandidateBatchWithoutCommittingOrCancelling() {
    var player = createPlayer();
    var engine = new PromptEngine(plugin, scheduler);
    var validator = new ScreenAnswerValidator(plugin, engine);
    engine.intercept(player, "say <first> <d:text:Second && d:text:Third -breakIf:{0} equals {2}>");
    engine.submit(player, "same");
    var session = engine.getSession(player).orElseThrow();
    var tag = session.currentPrompt().orElseThrow();

    assertEquals(
        Optional.empty(), validator.breakReason(player, tag, List.of("same", "other"), Map.of()));
    assertEquals(
        Optional.of(CancelReason.MANUAL),
        validator.breakReason(player, tag, List.of("other", "same"), Map.of()));
    assertEquals(
        Optional.of(CancelReason.ERROR),
        validator.breakReason(player, tag, List.of("missing"), Map.of()));
    assertSame(session, engine.getSession(player).orElseThrow());
    assertEquals(List.of("same"), session.answers());
  }
}

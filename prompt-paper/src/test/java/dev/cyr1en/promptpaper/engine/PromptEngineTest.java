package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptcore.ParserConfig;
import dev.cyr1en.promptcore.logic.transform.MathMode;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateBindings;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import dev.cyr1en.promptpaper.execution.postaction.template.PapiReferenceResolver;
import dev.cyr1en.promptpaper.util.MiniMessageTagFilter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class PromptEngineTest extends MockBukkitTest {

  @Test
  void interceptWithPromptsReturnsParsedCommand() {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();
    var result = engine.intercept(player, "/cmd <name> please");
    assertTrue(result.isPresent());
    assertTrue(result.get().hasPrompts());
  }

  @Test
  void interceptWithoutPromptsReturnsEmpty() {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();
    var result = engine.intercept(player, "/cmd no prompts");
    assertFalse(result.isPresent());
  }

  @Test
  void submitWithoutSessionReturnsEmpty() {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();
    var result = engine.submit(player, "answer");
    assertTrue(result.isEmpty());
  }

  @Test
  void submitWithSinglePromptReturnsResult() {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();
    engine.intercept(player, "/cmd <test> please");
    var result = engine.submit(player, "myAnswer");
    assertTrue(result.isPresent());
    assertEquals("/cmd myAnswer please", result.get().assembledCommand());
  }

  @Test
  void submitWithMultiplePromptsReturnsEmptyUntilLast() {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();
    engine.intercept(player, "/cmd <first> and <second>");
    assertTrue(engine.submit(player, "one").isEmpty());
    assertTrue(engine.submit(player, "two").isPresent());
  }

  @Test
  void cancelRemovesActiveSession() {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();
    assertFalse(engine.hasActiveSession(player));
    assertTrue(engine.getSession(player).isEmpty());

    engine.intercept(player, "/cmd <test> please");
    assertTrue(engine.hasActiveSession(player));
    assertTrue(engine.getSession(player).isPresent());

    engine.cancel(player, CancelReason.MANUAL);
    assertFalse(engine.hasActiveSession(player));
    assertTrue(engine.getSession(player).isEmpty());
  }

  @Test
  void interceptWithEmptyStringCreatesNoSession() {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();
    var result = engine.intercept(player, "");
    assertFalse(result.isPresent());
  }

  @Test
  void interceptSkipsParseWhenEnablePermissionTrueAndPlayerLacksPromptPaperUse() {
    when(config.enablePermission()).thenReturn(true);
    var engine = new PromptEngine(plugin, scheduler);
    var player = mock(Player.class);
    var uuid = UUID.randomUUID();
    when(player.getUniqueId()).thenReturn(uuid);
    when(player.hasPermission("promptpaper.use")).thenReturn(false);

    var result = engine.intercept(player, "/cmd <name> please");

    assertTrue(result.isEmpty());
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void interceptProceedsWhenEnablePermissionTrueAndPlayerHasPromptPaperUse() {
    when(config.enablePermission()).thenReturn(true);
    var engine = new PromptEngine(plugin, scheduler);
    var player = mock(Player.class);
    var uuid = UUID.randomUUID();
    when(player.getUniqueId()).thenReturn(uuid);
    when(player.hasPermission("promptpaper.use")).thenReturn(true);

    var result = engine.intercept(player, "/cmd <name> please");

    assertTrue(result.isPresent());
    assertTrue(engine.hasActiveSession(player));
  }

  @Test
  void reloadGateRejectsSessionsUntilItIsReleased() {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();

    assertTrue(engine.beginReload());
    assertTrue(engine.isReloadInProgress());
    assertTrue(engine.intercept(player, "/cmd <name>").isEmpty());
    assertFalse(engine.hasActiveSession(player));

    engine.endReload();
    assertFalse(engine.isReloadInProgress());
    assertTrue(engine.intercept(player, "/cmd <name>").isPresent());
    assertTrue(engine.hasActiveSession(player));
  }

  /**
   * Issue #99 integration proof: the reload-gate feedback is sent directly to the player, so it
   * must be formatted with that player as the i18n context. The mocked i18n answers differently
   * depending on whether the player argument is supplied; the recipient must see the player-context
   * result.
   */
  @Test
  void reloadGateRejectionUsesPlayerContext() {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();
    when(i18n.get("prompt.error.reload_in_progress")).thenReturn(Component.text("context-free"));
    when(i18n.get(eq("prompt.error.reload_in_progress"), same(player)))
        .thenReturn(Component.text("context-aware"));

    assertTrue(engine.beginReload());
    assertTrue(engine.intercept(player, "/cmd <name>").isEmpty());

    assertEquals(
        "context-aware",
        player.nextMessage(),
        "the player must see the player-context formatted message");
    verify(i18n).get(eq("prompt.error.reload_in_progress"), same(player));
    engine.endReload();
  }

  /**
   * Issue #99: an active-session rejection message is sent directly to the player, so it must be
   * formatted with that player as the i18n context.
   */
  @Test
  void activeSessionRejectionUsesPlayerContext() {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();
    when(i18n.get("prompt.error.session_active")).thenReturn(Component.text("context-free"));
    when(i18n.get(eq("prompt.error.session_active"), same(player)))
        .thenReturn(Component.text("context-aware"));

    engine.intercept(player, "/cmd <first>");
    assertTrue(engine.hasActiveSession(player));

    assertTrue(engine.intercept(player, "/cmd <second>").isEmpty());

    assertEquals(
        "context-aware",
        player.nextMessage(),
        "the player must see the player-context formatted message");
    verify(i18n).get(eq("prompt.error.session_active"), same(player));
  }

  @Test
  void concurrentSubmitAndCancelCompleteAtMostOneTransition() throws Exception {
    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();
    engine.intercept(player, "/cmd <name>");

    var start = new CountDownLatch(1);
    var completed = new AtomicInteger();
    var submitter =
        new Thread(
            () -> {
              await(start);
              if (engine.submit(player, "value").isPresent()) completed.incrementAndGet();
            });
    var canceller =
        new Thread(
            () -> {
              await(start);
              engine.cancel(player, CancelReason.MANUAL);
            });
    submitter.start();
    canceller.start();
    start.countDown();
    submitter.join();
    canceller.join();

    assertTrue(completed.get() <= 1);
    assertFalse(engine.hasActiveSession(player));
  }

  @Test
  void customSyntaxDelimitersAndTemplatesWorkEndToEnd() {
    var customSyntax = new TemplateSyntax("[[", "]]", "|", "\\");
    var customParserConfig = new ParserConfig("{", "}", "\\");
    when(config.argumentRegex()).thenReturn("{.*?}");
    when(config.syntaxPromptOpen()).thenReturn("{");
    when(config.syntaxPromptClose()).thenReturn("}");
    when(config.syntaxTemplateOpen()).thenReturn("[[");
    when(config.syntaxTemplateClose()).thenReturn("]]");
    when(config.syntaxTransformSeparator()).thenReturn("|");
    when(config.syntaxTemplateEscape()).thenReturn("\\");
    when(config.ignoreMiniMessage()).thenReturn(true);
    when(config.parserConfig()).thenReturn(customParserConfig);
    when(config.templateSyntax()).thenReturn(customSyntax);

    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();

    assertNull(engine.getParser().getTagFilter());
    assertFalse(engine.intercept(player, "/cmd <name> please").isPresent());

    var intercepted = engine.intercept(player, "/test {Enter name} {!say [[0]]}");
    assertTrue(intercepted.isPresent());
    assertEquals(1, intercepted.get().promptCount());
    assertEquals(1, intercepted.get().postCmds().size());
    assertEquals("say [[0]]", intercepted.get().postCmds().getFirst().command());

    var bindings =
        ActionTemplateBindings.of(
            List.of("Alice"), player.getName(), PapiReferenceResolver.empty());
    var rendered =
        ActionTemplateCompiler.compile(
                "msg [[player|upper]] [[0|upper]]", customSyntax, ActionTrustLevel.UNTRUSTED_INLINE)
            .render(bindings, MathMode.LEGACY);
    assertTrue(rendered.isSuccess());
    assertEquals("msg " + player.getName().toUpperCase() + " ALICE", rendered.renderedText());
  }

  @Test
  void miniMessageFilterActiveOnlyForAngleBracketsAndUpdatedOnReload() {
    when(config.argumentRegex()).thenReturn("<.*?>");
    when(config.syntaxPromptOpen()).thenReturn("<");
    when(config.syntaxPromptClose()).thenReturn(">");
    when(config.ignoreMiniMessage()).thenReturn(true);
    when(config.parserConfig()).thenReturn(ParserConfig.ANGLE_BRACKETS);

    var engine = new PromptEngine(plugin, scheduler);
    assertInstanceOf(MiniMessageTagFilter.class, engine.getParser().getTagFilter());

    when(config.syntaxPromptOpen()).thenReturn("[");
    when(config.syntaxPromptClose()).thenReturn("]");
    when(config.parserConfig()).thenReturn(new ParserConfig("[", "]", "\\"));

    engine.reloadParser();
    assertNull(engine.getParser().getTagFilter());
  }

  @Test
  void invalidArgumentRegexFallsBackToAngleBrackets() {
    when(config.argumentRegex()).thenReturn("ab");
    when(config.ignoreMiniMessage()).thenReturn(false);

    var engine = new PromptEngine(plugin, scheduler);
    var player = createPlayer();

    assertTrue(engine.intercept(player, "/cmd <name> please").isPresent());
    engine.discard(player.getUniqueId());
    assertFalse(engine.intercept(player, "/cmd {name} please").isPresent());
  }

  @Test
  void reloadRetainsCurrentParserOnFailure() {
    when(config.syntaxPromptOpen()).thenReturn("<");
    when(config.syntaxPromptClose()).thenReturn(">");
    when(config.parserConfig()).thenReturn(ParserConfig.ANGLE_BRACKETS);

    var engine = new PromptEngine(plugin, scheduler);
    var initialParser = engine.getParser();
    assertEquals("<", initialParser.getConfig().opening());

    when(configLoader.getConfig()).thenReturn(null);
    engine.reloadParser();

    assertSame(initialParser, engine.getParser());
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}

package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.preset.ApprovalGateDefinition;
import dev.cyr1en.promptpaper.preset.ConditionalPostCommandDefinition;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.ExecutionPolicy;
import dev.cyr1en.promptpaper.preset.PostCommand;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.SelfApprovalPolicy;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * An answer that a console preset action inserts must be a single argument, whoever typed the
 * command; only the preset's own {@code allow_args} lifts that.
 */
class ConsoleAnswerRuleScreenTest extends MockBukkitTest {

  private PromptEngine engine;
  private ScreenManager screenManager;
  private PresetRegistry presetRegistry;
  private PlayerMock player;

  @BeforeEach
  void setUpScreenManager() {
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    lenient().when(promptConfig.sendCancelText()).thenReturn(false);
    lenient().when(promptConfig.responseListenerPriority()).thenReturn("LOWEST");
    presetRegistry = mock(PresetRegistry.class);
    when(plugin.getPresetRegistry()).thenReturn(presetRegistry);
    engine = new PromptEngine(plugin, scheduler);
    screenManager = new ScreenManager(plugin, engine, new PromptFactory(plugin), scheduler);
    player = createPlayer("Typist");
    when(i18n.get(eq("validation.delegated_single_argument"), same(player)))
        .thenReturn(Component.text("Single argument only."));
  }

  private void presets(
      Map<String, PostCommand> postCommands,
      Map<String, ApprovalGateDefinition> gates,
      Map<String, ConditionalPostCommandDefinition> conditionals) {
    var snapshot = new PresetSnapshot(Map.of(), postCommands, gates, conditionals, 1L);
    when(presetRegistry.getSnapshot()).thenReturn(snapshot);
  }

  private void gift(String command, ExecuteAs as, boolean allowArgs) {
    presets(
        Map.of(
            "gift",
            new PostCommand("gift", command, ExecutionPolicy.ON_COMPLETE, as, 0, allowArgs)),
        Map.of(),
        Map.of());
  }

  private List<String> answers() {
    return engine.getSession(player).orElseThrow().answers();
  }

  @ParameterizedTest
  @ValueSource(strings = {"@a", "@e[type=minecraft:player]", "Steve diamond_block 64", "&a"})
  void anAnswerForAConsolePresetIsRejectedUnlessItIsOneArgument(String answer) {
    gift("give {0} diamond 1", ExecuteAs.CONSOLE, false);
    screenManager.startSession(player, "anything <Who?> <Next?> <!@gift>");

    screenManager.handleChatInput(player, answer);

    assertEquals(List.of(), answers());
    verify(i18n).get(eq("validation.delegated_single_argument"), same(player));
  }

  @Test
  void aSingleArgumentForAConsolePresetIsAccepted() {
    gift("give {0} diamond 1", ExecuteAs.CONSOLE, false);
    screenManager.startSession(player, "anything <Who?> <Next?> <!@gift>");

    screenManager.handleChatInput(player, "Steve");

    assertEquals(List.of("Steve"), answers());
  }

  @Test
  void theTagsAllowArgsDoesNotLiftTheRule() {
    gift("give {0} diamond 1", ExecuteAs.CONSOLE, false);
    screenManager.startSession(player, "anything <Who? -allowargs> <Next?> <!@gift>");

    screenManager.handleChatInput(player, "@a");

    assertEquals(List.of(), answers());
    verify(i18n).get(eq("validation.delegated_single_argument"), same(player));
  }

  @Test
  void theTagsAllowArgsLiftsOnlyTheDelegatedRule() {
    gift("give {input:2} diamond 1", ExecuteAs.CONSOLE, false);
    screenManager.startDelegatedSession(
        player,
        "anything <Reason? -allowargs> <Who? -allowargs> <Next?> <!@gift>",
        ScreenManager.DispatchMode.CONSOLE,
        null);

    screenManager.handleChatInput(player, "free text reason");
    assertEquals(List.of("free text reason"), answers());

    screenManager.handleChatInput(player, "@a");
    assertEquals(List.of("free text reason"), answers());
    verify(i18n).get(eq("validation.delegated_single_argument"), same(player));
  }

  @Test
  void thePresetsAllowArgsLiftsTheRule() {
    gift("give {0} diamond 1", ExecuteAs.CONSOLE, true);
    screenManager.startSession(player, "anything <Who?> <Next?> <!@gift>");

    screenManager.handleChatInput(player, "@a");

    assertEquals(List.of("@a"), answers());
  }

  @Test
  void aPlayerPresetIsUnaffected() {
    gift("give {0} diamond 1", ExecuteAs.PLAYER, false);
    screenManager.startSession(player, "anything <Who?> <Next?> <!@gift>");

    screenManager.handleChatInput(player, "@a");

    assertEquals(List.of("@a"), answers());
  }

  @Test
  void onlyTheReferencedAnswerIsChecked() {
    gift("give {input:2} diamond 1", ExecuteAs.CONSOLE, false);
    screenManager.startSession(player, "anything <Reason?> <Who?> <Next?> <!@gift>");

    screenManager.handleChatInput(player, "free text reason");
    assertEquals(List.of("free text reason"), answers());

    screenManager.handleChatInput(player, "@a");
    assertEquals(List.of("free text reason"), answers());
    verify(i18n).get(eq("validation.delegated_single_argument"), same(player));
  }

  @Test
  void anOnCancelConsolePresetIsGuardedToo() {
    presets(
        Map.of(
            "refund",
            new PostCommand(
                "refund", "eco give {0} 5", ExecutionPolicy.ON_CANCEL, ExecuteAs.CONSOLE, 0)),
        Map.of(),
        Map.of());
    screenManager.startSession(player, "anything <Who?> <Next?> <!@refund>");

    screenManager.handleChatInput(player, "@a");

    assertEquals(List.of(), answers());
  }

  @Test
  void aConsoleBranchOfAConditionalPresetIsGuarded() {
    presets(
        Map.of(),
        Map.of(),
        Map.of(
            "cond",
            ConditionalPostCommandDefinition.compile(
                "cond",
                "{1} equals \"yes\"",
                ExecutionPolicy.ON_COMPLETE,
                null,
                TrustedPresetAction.of("give {0} diamond", ExecuteAs.CONSOLE))));
    screenManager.startSession(player, "anything <Who?> <Sure?> <!@cond>");

    screenManager.handleChatInput(player, "Steve diamond_block");

    assertEquals(List.of(), answers());
  }

  @Test
  void aConsoleOnDenyActionOfAGateIsGuarded() {
    presets(
        Map.of(),
        Map.of(
            "admin_gate",
            ApprovalGateDefinition.of(
                "admin_gate",
                "{player}",
                "Approve?",
                30,
                SelfApprovalPolicy.AUTO_APPROVE,
                TrustedPresetAction.of("kick {0}", ExecuteAs.CONSOLE))),
        Map.of());
    screenManager.startSession(player, "anything <Who?> <Next?> <!gate:@admin_gate>");

    screenManager.handleChatInput(player, "@a");

    assertEquals(List.of(), answers());
  }

  @Test
  void anAnswerNoConsoleActionReferencesIsUnchecked() {
    gift("give {player} diamond 1", ExecuteAs.CONSOLE, false);
    screenManager.startSession(player, "anything <Who?> <Next?> <!@gift>");

    screenManager.handleChatInput(player, "@a and more");

    assertEquals(List.of("@a and more"), answers());
    verify(i18n, never()).get(eq("validation.delegated_single_argument"), same(player));
  }
}

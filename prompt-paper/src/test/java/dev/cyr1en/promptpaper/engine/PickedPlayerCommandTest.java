package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.logic.transform.TemplateCompiler;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.coordinator.PreDispatchGateResult;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchOutcome;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionRegistry;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.network.PicksPlayer;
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
import dev.cyr1en.promptui.ScreenResult;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** {@code {N.uuid}} and {@code {N.server}}, from the click in PlayerUI to the command that runs. */
class PickedPlayerCommandTest extends MockBukkitTest {

  private static final PickedPlayer BOB = new PickedPlayer(UUID.randomUUID(), "Bob", "survival");
  private static final PickedPlayer LOCAL = new PickedPlayer(UUID.randomUUID(), "Bob", "");
  private static final PickedPlayer SPACED =
      new PickedPlayer(UUID.randomUUID(), "Bob", "my server");
  private static final String REFUSED = "Single argument only.";

  /** Answers like PlayerUI: the text is a name, and the pick is kept beside it. */
  private static final class Picker extends CallbackScreen implements PicksPlayer {
    private PickedPlayer picked;

    @Override
    public PickedPlayer picked() {
      return picked;
    }
  }

  private final List<String> primary = new ArrayList<>();
  private final List<String> actions = new ArrayList<>();
  private final Map<String, PostCommand> postCommands = new HashMap<>();
  private final Map<String, ConditionalPostCommandDefinition> conditionals = new HashMap<>();
  private final Map<String, ApprovalGateDefinition> gates = new HashMap<>();
  private PromptEngine engine;
  private ScreenManager screens;
  private PlayerMock player;

  @BeforeEach
  void setUpSession() {
    when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("", ScreenType.CHAT, "p", ScreenType.PLAYER));
    when(i18n.get(eq("validation.delegated_single_argument"), any(Player.class)))
        .thenReturn(Component.text(REFUSED));
    var presets = mock(PresetRegistry.class);
    when(plugin.getPresetRegistry()).thenReturn(presets);
    when(presets.getSnapshot())
        .thenAnswer(call -> new PresetSnapshot(Map.of(), postCommands, gates, conditionals, 1L));
    var registry = new ExecutionRegistry();
    when(plugin.getExecutionRegistry()).thenReturn(registry);
    engine = new PromptEngine(plugin, scheduler, null, registry);
    when(plugin.getEngine()).thenReturn(engine);
    var coordinator =
        new ExecutionCoordinator(
            plugin,
            engine,
            registry,
            (request, callback) -> {
              primary.add(request.command());
              callback.onComplete(DispatchOutcome.success());
            },
            (request, callback) -> {
              actions.add(request.command());
              callback.onComplete(DispatchOutcome.success());
            },
            (p, instance, spec, gateIndex, callback) ->
                callback.onResult(PreDispatchGateResult.denied(gates.get("ask").onDenyAction())),
            p -> (task, retired) -> task.run());
    engine.setExecutionCoordinator(coordinator);
    screens =
        new ScreenManager(
            plugin,
            engine,
            null,
            scheduler,
            (p, tag, context) -> new Picker(),
            p -> (task, retired) -> task.run(),
            null,
            coordinator);
    player = createPlayer("Ann");
    player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);
  }

  private void answer(PickedPlayer picked, String answer) {
    var screen = (Picker) CallbackScreen.current(screens, player);
    screen.picked = picked;
    screen.deliver(ScreenResult.answer(answer));
  }

  private void run(String line, PickedPlayer picked) {
    var result = screens.startSession(player, line);
    assertInstanceOf(InterceptResult.Started.class, result);
    answer(picked, picked == null ? "Bob" : picked.name());
  }

  private void post(String command, ExecuteAs as, boolean allowArgs) {
    postCommands.put(
        "after", new PostCommand("after", command, ExecutionPolicy.ON_COMPLETE, as, 0, allowArgs));
  }

  @Test
  void aTypedPostCommandKnowsWhoWasPicked() {
    run("tpa <p:Who?> <!log {0} {0.uuid} {0.server}>", BOB);

    assertEquals(List.of("tpa Bob"), primary);
    assertEquals(List.of("log Bob " + BOB.id() + " survival"), actions);
  }

  @Test
  void aReferenceMeansThePlayerOfItsOwnAnswer() {
    var carl = new PickedPlayer(UUID.randomUUID(), "Carl", "lobby");
    screens.startSession(player, "swap <p:Who?> <Why?> <p:With?> <!log {2.server} {0.server}>");
    answer(BOB, "Bob");
    answer(null, "because");
    answer(carl, "Carl");

    assertEquals(List.of("log lobby survival"), actions);
  }

  @Test
  void aPresetPostCommandKnowsWhoWasPicked() {
    post("log {0.uuid} {0.server:upper}", ExecuteAs.CONSOLE, false);

    run("tpa <p:Who?> <!@after>", BOB);

    assertEquals(List.of("log " + BOB.id() + " SURVIVAL"), actions);
  }

  @Test
  void bothBranchesOfAConditionKnowWhoWasPicked() {
    conditionals.put(
        "after",
        ConditionalPostCommandDefinition.compile(
            "after",
            "{0.server} equals \"survival\"",
            ExecutionPolicy.ON_COMPLETE,
            TrustedPresetAction.of("near {0.server}", ExecuteAs.CONSOLE),
            TrustedPresetAction.of("far {0.server} {0.uuid}", ExecuteAs.CONSOLE)));
    var carl = new PickedPlayer(UUID.randomUUID(), "Carl", "lobby");

    run("tpa <p:Who?> <!@after>", BOB);
    run("tpa <p:Who?> <!@after>", carl);

    assertEquals(List.of("near survival", "far lobby " + carl.id()), actions);
  }

  private void gate(String onDeny) {
    gates.put(
        "ask",
        new ApprovalGateDefinition(
            "ask",
            TemplateCompiler.compile("Ann"),
            TemplateCompiler.compile("May I?"),
            60,
            SelfApprovalPolicy.AUTO_APPROVE,
            TrustedPresetAction.of(onDeny, ExecuteAs.CONSOLE)));
  }

  @Test
  void theOnDenyCommandOfAGateKnowsWhoWasPicked() {
    gate("refused {0.uuid} {0.server}");

    run("tpa <p:Who?> <!gate:@ask>", BOB);

    assertEquals(List.of(), primary);
    assertEquals(List.of("refused " + BOB.id() + " survival"), actions);
  }

  @Test
  void anOnCancelCommandKnowsWhoWasPickedBeforeTheCancel() {
    screens.startSession(player, "msg <p:Who?> <What?> <!!log {0} {0.server}>");
    answer(BOB, "Bob");

    screens.cancelAll(player);

    assertEquals(List.of(), primary);
    assertEquals(List.of("log Bob survival"), actions);
  }

  @Test
  void breakIfKnowsWhoWasJustPicked() {
    var line = "tpa <p:Who? -breakIf:{0.server} equals \"survival\"> <!!log stopped>";

    run(line, BOB);
    assertEquals(List.of(), primary);
    assertEquals(List.of("log stopped"), actions);

    run(line, new PickedPlayer(UUID.randomUUID(), "Carl", "lobby"));
    assertEquals(List.of("tpa Carl"), primary);
  }

  @Test
  void breakIfKnowsWhoWasPickedEarlier() {
    var line = "msg <p:Who?> <What? -breakIf:{0.uuid} equals \"" + BOB.id() + "\">";

    screens.startSession(player, line);
    answer(BOB, "Bob");
    answer(null, "hello");
    assertEquals(List.of(), primary);

    screens.startSession(player, line);
    answer(LOCAL, "Bob");
    answer(null, "hello");
    assertEquals(List.of("msg Bob hello"), primary);
  }

  @Test
  void aServerThatIsNotKnownTakesTheDefault() {
    run("tpa <p:Who?> <!log {0.server:default=\"here\"} {0.uuid}>", LOCAL);

    assertEquals(List.of("log here " + LOCAL.id()), actions);
  }

  @Test
  void aServerThatIsNotKnownIsAMissingValueWithoutADefault() {
    run("tpa <p:Who?> <!log {0.server}>", LOCAL);
    // As an answer that does not exist, which is what this must behave like.
    run("tpa <p:Who?> <!log {7}>", LOCAL);

    assertEquals(List.of("tpa Bob", "tpa Bob"), primary);
    assertEquals(List.of(), actions);
  }

  @Test
  void anAnswerThatWasNotPickedHasNeither() {
    run("tpa <Who?> <!log {0.uuid:default=\"none\"} {0.server:default=\"none\"}>", null);

    assertEquals(List.of("log none none"), actions);
  }

  @Test
  void theConfiguredTemplateSyntaxAppliesToBoth() {
    var syntax = new TemplateSyntax("[[", "]]", ".", "\\");
    when(config.templateSyntax()).thenReturn(syntax);
    conditionals.put(
        "after",
        ConditionalPostCommandDefinition.compile(
            "after",
            "[[0.server]] equals \"survival\"",
            ExecutionPolicy.ON_COMPLETE,
            TrustedPresetAction.of("near [[0.server.upper]]", ExecuteAs.CONSOLE),
            null,
            syntax));

    run("tpa <p:Who?> <!log [[0.uuid]] [[0.server.upper]]> <!@after>", BOB);

    assertEquals(List.of("log " + BOB.id() + " SURVIVAL", "near SURVIVAL"), actions);
  }

  enum ConsoleCommand {
    POST_COMMAND,
    BRANCH,
    ON_DENY
  }

  @ParameterizedTest
  @EnumSource(ConsoleCommand.class)
  void aConsoleCommandRefusesAServerOfTwoWords(ConsoleCommand where) {
    var action = TrustedPresetAction.of("log {0.server}", ExecuteAs.CONSOLE);
    var line =
        switch (where) {
          case POST_COMMAND -> {
            post("log {0.server}", ExecuteAs.CONSOLE, false);
            yield "tpa <p:Who?> <!@after>";
          }
          case BRANCH -> {
            conditionals.put(
                "after",
                ConditionalPostCommandDefinition.compile(
                    "after", "{0} equals \"Bob\"", ExecutionPolicy.ON_COMPLETE, action, null));
            yield "tpa <p:Who?> <!@after>";
          }
          case ON_DENY -> {
            gate("log {0.server}");
            yield "tpa <p:Who?> <!gate:@ask>";
          }
        };

    run(line, SPACED);

    assertEquals(REFUSED, player.nextMessage());
    assertTrue(engine.hasActiveSession(player), "the prompt is shown again");
    assertEquals(List.of(), primary);

    answer(BOB, "Bob");
    assertEquals(List.of("log survival"), actions);
  }

  @Test
  void aServerOfTwoWordsIsFineWhereNoConsoleCommandUsesIt() {
    post("log {0}", ExecuteAs.CONSOLE, false);
    run("tpa <p:Who?> <!@after>", SPACED);
    post("log {0.server}", ExecuteAs.PLAYER, false);
    run("tpa <p:Who?> <!@after>", SPACED);
    post("log {0.server}", ExecuteAs.CONSOLE, true);
    run("tpa <p:Who?> <!@after>", SPACED);

    assertEquals(List.of("log Bob", "log my server", "log my server"), actions);
  }

  private void delegated(String line, PickedPlayer picked) {
    screens.startDelegatedSession(player, line, ScreenManager.DispatchMode.CONSOLE, null);
    answer(picked, picked.name());
  }

  @Test
  void aDelegatedCommandRefusesAServerOfTwoWordsInItsPostCommands() {
    delegated("tpa <p:Who?> <!log {0.server}>", SPACED);

    assertEquals(REFUSED, player.nextMessage());
    assertEquals(List.of(), primary);
  }

  @Test
  void aDelegatedCommandAcceptsAServerOfTwoWordsWhereItIsNotUsedOrAllowed() {
    delegated("tpa <p:Who?> <!log {0}>", SPACED);
    delegated("tpa <p:Who? -allowargs> <!log {0.server}>", SPACED);

    assertEquals(List.of("tpa Bob", "tpa Bob"), primary);
    assertEquals(List.of("log Bob", "log my server"), actions);
  }
}

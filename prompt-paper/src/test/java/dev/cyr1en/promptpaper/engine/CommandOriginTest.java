package dev.cyr1en.promptpaper.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.network.PicksPlayer;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptui.ScreenResult;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.ArgumentCaptor;

/** Who wrote a line and who was picked both reach the finished command. */
class CommandOriginTest extends MockBukkitTest {
  private static final PickedPlayer BOB = new PickedPlayer(UUID.randomUUID(), "Bob", "survival");

  /** Answers like PlayerUI: the text is a name, and the pick is kept beside it. */
  private static final class Picker extends CallbackScreen implements PicksPlayer {
    private PickedPlayer picked;

    @Override
    public PickedPlayer picked() {
      return picked;
    }
  }

  private ExecutionCoordinator coordinator;
  private PromptEngine engine;
  private ScreenManager screens;
  private PlayerMock player;

  @BeforeEach
  void setUpManager() {
    when(promptConfig.getScreenMappings()).thenReturn(Map.of("", ScreenType.CHAT));
    engine = new PromptEngine(plugin, scheduler, null);
    coordinator = mock(ExecutionCoordinator.class);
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
  }

  private void pick(PickedPlayer picked, String answer) {
    var screen = (Picker) CallbackScreen.current(screens, player);
    screen.picked = picked;
    screen.deliver(ScreenResult.answer(answer));
  }

  private InputCompletion completion() {
    var completion = ArgumentCaptor.forClass(InputCompletion.class);
    verify(coordinator).coordinate(same(player), completion.capture(), any());
    return completion.getValue();
  }

  @Test
  void aPickIsKeptBesideTheAnswerItBelongsTo() {
    screens.startSession(player, "send <How many?> <p:Who?> <Why?>");
    pick(null, "3");
    pick(BOB, "Bob");
    pick(null, "because");

    assertEquals("send 3 Bob because", completion().assembledCommand());
    assertEquals(Map.of(1, BOB), completion().pickedPlayers());
    assertEquals(CommandOrigin.SERVER, completion().origin());
  }

  @Test
  void aCancelledPromptLeavesNoPickForTheNextOne() {
    screens.startSession(player, "msg <p:Who?> <What?>");
    pick(BOB, "Bob");
    screens.cancelAll(player);
    screens.startSession(player, "msg <p:Who?>");
    pick(null, "Carl");

    assertEquals(Map.of(), completion().pickedPlayers());
  }

  @Test
  void aLineFromTheProxyKeepsItsOrigin() {
    var started = engine.interceptResult(player, "server <Where?>", CommandOrigin.PROXY);
    assertInstanceOf(InterceptResult.Started.class, started);
    screens.showNextPrompt(player);
    pick(null, "survival");

    assertEquals(CommandOrigin.PROXY, completion().origin());
  }

  @Test
  void onlyADelegatedLineSkipsThePermission() {
    when(config.enablePermission()).thenReturn(true);
    var refused = InterceptResult.RejectedPermission.class;
    assertInstanceOf(refused, engine.interceptResult(player, "a <b>", CommandOrigin.SERVER));
    assertInstanceOf(refused, engine.interceptResult(player, "a <b>", CommandOrigin.PROXY));
    assertInstanceOf(
        InterceptResult.Started.class,
        engine.interceptResult(player, "a <b>", CommandOrigin.DELEGATE));
  }
}

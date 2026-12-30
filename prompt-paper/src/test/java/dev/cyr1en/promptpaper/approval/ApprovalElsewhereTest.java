package dev.cyr1en.promptpaper.approval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.logic.transform.TemplateCompiler;
import dev.cyr1en.promptcore.plan.ExecutionPlanDefinition;
import dev.cyr1en.promptcore.plan.PreDispatchGateSpec;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Decision;
import dev.cyr1en.promptpaper.command.ApprovalAnswerCommand;
import dev.cyr1en.promptpaper.command.CancelCommand;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.execution.runtime.DispatchContextSnapshot;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.network.TestProxy;
import dev.cyr1en.promptpaper.preset.ApprovalGateDefinition;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.SelfApprovalPolicy;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** Alice's command here needs the approval of Bob, who may be on another server. */
class ApprovalElsewhereTest extends LinkedServersTestBase {

  private static final String NOT_FOUND =
      "prompt.error.command_failed [message=Target approver '%s' for gate 'ask' is offline or"
          + " ambiguous]";

  private static final String NOT_HERE =
      "prompt.error.command_failed [message=Target approver 'Bob' for gate 'ask' is not on this"
          + " server, and the gate has no \"network\": true]";

  private static InputCompletion completion(PlayerMock initiator, ApprovalGateDefinition... gates) {
    var byId = new LinkedHashMap<String, ApprovalGateDefinition>();
    for (var gate : gates) byId.put(gate.id(), gate);
    var specs = byId.keySet().stream().map(PreDispatchGateSpec.Approval::new).toList();
    return new InputCompletion(
        initiator.getUniqueId(),
        1L,
        1L,
        List.of("Bob"),
        "give Bob",
        new ExecutionPlanDefinition(
            TemplateCompiler.compile("give Bob"), List.copyOf(specs), List.of()),
        new PresetSnapshot(Map.of(), Map.of(), byId, Map.of(), 1L),
        DispatchContextSnapshot.player(),
        List.of());
  }

  private void run(ApprovalGateDefinition... gates) {
    executionCoordinator.coordinate(alice, completion(alice, gates));
  }

  private static ApprovalGateDefinition networkGate(String id, String target) {
    return gate(id, target).withNetwork(true);
  }

  private Message.AskTarget question() {
    return factions.heard(Message.AskTarget.class).getLast();
  }

  private void decide(Decision decision) {
    factions.say(bob, new Message.Answer(question().question(), decision));
  }

  private void assertNobodyWaits() {
    assertEquals(0, approvalCoordinator.pendingApprovalCount());
    assertEquals(0, approvalCoordinator.boundPlansCount());
    assertEquals(0, leaseRegistry.size());
    assertEquals(0, capabilityRegistry.size());
    assertFalse(registry.hasActiveExecution(alice.getUniqueId()));
  }

  // ---- Whom a gate finds --------------------------------------------------------------------

  @Test
  void aGateForTheNetworkAsksAPlayerOnAnotherServer() {
    run(networkGate("ask", "Bob"));

    var question = question();
    assertEquals(alice.getUniqueId(), question.asker());
    assertEquals("Alice", question.askerName());
    assertEquals("Approve ask?", question.text());
    assertEquals(60_000, question.millis());
    assertEquals(1, approvalCoordinator.pendingApprovalCount(), "doctor counts it");
    assertEquals(List.of(), commandExecutions);

    decide(Decision.YES);
    assertEquals(List.of("give Bob"), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void anOrdinaryGateLooksOnlyOnThisServer() {
    run(gate("ask", "Bob"));

    assertEquals(List.of(NOT_HERE), messages(alice));
    assertEquals(List.of(), factions.heard);
  }

  @Test
  void aGateOfACommandFromTheProxyLooksOnEveryServer() {
    executionCoordinator.coordinate(
        alice, completion(alice, gate("ask", "Bob")).withOrigin(CommandOrigin.PROXY));

    assertEquals("Approve ask?", question().text());
  }

  @Test
  void aGateAsksThePlayerWhoWasPickedFromAnotherServer() {
    for (var target : List.of("{0}", "{0:lower}", "{0.uuid}")) {
      factions.heard.clear();
      executionCoordinator.coordinate(
          alice,
          completion(alice, gate("ask", target))
              .withPickedPlayers(Map.of(0, new PickedPlayer(bob.id, "Bob", "factions"))));
      assertEquals("Approve ask?", question().text(), target);
      decide(Decision.YES);
    }
  }

  @Test
  void aPickFromThisServerOrOfSomeoneElseDoesNotSendAGateElsewhere() {
    for (var pick :
        List.of(
            new PickedPlayer(bob.id, "Bob", TestProxy.HERE),
            new PickedPlayer(bob.id, "Bob", ""),
            new PickedPlayer(UUID.randomUUID(), "Cleo", "factions"))) {
      executionCoordinator.coordinate(
          alice, completion(alice, gate("ask", "Bob")).withPickedPlayers(Map.of(0, pick)));
      assertEquals(List.of(NOT_HERE), messages(alice), pick::toString);
    }
    assertEquals(List.of(), factions.heard);
  }

  @Test
  void aGateForTheNetworkAsksSomeoneHereWithoutTheProxy() {
    proxy.move(bob, TestProxy.HERE);
    factions.heard.clear();

    run(networkGate("ask", "Bob"));
    ApprovalAnswerCommand.approve(plugin).executeAnswer(bob.player());

    assertEquals(List.of("give Bob"), commandExecutions);
    assertEquals(
        "Approve ask?\n[Approve] [Deny]\ncommand.approval.typed_hint",
        messages(bob.player()).getFirst(),
        "as from a gate of this server");
  }

  @Test
  void aTypedNameFindsItsPlayerInAnyCaseWhereverTheyAre() {
    run(networkGate("ask", "bOB"));
    decide(Decision.YES);
    assertEquals(List.of("give Bob"), commandExecutions);

    proxy.move(bob, TestProxy.HERE);
    run(networkGate("ask", "bOB"));
    ApprovalAnswerCommand.approve(plugin).executeAnswer(bob.player());
    assertEquals(List.of("give Bob", "give Bob"), commandExecutions);
  }

  @Test
  void anOrdinaryGateFindsAPickFromThisServerInAnyCase() {
    proxy.move(bob, TestProxy.HERE);
    var picked = Map.of(0, new PickedPlayer(bob.id, "Bob", TestProxy.HERE));

    executionCoordinator.coordinate(
        alice, completion(alice, gate("ask", "{0:lower}")).withPickedPlayers(picked));
    ApprovalAnswerCommand.approve(plugin).executeAnswer(bob.player());

    assertEquals(List.of("give Bob"), commandExecutions);
  }

  @Test
  void aGateForTheNetworkStaysAsItWasWithoutAProxy() {
    var dave = createPlayer("Dave");
    performTicks(101); // from now on the proxy is not expected to greet Dave's connection

    executionCoordinator.coordinate(dave, completion(dave, networkGate("ask", "Bob")));

    assertEquals(List.of(NOT_FOUND.formatted("Bob")), messages(dave));
    assertEquals(List.of(), factions.heard);
  }

  @Test
  void aPlayerWhoMayNotBeSeenLooksLikeOneWhoIsOffline() throws Exception {
    var expected = List.of(NOT_FOUND.formatted("Bob"));

    factions.show(bob, false, "", "");
    run(networkGate("ask", "Bob"));
    assertEquals(expected, messages(alice), "vanished on another server");

    factions.show(bob, true, "", "");
    proxy.write("config.yml", "servers: { factions: { hidden: true } }");
    run(networkGate("ask", "Bob"));
    assertEquals(expected, messages(alice), "on a hidden server");
    assertEquals(List.of(), factions.heard);

    proxy.write("config.yml", "");
    proxy.move(bob, TestProxy.HERE);
    hooks.replace(VanishProvider.class, player -> player.getName().equals("Bob"));
    proxy.link().refresh(bob.player());
    performTicks(2);
    run(networkGate("ask", "Bob"));
    assertEquals(expected, messages(alice), "vanished on this server");

    proxy.quit(bob);
    run(networkGate("ask", "Bob"));
    assertEquals(expected, messages(alice), "offline");
    assertEquals(List.of(), commandExecutions, "nothing ran, not even on_deny");
    assertNobodyWaits();
  }

  @Test
  void aVanishedPlayerCanStillApproveTheirOwnCommand() {
    hooks.replace(VanishProvider.class, player -> true);

    run(networkGate("ask", "Alice"));

    assertEquals(List.of("give Bob"), commandExecutions);
  }

  private void vanish(TestProxy.Person person) {
    hooks.replace(VanishProvider.class, player -> player.getName().equals(person.name));
  }

  /** Vanishes with an event, after which the proxy hears of it a tick later. */
  private void vanishAndReport(TestProxy.Person person) {
    vanish(person);
    proxy.link().refresh(person.player());
    performTicks(2);
  }

  @Test
  void aTargetHereWhoVanishesWhileAskedIsGone() {
    proxy.move(bob, TestProxy.HERE);
    run(networkGate("ask", "Bob"));
    var nonce = approvalCoordinator.presentedNonce(bob.id).orElseThrow();
    messages(bob.player());
    vanishAndReport(bob);

    assertEquals(List.of("refused ask"), commandExecutions);
    assertEquals(List.of("network.approval.closed [player=Alice]"), messages(bob.player()));
    assertTrue(capabilityRegistry.getByNonce(nonce).isEmpty(), "the buttons are dead");
    assertNobodyWaits();
    proxy.quit(bob);
    assertEquals(List.of("refused ask"), commandExecutions);
  }

  @Test
  void aTargetWhoVanishesWithoutAnEventIsGoneOnceTheProxyHearsOfIt() throws Exception {
    proxy.move(bob, TestProxy.HERE);
    var patient = longGate();
    run(patient);
    vanish(bob);
    performTicks(60 * 20 + 1);
    assertEquals(List.of("refused ask"), commandExecutions, "within the minute");

    hooks.replace(VanishProvider.class, player -> false);
    performTicks(60 * 20 + 1);
    run(patient);
    vanish(bob);
    proxy.write("config.yml", ""); // the proxy greets again and is told how Bob looks
    assertEquals(List.of("refused ask", "refused ask"), commandExecutions);
    assertNobodyWaits();
  }

  private static ApprovalGateDefinition longGate() {
    var gate = networkGate("ask", "Bob");
    return new ApprovalGateDefinition(
        gate.id(),
        gate.target(),
        gate.message(),
        600,
        gate.selfApprovalPolicy(),
        gate.onDenyAction(),
        true);
  }

  @Test
  void anOrdinaryGateStillWaitsForATargetWhoVanishes() {
    proxy.move(bob, TestProxy.HERE);
    run(gate("ask", "Bob"));
    vanishAndReport(bob);

    assertEquals(List.of(), commandExecutions);
    ApprovalAnswerCommand.approve(plugin).executeAnswer(bob.player());
    assertEquals(List.of("give Bob"), commandExecutions);
  }

  @Test
  void whoeverVanishesCanStillConfirmTheirOwnCommand() {
    var self =
        new ApprovalGateDefinition(
            "ask",
            TemplateCompiler.compile("Alice"),
            TemplateCompiler.compile("Sure?"),
            60,
            SelfApprovalPolicy.REQUIRE_CONFIRM,
            null,
            true);
    run(self);
    vanishAndReport(proxy.person(alice));

    ApprovalAnswerCommand.approve(plugin).executeAnswer(alice);
    assertEquals(List.of("give Bob"), commandExecutions);
  }

  @Test
  void aTargetWhoVanishesWithoutAnEventBeforeTheirTurnIsGoneAsWell() {
    var carol = createPlayer("Carol");
    proxy.move(bob, TestProxy.HERE);
    run(gate("first", "Carol"), networkGate("ask", "Bob"));
    vanish(bob);
    ApprovalAnswerCommand.approve(plugin).executeAnswer(carol);
    performTicks(2);

    assertEquals(List.of("refused ask"), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void aTargetWhoVanishesBeforeTheirTurnIsGone() {
    var carol = createPlayer("Carol");
    proxy.move(bob, TestProxy.HERE);
    run(gate("first", "Carol"), networkGate("ask", "Bob"));
    vanishAndReport(bob);
    assertEquals(List.of(), commandExecutions);
    ApprovalAnswerCommand.approve(plugin).executeAnswer(carol);

    assertEquals(List.of("refused ask"), commandExecutions);
    assertEquals(List.of(), messages(bob.player()));
    assertNobodyWaits();
  }

  // ---- What becomes of a question -----------------------------------------------------------

  @Test
  void aNoRunsTheOnDenyCommand() {
    run(networkGate("ask", "Bob"));
    decide(Decision.NO);

    assertEquals(List.of("refused ask"), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void aBusyTargetFailsTheCommandWithoutTheOnDenyCommand() {
    run(networkGate("ask", "Bob"));
    decide(Decision.BUSY);

    assertEquals(
        List.of("prompt.error.command_failed [message=Target approver Bob is busy]"),
        messages(alice));
    assertEquals(List.of(), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void aTargetWhoLeavesTheNetworkRunsTheOnDenyCommand() {
    run(networkGate("ask", "Bob"));
    proxy.quit(bob);

    assertEquals(List.of("refused ask"), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void aQuestionTimesOutOnceAfterTheLimitOfTheGate() {
    run(networkGate("ask", "Bob"));
    performTicks(60 * 20 - 1);
    assertEquals(List.of(), commandExecutions);

    performTicks(2);
    assertEquals(List.of("refused ask"), commandExecutions);
    assertEquals(
        List.of(new Message.AskCancel(question().question())),
        factions.heard(Message.AskCancel.class));
    decide(Decision.YES);
    performTicks(60 * 20);
    assertEquals(List.of("refused ask"), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void aReloadOfTheProxyCountsAsDenied() throws Exception {
    run(networkGate("ask", "Bob"));
    proxy.write("config.yml", "");

    assertEquals(List.of("refused ask"), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void aQuestionIsWithdrawnWhenTheAskerCancels() {
    run(networkGate("ask", "Bob"));
    new CancelCommand(plugin).executeCancel(alice);

    assertEquals(List.of("command.cancel.approval_withdrawn"), messages(alice));
    assertEquals(1, factions.heard(Message.AskCancel.class).size());
    decide(Decision.YES);
    assertEquals(List.of(), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void aQuestionIsWithdrawnWhenTheConfigurationIsReloaded() {
    run(networkGate("ask", "Bob"));
    executionCoordinator.cancelAll(); // what a reload does with waiting commands

    assertEquals(1, factions.heard(Message.AskCancel.class).size());
    assertEquals(List.of(), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void aQuestionIsWithdrawnWhenTheAskerLeaves() {
    run(networkGate("ask", "Bob"));
    proxy.move(proxy.person(alice), "lobby");

    assertEquals(1, factions.heard(Message.AskCancel.class).size());
    assertEquals(List.of(), commandExecutions, "the command and on_deny stay behind");
    assertNobodyWaits();
  }

  // ---- A target who changes servers ---------------------------------------------------------

  @Test
  void aTargetWhoMovesAwayIsAskedAgainThereWithTheTimeThatIsLeft() {
    proxy.move(bob, TestProxy.HERE);
    run(networkGate("ask", "Bob"));
    var oldNonce = approvalCoordinator.presentedNonce(bob.id).orElseThrow();
    factions.heard.clear();

    performTicks(20 * 20);
    when(capabilityClock.instant()).thenReturn(START.plus(Duration.ofSeconds(20)));
    proxy.move(bob, "factions");

    assertEquals("Approve ask?", question().text());
    assertEquals(40_000, question().millis());
    assertTrue(capabilityRegistry.getByNonce(oldNonce).isEmpty(), "the old buttons are dead");
    assertFalse(leaseRegistry.isLeased(bob.id));
    assertEquals(1, approvalCoordinator.pendingApprovalCount());
    assertEquals(List.of(), commandExecutions, "not denied by leaving");

    decide(Decision.YES);
    assertEquals(List.of("give Bob"), commandExecutions);
    performTicks(60 * 20);
    assertEquals(List.of("give Bob"), commandExecutions, "the first time limit is gone");
    assertNobodyWaits();
  }

  @Test
  void aTargetWhoMovesAwayRunsOutOfTimeWhenTheFirstQuestionWouldHave() {
    proxy.move(bob, TestProxy.HERE);
    run(networkGate("ask", "Bob"));
    performTicks(50 * 20 + 18);
    when(capabilityClock.instant()).thenReturn(START.plus(Duration.ofMillis(50_900)));
    proxy.move(bob, "factions");

    performTicks(10 * 20 - 19);
    assertEquals(List.of(), commandExecutions);
    performTicks(2);
    assertEquals(List.of("refused ask"), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void aTargetWhoLeavesTheNetworkFromHereRunsTheOnDenyCommand() {
    proxy.move(bob, TestProxy.HERE);
    run(networkGate("ask", "Bob"));
    proxy.quit(bob);

    assertEquals(List.of("refused ask"), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void aTargetOfAnOrdinaryGateWhoMovesAwayIsGone() {
    proxy.move(bob, TestProxy.HERE);
    run(gate("ask", "Bob"));
    factions.heard.clear();
    proxy.move(bob, "factions");

    assertEquals(List.of("refused ask"), commandExecutions);
    assertEquals(List.of(), factions.heard);
    assertNobodyWaits();
  }

  @Test
  void aTargetWhoAnswersAndThenLeavesHasAnswered() {
    proxy.move(bob, TestProxy.HERE);
    run(networkGate("ask", "Bob"));
    factions.heard.clear();
    ApprovalAnswerCommand.approve(plugin).executeAnswer(bob.player());
    proxy.move(bob, "factions");

    assertEquals(List.of("give Bob"), commandExecutions);
    assertEquals(List.of(), factions.heard);
  }

  @Test
  void aTargetWhoComesHereIsAskedHereAndAnswersThroughTheProxy() {
    run(networkGate("ask", "Bob"));
    proxy.move(bob, TestProxy.HERE);

    ApprovalAnswerCommand.approve(plugin).executeAnswer(bob.player());

    assertEquals(List.of("give Bob"), commandExecutions);
    assertNobodyWaits();
  }

  // ---- Several gates ------------------------------------------------------------------------

  @Test
  void gatesHereAndElsewhereAreAskedOneAfterTheOther() {
    var carol = createPlayer("Carol");
    run(gate("first", "Carol"), networkGate("ask", "Bob"), gate("last", "Carol"));
    assertEquals(List.of(), factions.heard(Message.AskTarget.class));

    ApprovalAnswerCommand.approve(plugin).executeAnswer(carol);
    assertEquals("Approve ask?", question().text());
    assertTrue(leaseRegistry.isLeased(carol.getUniqueId()), "reserved for the last gate");
    assertTrue(approvalCoordinator.presentedNonce(carol.getUniqueId()).isEmpty());

    decide(Decision.YES);
    assertEquals(List.of(), commandExecutions);
    ApprovalAnswerCommand.approve(plugin).executeAnswer(carol);
    assertEquals(List.of("give Bob"), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void nobodyIsAskedIfALaterGateFindsNobody() {
    var carol = createPlayer("Carol");
    run(gate("first", "Carol"), networkGate("ask", "Nobody"));

    assertEquals(List.of(NOT_FOUND.formatted("Nobody")), messages(alice));
    assertEquals(List.of(), messages(carol));
    assertNobodyWaits();
  }

  @Test
  void aTargetMayMoveInEitherDirectionBeforeTheirTurn() {
    var carol = createPlayer("Carol");
    run(gate("first", "Carol"), networkGate("ask", "Bob"));
    proxy.move(bob, TestProxy.HERE);
    ApprovalAnswerCommand.approve(plugin).executeAnswer(carol);
    assertTrue(leaseRegistry.isLeased(bob.id));
    ApprovalAnswerCommand.approve(plugin).executeAnswer(bob.player());
    assertEquals(List.of("give Bob"), commandExecutions);

    run(gate("first", "Carol"), networkGate("ask", "Bob"));
    proxy.move(bob, "factions");
    ApprovalAnswerCommand.approve(plugin).executeAnswer(carol);
    decide(Decision.YES);
    assertEquals(List.of("give Bob", "give Bob"), commandExecutions);
    assertNobodyWaits();
  }

  @Test
  void theSelfApprovalPolicyAppliesNextToAGateElsewhere() {
    var self =
        new ApprovalGateDefinition(
            "self",
            TemplateCompiler.compile("{player}"),
            TemplateCompiler.compile("Sure?"),
            60,
            SelfApprovalPolicy.REQUIRE_CONFIRM,
            null,
            true);
    run(self, networkGate("ask", "Bob"), networkGate("auto", "Alice"));
    assertEquals(List.of(), factions.heard(Message.AskTarget.class));

    ApprovalAnswerCommand.approve(plugin).executeAnswer(alice);
    decide(Decision.YES);

    assertEquals(List.of("give Bob"), commandExecutions);
    assertNobodyWaits();
  }
}

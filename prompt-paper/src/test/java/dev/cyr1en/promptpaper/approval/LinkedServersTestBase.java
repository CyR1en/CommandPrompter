package dev.cyr1en.promptpaper.approval;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.network.TestProxy;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** Alice is on the server under test, and Bob is on another one behind the same proxy. */
abstract class LinkedServersTestBase extends ApprovalFlowTestBase {

  @TempDir Path folder;

  protected TestProxy proxy;
  protected PlayerMock alice;
  protected TestProxy.Person bob;
  protected TestProxy.Server factions;

  @BeforeEach
  void linkServers() throws Exception {
    proxy = new TestProxy(plugin, folder);
    proxy.link().on(Message.AskTarget.class, approvalCoordinator::onAskedFromElsewhere);
    proxy.link().on(Message.AskCancel.class, approvalCoordinator::onQuestionCancelled);
    proxy.link().onUnlinked(approvalCoordinator::onUnlinked);
    registerPromptHandlers(screenManager);
    alice = createPlayer("Alice");
    proxy.join(alice);
    bob = proxy.join("Bob", "factions");
    factions = proxy.server("factions");
  }
}

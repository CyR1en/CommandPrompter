package dev.cyr1en.promptpaper.approval;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.google.gson.JsonParser;
import com.mojang.brigadier.CommandDispatcher;
import dev.cyr1en.promptpaper.command.DoctorCommand;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class DoctorActivityTest extends ApprovalFlowTestBase {

  @Test
  void countsOnlyCurrentRequestsAndLeavesLiveSessionsApprovalsAndCommandsAlone(@TempDir Path data)
      throws Exception {
    var initiator = createPlayer("SenderName");
    var approver = createPlayer("FirstReviewer");
    var reserved = createPlayer("NextReviewer");
    var player = createPlayer("AnswerName");
    var execution =
        runGated(
            initiator,
            "give SenderName diamond",
            List.of(),
            gate("first", approver.getName()),
            gate("second", reserved.getName()));
    var nonce = approvalCoordinator.presentedNonce(approver.getUniqueId()).orElseThrow();
    engine.intercept(player, "notify <first> <second>").orElseThrow();
    assertTrue(engine.submit(player, "private_answer").isEmpty());
    var session = engine.getSession(player).orElseThrow();

    when(plugin.getDataFolder()).thenReturn(data.toFile());
    var locale =
        new PaperI18n("en_US", data.toFile(), getClass().getClassLoader(), plugin.getLogger());
    when(configLoader.getI18n()).thenReturn(locale);
    var dispatcher = new CommandDispatcher<CommandSourceStack>();
    dispatcher.getRoot().addChild(new DoctorCommand(plugin).build());
    var source = mock(CommandSourceStack.class);
    var admin = mock(CommandSender.class);
    when(source.getSender()).thenReturn(admin);
    when(admin.hasPermission("promptpaper.admin")).thenReturn(true);
    assertEquals(1, dispatcher.execute("doctor export", source));

    var replies = ArgumentCaptor.forClass(Component.class);
    verify(admin, times(2)).sendMessage(replies.capture());
    var text =
        PlainTextComponentSerializer.plainText().serialize(replies.getAllValues().getFirst());
    assertTrue(text.contains("Active sessions 1 · pending approvals 1"), text);
    String json;
    try (var files = Files.list(data)) {
      json = Files.readString(files.findFirst().orElseThrow());
    }
    var report = JsonParser.parseString(json).getAsJsonObject();
    assertEquals(1, report.get("activeSessions").getAsInt());
    assertEquals(1, report.get("pendingApprovals").getAsInt());
    for (var participant : List.of(player, initiator, approver, reserved)) {
      assertFalse((text + json).contains(participant.getName()));
      assertFalse((text + json).contains(participant.getUniqueId().toString()));
    }
    for (var secret : List.of(nonce, "private_answer", "notify", "diamond")) {
      assertFalse((text + json).contains(secret));
    }

    assertSame(session, engine.getSession(player).orElseThrow());
    assertSame(execution, registry.getByInitiator(initiator.getUniqueId()).orElseThrow());
    assertEquals(nonce, approvalCoordinator.presentedNonce(approver.getUniqueId()).orElseThrow());
    assertTrue(leaseRegistry.isLeased(reserved.getUniqueId()));
    assertTrue(commandExecutions.isEmpty());
    assertFalse(engine.isReloadInProgress());
  }
}

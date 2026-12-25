package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.cyr1en.promptpaper.MockBukkitTest;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CommandRegistrarTest extends MockBukkitTest {

  @Test
  @SuppressWarnings("unchecked")
  void registerAllRegistersEveryTopLevelCommandWithItsDescriptionAndAliases() {
    var registrar = mock(Commands.class);
    var playersType = (ArgumentType<PlayerSelectorArgumentResolver>) mock(ArgumentType.class);
    // The delegate commands take ArgumentTypes.players(), whose provider only exists on a server.
    try (var types = mockStatic(ArgumentTypes.class)) {
      types.when(ArgumentTypes::players).thenReturn(playersType);

      new CommandRegistrar(plugin).registerAll(registrar);
    }

    var nodes = ArgumentCaptor.forClass(LiteralCommandNode.class);
    var descriptions = ArgumentCaptor.forClass(String.class);
    var aliases = ArgumentCaptor.forClass(Collection.class);
    verify(registrar, times(4))
        .register(nodes.capture(), descriptions.capture(), aliases.capture());
    assertEquals(
        List.of("commandprompter", "consoledelegate", "playerdelegate", "commandprompter:response"),
        nodes.getAllValues().stream()
            .map(node -> ((LiteralCommandNode<CommandSourceStack>) node).getLiteral())
            .toList());
    assertEquals(
        List.of(
            "Main CommandPrompter command",
            "Execute commands as console prompted",
            "Execute commands as player with permissions",
            "Internal confirmation prompt response receiver"),
        descriptions.getAllValues());
    assertEquals(
        List.of(List.of("cmdp"), List.of("cd"), List.of("pd"), List.of()), aliases.getAllValues());
  }
}

package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import dev.cyr1en.promptpaper.util.PluginLogger;
import io.papermc.paper.plugin.configuration.PluginMeta;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class VersionCommandTest {

  private VersionCommand cmd;

  @BeforeEach
  void setUp() {
    var plugin = mock(CommandPrompter.class);
    var configLoader = mock(PaperConfigLoader.class);
    var i18n = mock(PaperI18n.class);
    when(i18n.get(anyString(), nullable(Player.class), any(Placeholder[].class)))
        .thenReturn(Component.text("CommandPrompterPaper v3.4.0-test"));
    when(configLoader.getI18n()).thenReturn(i18n);
    when(plugin.getConfigLoader()).thenReturn(configLoader);
    when(plugin.getPluginLogger()).thenReturn(mock(PluginLogger.class));

    var meta = mock(PluginMeta.class);
    when(meta.getVersion()).thenReturn("3.4.0-test");
    when(plugin.getPluginMeta()).thenReturn(meta);

    cmd = new VersionCommand(plugin);
  }

  @Test
  void sendsVersionToSender() {
    var sender = mock(CommandSender.class);
    when(sender.getName()).thenReturn("Alice");
    cmd.sendVersion(sender);
    verify(sender, times(1)).sendMessage(any(Component.class));
  }

  @Test
  void buildReturnsNonNullLiteralNode() {
    assertNotNull(cmd.build());
  }

  @Test
  void allowedRequiresPermission() {
    var noPerm = mock(CommandSender.class);
    when(noPerm.hasPermission("promptpaper.version")).thenReturn(false);
    assertFalse(cmd.allowed(noPerm));

    var withPerm = mock(CommandSender.class);
    when(withPerm.hasPermission("promptpaper.version")).thenReturn(true);
    assertTrue(cmd.allowed(withPerm));
  }
}

package dev.cyr1en.promptpaper.execution.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptpaper.MockBukkitTest;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import org.bukkit.permissions.Permission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

@DisplayName("ActionProvenance console authority")
class ActionProvenanceTest extends MockBukkitTest {

  private static final ActionProvenance PRESET = ActionProvenance.trustedPreset("preset:demo");

  /** Registers the permissions exactly as {@code paper-plugin.yml} declares them. */
  @BeforeEach
  void registerDeclaredPermissions() throws Exception {
    try (var in =
        Objects.requireNonNull(
            getClass().getClassLoader().getResourceAsStream("paper-plugin.yml"))) {
      Map<?, ?> descriptor = new Yaml().load(new InputStreamReader(in, StandardCharsets.UTF_8));
      Map<?, ?> raw = (Map<?, ?>) descriptor.get("permissions");
      assertNotNull(raw);
      for (Permission permission :
          Permission.loadPermissions(raw, "Invalid permission %s", Permission.DEFAULT_PERMISSION)) {
        if (server.getPluginManager().getPermission(permission.getName()) == null) {
          server.getPluginManager().addPermission(permission);
        }
      }
    }
  }

  @Test
  @DisplayName("An op has console authority through the node's default")
  void opIsAuthorized() {
    var player = createPlayer("OpPlayer");
    player.setOp(true);
    assertTrue(PRESET.isConsoleAuthorized(player));
  }

  @Test
  @DisplayName("An op whose promptpaper.pcm.console is negated has no console authority")
  void opWithNegatedNodeIsRefused() {
    var player = createPlayer("NegatedOp");
    player.setOp(true);
    player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, false);
    assertFalse(player.hasPermission(ActionProvenance.CONSOLE_PERMISSION));
    assertFalse(PRESET.isConsoleAuthorized(player));
  }

  @Test
  @DisplayName("A non-op holding promptpaper.pcm.console has console authority")
  void explicitGrantIsAuthorized() {
    var player = createPlayer("Granted");
    player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);
    assertTrue(PRESET.isConsoleAuthorized(player));
  }

  @Test
  @DisplayName("promptpaper.consoledelegate alone grants no console authority")
  void consoleDelegatePermissionAloneIsRefused() {
    var player = createPlayer("DelegateOnly");
    player.addAttachment(plugin, "promptpaper.consoledelegate", true);
    assertTrue(player.hasPermission("promptpaper.consoledelegate"));
    assertFalse(PRESET.isConsoleAuthorized(player));
  }

  @Test
  @DisplayName("promptpaper.admin grants console authority through its child entry")
  void adminIsAuthorizedThroughChild() {
    var player = createPlayer("Admin");
    player.addAttachment(plugin, "promptpaper.admin", true);
    assertTrue(PRESET.isConsoleAuthorized(player));
  }

  @Test
  @DisplayName("promptpaper.admin with promptpaper.pcm.console negated has no console authority")
  void adminWithNegatedNodeIsRefused() {
    var player = createPlayer("NegatedAdmin");
    player.addAttachment(plugin, "promptpaper.admin", true);
    player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, false);
    assertFalse(PRESET.isConsoleAuthorized(player));
  }

  @Test
  @DisplayName("A non-op without the node has no console authority")
  void plainPlayerIsRefused() {
    assertFalse(PRESET.isConsoleAuthorized(createPlayer("Plain")));
    assertFalse(PRESET.isConsoleAuthorized(null));
  }

  @Test
  @DisplayName("Console-delegated provenance is authorized regardless of the player's permissions")
  void consoleDelegatedIsAuthorized() {
    var player = createPlayer("Delegated");
    player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, false);
    assertTrue(ActionProvenance.consoleDelegated("d").isConsoleAuthorized(player));
    assertTrue(ActionProvenance.trustedPreset("p", true).isConsoleAuthorized(player));
    assertTrue(ActionProvenance.untrustedInline(true).isConsoleAuthorized(null));
  }

  @Test
  @DisplayName("An untrusted inline action never has console authority from permissions")
  void untrustedInlineIsRefused() {
    var player = createPlayer("InlineOp");
    player.setOp(true);
    assertFalse(ActionProvenance.untrustedInline().isConsoleAuthorized(player));
  }
}

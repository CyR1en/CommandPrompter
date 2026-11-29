package dev.cyr1en.promptui.v26_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptui.util.ClientBlockRestoration;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.entity.HangingSignBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class SignScreenImplTest {

  @BeforeAll
  static void initNMS() {
    SharedConstants.tryDetectVersion();
    Bootstrap.bootStrap();
  }

  @ParameterizedTest
  @EnumSource(
      value = Material.class,
      names = {"OAK_SIGN", "OAK_WALL_SIGN", "CHERRY_SIGN"})
  void standingAndWallSignsBuildAPlainSign(Material material) {
    var sign = SignScreenImpl.createSignEntity(BlockPos.ZERO, material);

    assertEquals(SignBlockEntity.class, sign.getClass());
  }

  @ParameterizedTest
  @EnumSource(
      value = Material.class,
      names = {"OAK_HANGING_SIGN", "OAK_WALL_HANGING_SIGN", "BAMBOO_HANGING_SIGN"})
  void hangingSignsBuildAHangingSign(Material material) {
    var sign = SignScreenImpl.createSignEntity(BlockPos.ZERO, material);

    assertInstanceOf(HangingSignBlockEntity.class, sign);
  }

  @ParameterizedTest
  @CsvSource({
    "OAK_HANGING_SIGN, OAK_HANGING_SIGN",
    "spruce_sign, SPRUCE_SIGN",
    "NOT_A_MATERIAL, OAK_SIGN",
    "STONE, OAK_SIGN",
    "DIAMOND, OAK_SIGN"
  })
  void configuredMaterialFallsBackToOakUnlessItIsASign(String configured, Material expected) {
    assertEquals(expected, SignScreenImpl.resolveSignMaterial(configured));
  }

  @Test
  void closeAfterThePluginIsDisabledRestoresTheFakeSignWithoutTheScheduler() throws Exception {
    // Paper refuses entity-scheduler tasks once the plugin is disabled, which is the state
    // onDisable tears screens down in. The sign must still remove its handler and fake block.
    var plugin = mock(JavaPlugin.class);
    var player = mock(Player.class);
    var scheduler = mock(EntityScheduler.class);
    when(player.getScheduler()).thenReturn(scheduler);
    when(scheduler.run(eq(plugin), any(), any()))
        .thenThrow(
            new IllegalPluginAccessException("Plugin attempted to register task while disabled"));
    when(plugin.getSLF4JLogger()).thenReturn(org.slf4j.LoggerFactory.getLogger("test"));
    var server = mock(org.bukkit.Server.class);
    when(plugin.getServer()).thenReturn(server);
    when(server.getPluginManager()).thenReturn(mock(org.bukkit.plugin.PluginManager.class));
    var screen = new SignScreenImpl(plugin, player, new String[] {"", "", "", ""});
    var restoration = mock(ClientBlockRestoration.class);
    var state = SignScreenImpl.class.getDeclaredField("state");
    state.setAccessible(true);
    var open = state.getType().getDeclaredField("OPEN");
    open.setAccessible(true);
    state.set(screen, open.get(null));
    var restorationField = SignScreenImpl.class.getDeclaredField("blockRestoration");
    restorationField.setAccessible(true);
    restorationField.set(screen, restoration);

    screen.close();

    verify(restoration).restore();
  }
}

package dev.cyr1en.promptui.v26_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.entity.HangingSignBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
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
}

package dev.cyr1en.promptui;

import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Service Provider Interface for NMS-backed screen implementations.
 *
 * <p>Discovered via {@link java.util.ServiceLoader}. A {@code prompt-ui-<ver>} module registers a
 * concrete implementation under {@code META-INF/services/dev.cyr1en.promptui.ScreenProvider}. At
 * runtime, the consumer in {@code prompt-paper} calls {@code
 * ServiceLoader.load(ScreenProvider.class, ...)} and takes the first implementation that lists the
 * current Minecraft version in {@link #getSupportedVersions()}.
 *
 * <p>Implementations are not required to be thread-safe. The Bukkit/Paper API bound here means that
 * the SPI is currently usable only on Bukkit-based servers.
 */
public interface ScreenProvider {

  /**
   * Create an anvil input screen for the given player.
   *
   * @param plugin the owning plugin (used for event registration and scheduler calls)
   * @param player the player that will interact with the screen
   * @param text the display text shown above the anvil
   * @return the new screen; the caller will configure and open it
   */
  InputScreen createAnvil(JavaPlugin plugin, Player player, String text);

  /**
   * Create a sign input screen for the given player.
   *
   * @param plugin the owning plugin (used for event registration and scheduler calls)
   * @param player the player that will interact with the screen
   * @param lines the default lines to display on the virtual sign
   * @return the new screen; the caller will configure and open it
   * @throws UnsupportedOperationException unless the provider overrides this
   * @deprecated CommandPrompter never calls this. It opens sign prompts with {@link
   *     VirtualSignScreen}, which needs no provider. Create one of those instead.
   */
  @Deprecated
  default InputScreen createSign(JavaPlugin plugin, Player player, String[] lines) {
    throw new UnsupportedOperationException("Use VirtualSignScreen for sign input");
  }

  /**
   * Returns the Minecraft version this provider was built for (e.g., "26.1"). It is the only
   * version the provider serves unless {@link #getSupportedVersions()} lists more.
   *
   * @return the target version string
   */
  default String getTargetVersion() {
    return "unknown";
  }

  /**
   * Returns every Minecraft version this provider works on. An entry covers the version itself and
   * its patch releases, so {@code "26.4"} covers 26.4 and 26.4.1. A provider that works on more
   * than the version it was built for overrides this.
   *
   * @return the supported versions, by default only {@link #getTargetVersion()}
   */
  default List<String> getSupportedVersions() {
    return List.of(getTargetVersion());
  }
}

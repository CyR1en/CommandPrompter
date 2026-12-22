package dev.cyr1en.promptui;

import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Service Provider Interface for NMS-backed screen implementations.
 *
 * <p>Discovered via {@link java.util.ServiceLoader}. The {@code prompt-ui-<ver>} modules each
 * register a concrete implementation under {@code
 * META-INF/services/dev.cyr1en.promptui.ScreenProvider}. At runtime, the consumer in {@code
 * prompt-paper} calls {@code ServiceLoader.load(ScreenProvider.class, ...)} to obtain the matching
 * implementation for the current Minecraft version.
 *
 * <p>Implementations are not required to be thread-safe. The Bukkit/Paper API bound here means that
 * the SPI is currently usable only on Bukkit-based servers.
 */
public interface ScreenProvider {

  /**
   * Create an anvil input screen for the given player.
   *
   * @param plugin the owning plugin (used for event registration & scheduler calls)
   * @param player the player that will interact with the screen
   * @param text the display text shown above the anvil
   * @return the new screen; the caller will configure and open it
   */
  InputScreen createAnvil(JavaPlugin plugin, Player player, String text);

  /**
   * Create a sign input screen for the given player.
   *
   * @param plugin the owning plugin (used for event registration & scheduler calls)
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
   * Returns the target Minecraft version this provider was built for (e.g., "26.1"). Used to warn
   * server admins if they are running a newer server version without a dedicated NMS module.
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

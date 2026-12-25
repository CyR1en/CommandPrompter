package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptpaper.custom.ActiveScreenHandle;
import dev.cyr1en.promptpaper.custom.PlayerExecutor;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Shared by provider disable and host shutdown. Every path retains the captured attempt. */
public final class CustomScreenTeardown {
  private final ScreenManager screens;
  private final Function<Player, PlayerExecutor> executors;

  public CustomScreenTeardown(ScreenManager screens, Function<Player, PlayerExecutor> executors) {
    this.screens = screens;
    this.executors = executors;
  }

  /** Snapshot all registrations of a disabled owner in one pass before scheduling any work. */
  public List<ActiveScreenHandle> forProviders(Set<Long> providerIds) {
    return screens.customScreens(providerIds::contains);
  }

  public void schedule(ActiveScreenHandle handle) {
    var uuid = handle.playerUuid();
    var player = Bukkit.getPlayer(uuid);
    if (player == null) {
      screens.discardAttempt(handle);
      return;
    }

    try {
      executors
          .apply(player)
          .execute(
              () -> {
                if (screens.getActiveScreenHandle(uuid) != handle) return;
                if (!player.isOnline() || !uuid.equals(player.getUniqueId())) {
                  screens.discardAttempt(handle);
                  return;
                }
                screens.teardownCustomProvider(player, handle);
              },
              () -> screens.discardAttempt(handle));
    } catch (Throwable failure) {
      screens.discardAttempt(handle);
    }
  }
}

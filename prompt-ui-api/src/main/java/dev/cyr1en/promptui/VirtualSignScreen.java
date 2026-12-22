package dev.cyr1en.promptui;

import dev.cyr1en.promptui.util.ClientBlockRestoration;
import io.papermc.paper.math.BlockPosition;
import io.papermc.paper.math.Position;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * A {@link SignInputScreen} on Paper's public API. It shows the player a sign that is never placed
 * in the world and opens its editor.
 *
 * <p>The screen listens to no event. Its owner passes sign changes to {@link #submit}, and calls
 * {@link #cancel} when the server will no longer report the player's sign change.
 */
public final class VirtualSignScreen implements SignInputScreen {

  private static final int LINES = 4;

  /** The codes the server removes from the lines of a sign change. */
  private static final Pattern SERVER_STRIPPED_CODES = Pattern.compile("(?i)§[0-9A-FK-OR]");

  /** Where the server cuts the lines of a sign change, in code points. 0 or less means nowhere. */
  private static final int SERVER_LINE_LIMIT = Integer.getInteger("Paper.maxSignLength", 80);

  private final JavaPlugin plugin;
  private final Player player;
  private final String[] defaultLines;
  private final Object lifecycleLock = new Object();
  private String material = "OAK_SIGN";
  private Location signLocation;
  private InventoryView menuBehind;
  private Consumer<ScreenResult> callback;
  private Consumer<Throwable> openFailure;
  private ScheduledTask openTask;
  private ScheduledTask finishTask;
  private ClientBlockRestoration blockRestoration;
  private boolean answered;
  private boolean chunkSeen;
  private State state = State.NEW;

  private enum State {
    NEW,
    OPENING,
    OPEN,
    CLOSED
  }

  /**
   * Creates a sign screen. Nothing is sent to the player before {@link #open()}.
   *
   * @param plugin the plugin that owns the scheduled tasks
   * @param player the player who types on the sign
   * @param lines the lines the sign shows at first; only the first four are used
   */
  public VirtualSignScreen(JavaPlugin plugin, Player player, String[] lines) {
    this.plugin = plugin;
    this.player = player;
    this.defaultLines = new String[LINES];
    for (int i = 0; i < LINES; i++) {
      defaultLines[i] = i < lines.length && lines[i] != null ? lines[i] : "";
    }
  }

  /**
   * Reads {@code signMaterial} from the map. A name that is not a sign block falls back to oak.
   *
   * @param config a map of configuration key → string value
   */
  @Override
  public void configure(Map<String, String> config) {
    this.material = config.getOrDefault("signMaterial", "OAK_SIGN");
  }

  @Override
  public void open() {
    synchronized (lifecycleLock) {
      if (state != State.NEW) return;
      state = State.OPENING;
    }

    ScheduledTask scheduled;
    try {
      scheduled =
          player
              .getScheduler()
              .run(
                  plugin,
                  ignored -> openOnPlayerThread(),
                  () -> failOpen(new IllegalStateException("Player scheduler retired")));
    } catch (Throwable failure) {
      failOpen(failure);
      return;
    }
    synchronized (lifecycleLock) {
      if (state == State.OPENING) {
        openTask = scheduled;
      } else if (scheduled != null) {
        scheduled.cancel();
      }
    }
    if (scheduled == null) {
      failOpen(new IllegalStateException("Player scheduler returned no task"));
    }
  }

  private void openOnPlayerThread() {
    synchronized (lifecycleLock) {
      if (state != State.OPENING) return;
      openTask = null;
    }
    try {
      if (player.isSleeping() || player.isDead()) {
        throw new IllegalStateException(
            "The server drops sign changes of a sleeping or dead player");
      }
      var sign = createSign(material);
      var front = sign.getSide(Side.FRONT);
      for (int i = 0; i < LINES; i++) front.line(i, Component.text(defaultLines[i]));

      var location = resolveSignLocation();
      var restoration = new ClientBlockRestoration(plugin, player, location);
      synchronized (lifecycleLock) {
        signLocation = location;
        blockRestoration = restoration;
      }
      player.sendBlockChange(location, sign.getBlockData());
      player.sendBlockUpdate(location, sign);

      synchronized (lifecycleLock) {
        if (state != State.OPENING) {
          restoreClientBlock();
          return;
        }
        state = State.OPEN;
      }
      chunkSeen = location.isChunkLoaded();
      menuBehind = player.getOpenInventory();
      player.openVirtualSign(Position.block(location), Side.FRONT);
      player.getScheduler().runAtFixedRate(plugin, this::cancelIfUnreachable, null, 20, 20);
      plugin
          .getSLF4JLogger()
          .debug("Virtual sign opened: player={} pos={}", player.getName(), location);
    } catch (Throwable failure) {
      failOpen(failure);
    }
  }

  /**
   * Cancels when the server would drop the sign change without an event: the player is dead or
   * asleep, or the sign's chunk was unloaded or is in another world. Folia fires no event for a
   * world change, and no server fires one to the player for an unloaded chunk. A chunk that is
   * still loading when the sign opens can be there before the player answers.
   */
  private void cancelIfUnreachable(ScheduledTask task) {
    if (!isOpen()) {
      task.cancel();
      return;
    }
    boolean loaded = signLocation.isChunkLoaded();
    chunkSeen |= loaded;
    if (player.isDead()
        || player.isSleeping()
        || !player.getWorld().equals(signLocation.getWorld())
        || (chunkSeen && !loaded)) {
      cancel();
    }
  }

  /** Computes a position behind the player and clamps it to the world's build limits. */
  private Location resolveSignLocation() {
    var eye = player.getEyeLocation();
    var direction = eye.getDirection();
    var world = player.getWorld();
    int x = eye.getBlockX() - (int) Math.round(direction.getX() * 3.0);
    int y = Math.clamp(eye.getBlockY(), world.getMinHeight(), world.getMaxHeight() - 1);
    int z = eye.getBlockZ() - (int) Math.round(direction.getZ() * 3.0);
    return new Location(world, x, y, z);
  }

  /**
   * Builds the sign from its own block, because a hanging sign has another block-entity type than a
   * standing or wall sign. {@link Player#sendSignChange} always sends the data of a standing sign.
   */
  private static Sign createSign(String materialName) {
    var material = Material.matchMaterial(materialName);
    if (material != null
        && material.isBlock()
        && material.createBlockData().createBlockState() instanceof Sign sign) {
      return sign;
    }
    return (Sign) Material.OAK_SIGN.createBlockData().createBlockState();
  }

  /**
   * Takes a sign change of this screen's player. Call it on the player's scheduler. The first one
   * at this sign's position answers the prompt, on a later run of the player's scheduler. One from
   * another world cancels it. That is what the player had typed when they left, which the client
   * sends as the editor closes, and on Folia it can arrive before this screen noticed the move.
   *
   * @param edited the position the change was made at
   * @param lines the lines as the server reports them
   * @return whether the change was made on this sign, so that no one else may act on it
   */
  public boolean submit(BlockPosition edited, List<Component> lines) {
    synchronized (lifecycleLock) {
      if (state != State.OPEN || !edited.equals(Position.block(signLocation))) return false;
    }
    if (!player.getWorld().equals(signLocation.getWorld())) {
      cancel();
      return true;
    }
    var typed = new String[lines.size()];
    for (int i = 0; i < typed.length; i++) {
      typed[i] = asShown(i, PlainTextComponentSerializer.plainText().serialize(lines.get(i)));
    }
    var answer = String.join("\n", typed);
    finishLater(answer.isBlank() ? ScreenResult.blankInput() : ScreenResult.answer(answer));
    return true;
  }

  /**
   * Returns the default line when the player left it alone. The server reports it without its
   * colour codes and cut to the line limit, and the reader of the answer looks for the text it
   * showed.
   */
  private String asShown(int index, String line) {
    if (index >= LINES) return line;
    var shown = defaultLines[index];
    var reported = shown;
    if (SERVER_LINE_LIMIT > 0 && shown.codePointCount(0, shown.length()) > SERVER_LINE_LIMIT) {
      reported = shown.substring(0, shown.offsetByCodePoints(0, SERVER_LINE_LIMIT));
    }
    reported = SERVER_STRIPPED_CODES.matcher(reported).replaceAll("");
    return line.equals(reported) ? shown : line;
  }

  /**
   * Ends an open sign as cancelled, on the player's scheduler. For a player whose sign change the
   * server drops, so that {@link #submit} would never be called.
   */
  public void cancel() {
    finishLater(ScreenResult.cancel());
  }

  private void finishLater(ScreenResult result) {
    synchronized (lifecycleLock) {
      if (state != State.OPEN || answered) return;
      answered = true;
    }
    try {
      var task = player.getScheduler().run(plugin, ignored -> finish(result), null);
      if (task == null) {
        failOpen(new IllegalStateException("Player scheduler returned no sign-finish task"));
        return;
      }
      synchronized (lifecycleLock) {
        if (state == State.OPEN) {
          finishTask = task;
          return;
        }
      }
      task.cancel();
    } catch (Throwable failure) {
      failOpen(failure);
    }
  }

  private void finish(ScreenResult result) {
    Consumer<ScreenResult> resultCallback;
    synchronized (lifecycleLock) {
      if (state != State.OPEN) return;
      state = State.CLOSED;
      finishTask = null;
      resultCallback = callback;
      callback = null;
      openFailure = null;
    }
    restoreClientBlock();
    try {
      // This also closes the editor. A menu that opened since then has replaced the editor.
      if (player.getOpenInventory() == menuBehind) player.closeInventory();
    } catch (Throwable failure) {
      plugin.getSLF4JLogger().debug("Sign inventory cleanup failed: {}", failure.getMessage());
    }
    if (resultCallback != null) resultCallback.accept(result);
  }

  @Override
  public void close() {
    terminate(null);
  }

  private void failOpen(Throwable failure) {
    terminate(failure);
  }

  /** Ends the screen without a result, and reports the failure if there is one. */
  private void terminate(Throwable failure) {
    ScheduledTask open;
    ScheduledTask finish;
    Consumer<Throwable> failureCallback;
    synchronized (lifecycleLock) {
      if (state == State.CLOSED) return;
      state = State.CLOSED;
      open = openTask;
      finish = finishTask;
      failureCallback = failure == null ? null : openFailure;
      openTask = null;
      finishTask = null;
      callback = null;
      openFailure = null;
    }
    if (open != null) open.cancel();
    if (finish != null) finish.cancel();
    Runnable cleanup =
        () -> {
          restoreClientBlock();
          if (failureCallback != null) failureCallback.accept(failure);
        };
    // The scheduler refuses a task once the plugin is disabled or the player is gone.
    boolean scheduled;
    try {
      scheduled = player.getScheduler().run(plugin, ignored -> cleanup.run(), cleanup) != null;
    } catch (Throwable refused) {
      scheduled = false;
    }
    if (!scheduled) cleanup.run();
  }

  private void restoreClientBlock() {
    ClientBlockRestoration restoration;
    synchronized (lifecycleLock) {
      restoration = blockRestoration;
      blockRestoration = null;
    }
    if (restoration != null) restoration.restore();
  }

  @Override
  public boolean isOpen() {
    synchronized (lifecycleLock) {
      return state == State.OPEN;
    }
  }

  @Override
  public void onResult(Consumer<ScreenResult> callback) {
    this.callback = callback;
  }

  @Override
  public void onOpenFailure(Consumer<Throwable> callback) {
    this.openFailure = callback;
  }
}

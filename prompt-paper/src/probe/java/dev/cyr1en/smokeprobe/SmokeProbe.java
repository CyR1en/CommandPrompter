package dev.cyr1en.smokeprobe;

import com.destroystokyo.paper.profile.ProfileProperty;
import com.google.gson.Gson;
import dev.cyr1en.promptui.api.CommandPrompterAPI;
import dev.cyr1en.promptui.api.PromptNetwork;
import dev.cyr1en.promptui.api.PromptNetworkException;
import io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Tells scripts/network_smoke.py what happens inside a server, as one line of JSON for each thing.
 *
 * <p>{@code /probe <number> <question> <player> ...} on the console answers with the same number.
 * The other commands stand for those of a real server: they only say that they ran, and for whom.
 */
public final class SmokeProbe extends JavaPlugin implements Listener {
  private static final Gson GSON = new Gson();

  @Override
  public void onEnable() {
    getServer().getPluginManager().registerEvents(this, this);
  }

  private void say(Map<String, ?> facts) {
    getLogger().info(GSON.toJson(facts));
  }

  @Override
  public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
    if (!command.getName().equals("probe")) {
      var line = (label + " " + String.join(" ", args)).strip();
      say(Map.of("ran", line, "by", sender.getName(), "thread", ownThread(sender)));
      // A command can fail, and then its on_cancel commands have to run.
      return !Arrays.asList(args).contains("fail");
    }
    if (sender instanceof Player) return false;
    var number = Integer.parseInt(args[0]);
    var player = Bukkit.getPlayerExact(args[2]);
    if (player == null) {
      say(Map.of("re", number, "gone", true));
      return true;
    }
    Consumer<Map<String, Object>> reply =
        facts -> {
          var answer = new LinkedHashMap<String, Object>(facts);
          answer.put("re", number);
          answer.put("thread", ownThread(player));
          say(answer);
        };
    player
        .getScheduler()
        .run(
            this,
            task -> {
              try {
                answer(player, args, reply);
              } catch (RuntimeException e) {
                reply.accept(Map.of("error", e.toString()));
              }
            },
            () -> say(Map.of("re", number, "gone", true)));
    return true;
  }

  /** Whether the sender may be used on this thread. On Folia every player can have their own. */
  private static boolean ownThread(CommandSender sender) {
    return sender instanceof Player player
        ? Bukkit.isOwnedByCurrentRegion(player)
        : Bukkit.isGlobalTickThread();
  }

  private void answer(Player player, String[] args, Consumer<Map<String, Object>> reply) {
    switch (args[1]) {
      case "menu" -> reply.accept(menu(player));
      case "grant" -> {
        player.addAttachment(this, args[3], Boolean.parseBoolean(args[4]));
        reply.accept(Map.of());
      }
      case "flood" -> {
        // More than fits on the way to a client that does not read.
        var line = Component.text("x".repeat(32_000));
        for (int i = 0; i < 640; i++) player.sendMessage(line);
        reply.accept(Map.of());
      }
      case "busy" -> {
        // A server that needs this long for each tick until the player has left it.
        var millis = Long.parseLong(args[3]);
        player.getScheduler().runAtFixedRate(this, task -> work(millis), null, 1, 1);
        reply.accept(Map.of());
      }
      case "chat" -> {
        // How a menu plugin starts a command for a player.
        player.chat(String.join(" ", Arrays.copyOfRange(args, 3, args.length)));
        reply.accept(Map.of());
      }
      case "linked", "find", "players" -> {
        if (Bukkit.getPluginManager().isPluginEnabled("CommandPrompterPaper")) {
          Api.answer(player, args, reply);
        } else {
          reply.accept(Map.of("linked", false));
        }
      }
      default -> throw new IllegalArgumentException(args[1]);
    }
  }

  private static void work(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** The title and items of the menu that is open above the player's own inventory. */
  private static Map<String, Object> menu(Player player) {
    var view = player.getOpenInventory();
    var slots = new TreeMap<Integer, Map<String, Object>>();
    var top = view.getTopInventory();
    for (int slot = 0; slot < top.getSize(); slot++) {
      var item = top.getItem(slot);
      if (item != null && !item.isEmpty()) slots.put(slot, item(item));
    }
    return Map.of("menu", view.getType().name(), "title", plain(view.title()), "slots", slots);
  }

  private static Map<String, Object> item(ItemStack item) {
    var lore = item.lore() == null ? List.<Component>of() : item.lore();
    var facts = new LinkedHashMap<String, Object>();
    facts.put("item", item.getType().name());
    facts.put("name", plain(item.effectiveName()));
    facts.put("lore", lore.stream().map(SmokeProbe::plain).toList());
    if (item.getItemMeta() instanceof SkullMeta skull && skull.getPlayerProfile() != null) {
      var skin = skull.getPlayerProfile().getTextures().getSkin();
      facts.put("skin", skin == null ? "" : skin.getPath().replaceFirst(".*/", ""));
    }
    return facts;
  }

  private static String plain(Component text) {
    return PlainTextComponentSerializer.plainText().serialize(text);
  }

  /** Gives everyone a skin of their own, as the login server does on a real network. */
  @EventHandler
  public void onLogin(AsyncPlayerPreLoginEvent event) {
    var url = "http://textures.minecraft.net/texture/" + sha256(event.getName());
    var textures = "{\"textures\":{\"SKIN\":{\"url\":\"" + url + "\"}}}";
    var profile = event.getPlayerProfile();
    var value = Base64.getEncoder().encodeToString(textures.getBytes(StandardCharsets.UTF_8));
    profile.setProperty(new ProfileProperty("textures", value));
    event.setPlayerProfile(profile);
  }

  /**
   * Far away from everyone else, so that on Folia no two players share a region. Only names that
   * end in a number stand together: a crowd needs too much memory otherwise.
   */
  @EventHandler
  public void onSpawn(AsyncPlayerSpawnLocationEvent event) {
    var name = event.getConnection().getProfile().getName().replaceAll("\\d+$", "");
    var place = event.getSpawnLocation();
    place.setX(Math.floorMod(name.hashCode(), 1000) * 1000 + 0.5);
    event.setSpawnLocation(place);
  }

  private static String sha256(String text) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The plugin's API. Apart from the rest, since a server without the plugin lacks its classes. */
  private static final class Api {
    static void answer(Player player, String[] args, Consumer<Map<String, Object>> reply) {
      var network =
          Bukkit.getServicesManager()
              .getRegistration(CommandPrompterAPI.class)
              .getProvider()
              .network();
      switch (args[1]) {
        case "linked" -> reply.accept(Map.of("linked", network.linked(player)));
        case "find" ->
            whenDone(
                network.find(player, args[3]),
                reply,
                found -> Map.of("found", found.map(List::of).orElse(List.of())));
        default -> {
          var filter = args[3].equals("-") ? "" : args[3];
          var search = args[4].equals("-") ? "" : args[4];
          whenDone(
              network.players(player, new PromptNetwork.Query(search, filter, 0, 45)),
              reply,
              page ->
                  Map.of(
                      "players", page.players(),
                      "total", page.total(),
                      "silent", page.silentServers()));
        }
      }
    }

    private static <T> void whenDone(
        CompletionStage<T> stage,
        Consumer<Map<String, Object>> reply,
        Function<T, Map<String, Object>> facts) {
      stage.whenComplete(
          (value, failure) -> {
            if (failure instanceof PromptNetworkException e) {
              reply.accept(Map.of("reason", e.reason().name()));
            } else if (failure != null) {
              reply.accept(Map.of("error", failure.toString()));
            } else {
              reply.accept(facts.apply(value));
            }
          });
    }
  }
}

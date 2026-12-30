package dev.cyr1en.promptpaper.screen.server;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import dev.cyr1en.promptnetwork.Message.ListServers;
import dev.cyr1en.promptnetwork.Message.ServersResult;
import dev.cyr1en.promptnetwork.Message.ServersResult.Row;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.ScreenType;
import dev.cyr1en.promptpaper.config.sub.ControlItem;
import dev.cyr1en.promptpaper.config.sub.PlayerUiConfig;
import dev.cyr1en.promptpaper.config.sub.ServerUiConfig;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.preset.PresetGson;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.PromptDefinition;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptui.gui.Gui;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.InventoryHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.MockedStatic;

/** Runs whole command lines that ask for a server, with a proxy that has the player linked. */
abstract class ServerPromptTest extends MockBukkitTest {
  protected static final Row LOBBY = new Row("lobby", "", "", true, 3);
  protected static final Row SURVIVAL = new Row("survival", "", "", true, 12);
  protected static final Row MINIGAMES = new Row("minigames", "", "", false, 0);

  protected static final String NO_PROXY = "No proxy.";
  protected static final String NO_ANSWER = "No answer.";

  protected ScreenManager screens;
  protected PlayerUiConfig playerUi;
  protected PlayerMock player;

  /** The commands that ran, in order. */
  protected final List<String> ran = new ArrayList<>();

  /** The titles of the menus that were created, in order. */
  protected final List<Component> titles = new ArrayList<>();

  private MockedStatic<Bukkit> bukkit;

  @BeforeEach
  void setUpServerPrompts() {
    // MockBukkit implements chest creation only for legacy titles.
    bukkit = mockStatic(Bukkit.class, CALLS_REAL_METHODS);
    bukkit
        .when(
            () ->
                Bukkit.createInventory(any(InventoryHolder.class), anyInt(), any(Component.class)))
        .thenAnswer(
            call -> {
              titles.add(call.getArgument(2));
              return server.createInventory(
                  call.<InventoryHolder>getArgument(0), call.<Integer>getArgument(1));
            });
    // Listeners of earlier tests would handle each click once more.
    Gui.closeAllGuis();
    HandlerList.unregisterAll();

    playerUi = mock(PlayerUiConfig.class);
    when(playerUi.size()).thenReturn(54);
    when(playerUi.previous()).thenReturn(new ControlItem("FEATHER", 0, 3, "Previous", ""));
    when(playerUi.next()).thenReturn(new ControlItem("FEATHER", 0, 7, "Next", ""));
    when(playerUi.cancel()).thenReturn(new ControlItem("BARRIER", 0, 5, "Cancel", ""));
    when(promptConfig.playerUi()).thenReturn(playerUi);
    when(promptConfig.serverUi())
        .thenReturn(new ServerUiConfig("Compass", "%players% online", "You are here", "&cOffline"));
    when(promptConfig.getScreenMappings())
        .thenReturn(Map.of("", ScreenType.CHAT, "srv", ScreenType.SERVER, "d", ScreenType.DIALOG));

    when(i18n.get(eq("server_ui.no_proxy"), any(Player.class)))
        .thenReturn(Component.text(NO_PROXY));
    when(i18n.get(eq("server_ui.no_answer"), any(Player.class)))
        .thenReturn(Component.text(NO_ANSWER));

    var engine = new PromptEngine(plugin, scheduler);
    when(plugin.getEngine()).thenReturn(engine);
    screens = new ScreenManager(plugin, engine, new PromptFactory(plugin), scheduler);
    registerPromptHandlers(screens);
    for (var name : List.of("go", "sorry")) server.getCommandMap().register("test", command(name));

    player = createPlayer("Ann");
    player.addAttachment(plugin, "promptpaper.inline.network", true);
    network.link(player, "survival");
  }

  @AfterEach
  void clearMenus() {
    Gui.closeAllGuis();
    Gui.clearRegistry();
    bukkit.close();
  }

  private Command command(String name) {
    return new Command(name) {
      @Override
      public boolean execute(CommandSender sender, String label, String[] arguments) {
        ran.add((label + " " + String.join(" ", arguments)).strip());
        return true;
      }
    };
  }

  /** Makes this the only preset. */
  protected void preset(String json) {
    var definition = PresetGson.presetGson().fromJson(json, PromptDefinition.class);
    var registry = mock(PresetRegistry.class);
    var snapshot =
        new PresetSnapshot(Map.of(definition.id(), definition), Map.of(), Map.of(), Map.of());
    when(registry.snapshot()).thenReturn(snapshot);
    when(registry.getSnapshot()).thenReturn(snapshot);
    when(registry.getPrompt(anyString())).thenReturn(Optional.empty());
    when(registry.getPrompt(definition.id())).thenReturn(Optional.of(definition));
    when(plugin.getPresetRegistry()).thenReturn(registry);
  }

  /** The proxy answers every question at once, in pages as it does. */
  protected void proxyHas(Row... servers) {
    network.answer(ListServers.class, asked -> page(asked, servers));
  }

  protected static ServersResult page(ListServers asked, Row... servers) {
    int from = Math.min(asked.offset(), servers.length);
    int to = Math.min(from + asked.limit(), servers.length);
    return new ServersResult(asked.request(), servers.length, List.of(servers).subList(from, to));
  }

  /** Servers {@code s0}, {@code s1} and so on, all up. */
  protected static Row[] servers(int count) {
    return IntStream.range(0, count)
        .mapToObj(n -> new Row("s" + n, "", "", true, n))
        .toArray(Row[]::new);
  }

  /** Answers the oldest question that was held back. */
  protected void proxyAnswers(Row... servers) {
    var waiting = network.waiting.removeFirst();
    waiting.answer(page((ListServers) waiting.question, servers));
  }

  protected List<Integer> askedOffsets() {
    return network.sent(ListServers.class).stream().map(ListServers::offset).toList();
  }

  /** Every message the player got since the last call. */
  protected List<String> messages() {
    var texts = new ArrayList<String>();
    for (var next = player.nextComponentMessage();
        next != null;
        next = player.nextComponentMessage()) {
      texts.add(plain(next));
    }
    return texts;
  }

  protected static String plain(Component text) {
    return PlainTextComponentSerializer.plainText().serialize(text);
  }
}

package dev.cyr1en.promptpaper.hook.hooks;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.hook.HookManager;
import dev.cyr1en.promptpaper.hook.capability.ChatInputProvider;
import dev.cyr1en.promptpaper.screen.ScreenManager;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptpaper.screen.playerui.Viewer;
import dev.cyr1en.promptpaper.util.PluginLogger;
import dev.cyr1en.promptpaper.util.Scheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.draycia.carbon.api.CarbonChat;
import net.draycia.carbon.api.CarbonChatProvider;
import net.draycia.carbon.api.event.CarbonEventHandler;
import net.draycia.carbon.api.event.CarbonEventSubscriber;
import net.draycia.carbon.api.event.CarbonEventSubscription;
import net.draycia.carbon.api.event.events.CarbonChatEvent;
import net.draycia.carbon.api.users.CarbonPlayer;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.user.User;
import net.luckperms.api.model.user.UserManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CarbonChatAndLuckPermsHookTest {

  private CommandPrompter plugin;

  @BeforeEach
  void setUp() {
    plugin = mock(CommandPrompter.class);
    when(plugin.namespace()).thenReturn("commandprompterpaper");
    when(plugin.getName()).thenReturn("CommandPrompterPaper");
    when(plugin.getPluginLogger()).thenReturn(mock(PluginLogger.class));
    var configLoader = mock(PaperConfigLoader.class);
    when(configLoader.getPromptConfig()).thenReturn(mock(PromptConfig.class));
    when(plugin.getConfigLoader()).thenReturn(configLoader);
  }

  @Test
  @SuppressWarnings("unchecked")
  void carbonChatHookInterceptsActivePromptChatCancelsClearsRecipientsAndDisposesOnce()
      throws Throwable {
    var cc = mock(CarbonChat.class);
    var handler = mock(CarbonEventHandler.class);
    var subscription = mock(CarbonEventSubscription.class);
    when(cc.eventHandler()).thenReturn(handler);
    when(handler.subscribe(
            eq(CarbonChatEvent.class), eq(-100), eq(false), any(CarbonEventSubscriber.class)))
        .thenReturn(subscription);

    var screenManager = mock(ScreenManager.class);
    when(plugin.getScreenManager()).thenReturn(screenManager);
    var player = mock(Player.class);
    var playerId = UUID.randomUUID();
    when(player.getName()).thenReturn("Alex");
    when(screenManager.hasChatScreen(player)).thenReturn(true);

    try (var provider = mockStatic(CarbonChatProvider.class);
        var bukkit = mockStatic(Bukkit.class)) {
      provider.when(CarbonChatProvider::carbonChat).thenReturn(cc);
      bukkit.when(() -> Bukkit.getPlayer(playerId)).thenReturn(player);

      var manager =
          new HookManager(
              plugin,
              List.of(CarbonChatHook.DESCRIPTOR),
              "CarbonChat"::equals,
              (l, p) -> {},
              l -> {});
      manager.enableAll();

      assertTrue(manager.isActive(CarbonChatHook.ID));
      assertTrue(manager.firstProvider(ChatInputProvider.class).isPresent());

      var listenerCaptor = ArgumentCaptor.forClass(CarbonEventSubscriber.class);
      verify(handler)
          .subscribe(eq(CarbonChatEvent.class), eq(-100), eq(false), listenerCaptor.capture());

      var sender = mock(CarbonPlayer.class);
      when(sender.uuid()).thenReturn(playerId);
      var recipients = new ArrayList<Audience>(List.of(mock(Audience.class)));
      var event = mock(CarbonChatEvent.class);
      when(event.sender()).thenReturn(sender);
      doReturn(recipients).when(event).recipients();
      when(event.message()).thenReturn(Component.text("hello prompt"));

      listenerCaptor.getValue().on(event);

      verify(event).cancelled(true);
      assertTrue(recipients.isEmpty());
      verify(screenManager).handleChatInput(player, "hello prompt");

      manager.disableAll();
      manager.disableAll();
      verify(subscription, times(1)).dispose();
      assertFalse(manager.isActive(CarbonChatHook.ID));
    }
  }

  @Test
  void carbonChatHookDeclinesCleanlyWhenProviderNotInitialized() {
    when(plugin.getScreenManager()).thenReturn(mock(ScreenManager.class));
    try (var provider = mockStatic(CarbonChatProvider.class)) {
      provider
          .when(CarbonChatProvider::carbonChat)
          .thenThrow(new IllegalStateException("not ready"));

      var manager =
          new HookManager(
              plugin,
              List.of(CarbonChatHook.DESCRIPTOR),
              "CarbonChat"::equals,
              (l, p) -> {},
              l -> {});
      manager.enableAll();

      assertFalse(manager.isActive(CarbonChatHook.ID));
      assertTrue(manager.firstProvider(ChatInputProvider.class).isEmpty());
    }
  }

  @Test
  void luckPermsHookDeclinesCleanlyWhenServiceRegistrationIsMissing() {
    var services = mock(ServicesManager.class);
    when(services.getRegistration(LuckPerms.class)).thenReturn(null);
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getServicesManager).thenReturn(services);

      var manager =
          new HookManager(
              plugin,
              List.of(LuckPermsHook.DESCRIPTOR),
              "LuckPerms"::equals,
              (l, p) -> {},
              l -> {});
      manager.enableAll();

      assertFalse(manager.isActive(LuckPermsHook.ID));
      assertTrue(manager.filters().activeFilters().isEmpty());
      assertEquals(2, manager.filters().reservedFilters().size());
    }
  }

  @Test
  @SuppressWarnings({"unchecked", "rawtypes"})
  void luckPermsHookFiltersByOwnGroupAndExplicitGroupToken() {
    var luckPerms = mock(LuckPerms.class);
    var userManager = mock(UserManager.class);
    when(luckPerms.getUserManager()).thenReturn(userManager);

    var services = mock(ServicesManager.class);
    var registration = mock(RegisteredServiceProvider.class);
    when(registration.getProvider()).thenReturn(luckPerms);
    when(services.getRegistration(LuckPerms.class)).thenReturn(registration);

    var alice = mock(Player.class);
    var bob = mock(Player.class);
    var carol = mock(Player.class);
    var aliceId = UUID.randomUUID();
    var bobId = UUID.randomUUID();
    var carolId = UUID.randomUUID();
    when(alice.getUniqueId()).thenReturn(aliceId);
    when(bob.getUniqueId()).thenReturn(bobId);
    when(carol.getUniqueId()).thenReturn(carolId);

    var aliceUser = mock(User.class);
    var bobUser = mock(User.class);
    var carolUser = mock(User.class);
    when(aliceUser.getPrimaryGroup()).thenReturn("vip");
    when(bobUser.getPrimaryGroup()).thenReturn("vip");
    when(carolUser.getPrimaryGroup()).thenReturn("admin");
    when(userManager.getUser(aliceId)).thenReturn(aliceUser);
    when(userManager.getUser(bobId)).thenReturn(bobUser);
    when(userManager.getUser(carolId)).thenReturn(carolUser);

    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getServicesManager).thenReturn(services);
      bukkit.when(Bukkit::getOnlinePlayers).thenReturn((List) List.of(alice, bob, carol));

      var manager =
          new HookManager(
              plugin,
              List.of(LuckPermsHook.DESCRIPTOR),
              "LuckPerms"::equals,
              (l, p) -> {},
              l -> {});
      manager.enableAll();
      when(plugin.hooks()).thenReturn(manager);

      var cache = new HeadCache(plugin, mock(Scheduler.class));

      var ownFilters = cache.extractFilters("lpo");
      assertEquals(1, ownFilters.size());
      assertEquals(List.of(alice, bob), matching(ownFilters.getFirst(), alice));

      var groupFilters = cache.extractFilters("lpgadmin;");
      assertEquals(1, groupFilters.size());
      assertEquals(List.of(carol), matching(groupFilters.getFirst(), alice));
    }
  }

  private static List<Player> matching(CacheFilter filter, Player viewer) {
    return Bukkit.getOnlinePlayers().stream()
        .<Player>map(player -> player)
        .filter(filter.matcher(Viewer.of(viewer)))
        .toList();
  }
}

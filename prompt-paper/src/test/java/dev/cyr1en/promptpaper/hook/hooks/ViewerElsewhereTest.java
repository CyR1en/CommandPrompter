package dev.cyr1en.promptpaper.hook.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.palmergames.bukkit.config.CommentedConfiguration;
import com.palmergames.bukkit.towny.TownyAPI;
import com.palmergames.bukkit.towny.TownySettings;
import com.palmergames.bukkit.towny.object.Nation;
import com.palmergames.bukkit.towny.object.Resident;
import com.palmergames.bukkit.towny.object.Town;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.domains.DefaultDomain;
import com.sk89q.worldguard.internal.platform.WorldGuardPlatform;
import com.sk89q.worldguard.protection.ApplicableRegionSet;
import com.sk89q.worldguard.protection.managers.RegionManager;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.sk89q.worldguard.protection.regions.RegionContainer;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.hook.HookManager;
import dev.cyr1en.promptpaper.network.TestProxy;
import dev.cyr1en.promptpaper.network.TestProxy.Person;
import dev.cyr1en.promptpaper.preset.PlayerUiPrompt;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptpaper.screen.playerui.PlayerAnswers;
import dev.cyr1en.promptpaper.screen.playerui.PlayerSource;
import dev.cyr1en.promptpaper.screen.playerui.PromptPlayerSource;
import dev.cyr1en.promptpaper.screen.playerui.Viewer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.user.User;
import net.luckperms.api.model.user.UserManager;
import net.william278.husktowns.api.HuskTownsAPI;
import net.william278.husktowns.town.Member;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * The filters of the hooks for a viewer who is not on this server. Bob asks from {@code survival},
 * Ann and Al are here.
 */
class ViewerElsewhereTest extends MockBukkitTest {
  @TempDir Path folder;
  private TestProxy proxy;
  private HeadCache heads;
  private PlayerMock ann;
  private PlayerMock al;
  private Person bob;

  @BeforeEach
  void setUpProxy() throws Exception {
    when(promptConfig.skullNameFormat()).thenReturn("%s");
    heads = new HeadCache(plugin, scheduler);
    heads.registerBuiltInFilters();
    when(plugin.getHeadCache()).thenReturn(heads);
    proxy = new TestProxy(plugin, folder);
    new PlayerAnswers(plugin).listen(plugin.network());
    ann = createPlayer("Ann");
    al = createPlayer("Al");
    proxy.join(ann);
    proxy.join(al);
    bob = proxy.join("Bob", "survival");
  }

  private void enable(HookDescriptor descriptor) {
    var manager =
        new HookManager(plugin, List.of(descriptor), plugin -> true, (l, p) -> {}, l -> {});
    manager.enableAll();
    when(plugin.hooks()).thenReturn(manager);
  }

  /** Who Bob sees of the players here. */
  private String listed(String who) {
    var server = proxy.server("survival");
    server.say(
        bob, new Message.ListPlayers(1, "", 0, 45, true, true, List.of(TestProxy.HERE), who));
    var result = server.heard(Message.ListResult.class).getLast();
    assertEquals(List.of(), result.silent());
    return String.join(" ", result.rows().stream().map(Message.ListResult.Row::name).toList());
  }

  /** Whether Bob may pick this player. */
  private boolean confirmed(Player target, String who) {
    var server = proxy.server("survival");
    server.say(bob, new Message.Confirm(2, target.getUniqueId().toString(), List.of(), who));
    return server.heard(Message.ConfirmResult.class).getLast().found() != null;
  }

  private String here(PlayerMock viewer, String filter) {
    var matcher = heads.extractFilters(filter).getFirst().matcher(Viewer.of(viewer));
    return Bukkit.getOnlinePlayers().stream()
        .filter(matcher)
        .map(Player::getName)
        .sorted()
        .collect(Collectors.joining(" "));
  }

  @Test
  void townyFindsTheTownAndTheNationOfTheViewerByUuid() throws Exception {
    // Towny's classes read their settings as soon as they are loaded.
    var settings =
        mock(
            CommentedConfiguration.class,
            call -> call.getArguments().length == 2 ? call.getArgument(1) : null);
    var loaded = TownySettings.class.getDeclaredField("config");
    loaded.setAccessible(true);
    loaded.set(null, settings);
    var annsEntry = mock(Resident.class);
    when(annsEntry.getPlayer()).thenReturn(ann);
    var alsEntry = mock(Resident.class);
    when(alsEntry.getPlayer()).thenReturn(al);
    var bobsEntry = mock(Resident.class);
    var town = mock(Town.class);
    when(town.getResidents()).thenReturn(List.of(bobsEntry, annsEntry));
    var nation = mock(Nation.class);
    when(nation.getResidents()).thenReturn(List.of(bobsEntry, annsEntry, alsEntry));
    when(bobsEntry.getTownOrNull()).thenReturn(town);
    when(bobsEntry.getNationOrNull()).thenReturn(nation);
    var api = mock(TownyAPI.class);
    when(api.getResident(bob.id)).thenReturn(bobsEntry);
    try (var towny = mockStatic(TownyAPI.class)) {
      towny.when(TownyAPI::getInstance).thenReturn(api);
      enable(TownyHook.DESCRIPTOR);

      assertEquals("Ann", listed("tt"));
      assertEquals("Al Ann", listed("tn"));
      assertTrue(confirmed(ann, "tt"));
      assertFalse(confirmed(al, "tt"));
      assertEquals("", here(al, "tt"), "Al has no town");
    }
  }

  @Test
  void huskTownsFindsTheTownOfTheViewerByUuid() {
    var town = mock(net.william278.husktowns.town.Town.class);
    when(town.getMembers()).thenReturn(Map.of(bob.id, 1, ann.getUniqueId(), 1));
    var api = mock(HuskTownsAPI.class);
    when(api.getUserTown(any()))
        .thenAnswer(
            call -> {
              var user = call.<net.william278.husktowns.user.User>getArgument(0);
              return user.getUuid().equals(bob.id) && user.getUsername().equals("Bob")
                  ? Optional.of(new Member(user, town, null))
                  : Optional.empty();
            });
    try (var husk = mockStatic(HuskTownsAPI.class)) {
      husk.when(HuskTownsAPI::getInstance).thenReturn(api);
      enable(HuskTownsHook.DESCRIPTOR);

      assertEquals("Ann", listed("ht"));
      assertTrue(confirmed(ann, "ht"));
      assertFalse(confirmed(al, "ht"));
      assertEquals("", here(al, "ht"));
    }
  }

  private void enableLuckPerms(Map<UUID, String> groups) {
    var users = mock(UserManager.class);
    when(users.getUser(any(UUID.class)))
        .thenAnswer(
            call -> {
              var group = groups.get(call.<UUID>getArgument(0));
              if (group == null) return null;
              var user = mock(User.class);
              when(user.getPrimaryGroup()).thenReturn(group);
              return user;
            });
    var api = mock(LuckPerms.class);
    when(api.getUserManager()).thenReturn(users);
    var owner = MockBukkit.createMockPlugin("LuckPerms");
    server.getServicesManager().register(LuckPerms.class, api, owner, ServicePriority.Normal);
    enable(LuckPermsHook.DESCRIPTOR);
  }

  @Test
  void luckPermsListsAGroupForAnyViewerAndSendsTheViewersOwnAlong() {
    enableLuckPerms(Map.of(ann.getUniqueId(), "vip", al.getUniqueId(), "admin"));

    assertEquals("Ann", listed("lpgvip;"));
    assertTrue(confirmed(al, "lpgadmin;"));
    assertFalse(confirmed(ann, "lpgadmin;"));
    assertEquals("", listed("lpo"), "Bob's group is not known here");

    // Ann looks at the network.
    proxy
        .server("survival")
        .answer(
            Message.Query.class,
            asked -> new Message.QueryResult(asked.question(), true, List.of()));
    list("nlpo", false);
    var asked = proxy.server("survival").heard(Message.Query.class).getLast();
    assertEquals("lpgvip;", asked.who());
  }

  private PlayerSource.Answer list(String filter, boolean typed) {
    var prompt = new PlayerUiPrompt("player_ui", "group", "Who?", filter, null, null, null, true);
    var source = new PromptPlayerSource(plugin, ann, prompt, CommandOrigin.SERVER, typed, true);
    return source.page(null, 0, 45).toCompletableFuture().getNow(null);
  }

  /** LuckPerms allows any character but a space in the name of a group. */
  @ParameterizedTest
  @ValueSource(strings = {"vip;permduels.join", "vip;", "two words"})
  void aGroupNameBringsNoOtherFilterAlong(String group) {
    enableLuckPerms(Map.of(ann.getUniqueId(), group));

    list("nlpo", true);

    var asked = proxy.server("survival").heard(Message.Query.class).getLast();
    assertEquals("lpo", asked.who());
  }

  @Test
  void aTypedTagIsCheckedAsItIsSent() {
    when(i18n.get(anyString(), any(Player.class), any(Placeholder[].class)))
        .thenAnswer(call -> Component.text(call.<String>getArgument(0)));
    enableLuckPerms(Map.of(ann.getUniqueId(), "vip"));

    // The group ends the permission that has no end of its own.
    var answer = list("npermduels.joilpo", true);

    var refused = assertInstanceOf(PlayerSource.NoPage.class, answer);
    assertEquals(Component.text("player_ui.permission_filter"), refused.reason());
    assertEquals(List.of(), proxy.server("survival").heard(Message.Query.class));
  }

  /** Every region is named spawn. */
  private RegionManager region(Player member, Player owner) {
    var members = domainOf(member);
    var owners = domainOf(owner);
    var region = mock(ProtectedRegion.class);
    when(region.getMembers()).thenReturn(members);
    when(region.getOwners()).thenReturn(owners);
    var manager = mock(RegionManager.class);
    when(manager.getRegion("spawn")).thenReturn(region);
    return manager;
  }

  private static DefaultDomain domainOf(Player player) {
    var domain = mock(DefaultDomain.class);
    when(domain.contains(any(LocalPlayer.class)))
        .thenAnswer(
            call -> call.<LocalPlayer>getArgument(0).getUniqueId().equals(player.getUniqueId()));
    return domain;
  }

  @Test
  void worldGuardLooksInEveryWorldForAViewerWhoIsElsewhere() {
    var overworld = server.addSimpleWorld("world");
    var nether = server.addSimpleWorld("nether");
    server.addSimpleWorld("without_regions");
    ann.teleport(overworld.getSpawnLocation());
    al.teleport(nether.getSpawnLocation());
    var managers = Map.of(overworld, region(ann, al), nether, region(al, ann));

    var container = mock(RegionContainer.class);
    var platform = mock(WorldGuardPlatform.class);
    when(platform.getRegionContainer()).thenReturn(container);
    var worldGuard = mock(WorldGuard.class);
    when(worldGuard.getPlatform()).thenReturn(platform);
    var worldGuardPlugin = mock(WorldGuardPlugin.class);
    when(worldGuardPlugin.wrapPlayer(any(Player.class)))
        .thenAnswer(
            call -> {
              var id = call.<Player>getArgument(0).getUniqueId();
              var wrapped = mock(LocalPlayer.class);
              when(wrapped.getUniqueId()).thenReturn(id);
              return wrapped;
            });
    try (var adapter = mockStatic(BukkitAdapter.class);
        var guard = mockStatic(WorldGuard.class);
        var guardPlugin = mockStatic(WorldGuardPlugin.class)) {
      for (var world : Bukkit.getWorlds()) {
        var adapted = mock(com.sk89q.worldedit.world.World.class);
        adapter.when(() -> BukkitAdapter.adapt(world)).thenReturn(adapted);
        when(container.get(adapted)).thenReturn(managers.get(world));
      }
      guard.when(WorldGuard::getInstance).thenReturn(worldGuard);
      guardPlugin.when(WorldGuardPlugin::inst).thenReturn(worldGuardPlugin);
      enable(WorldGuardHook.DESCRIPTOR);

      assertEquals("Al Ann", listed("wgrmspawn;"));
      assertEquals("Al Ann", listed("wgrospawn;"));
      assertEquals("", listed("wgrmshop;"));
      assertTrue(confirmed(al, "wgrmspawn;"));
      assertEquals("", listed("wgr"), "Bob stands in no region here");
      assertEquals("Ann", here(ann, "wgrmspawn;"), "only the region in Ann's own world");
      assertEquals("Al", here(ann, "wgrospawn;"));
      assertEquals("Al", here(al, "wgrmspawn;"));
    }
  }

  @Test
  void worldGuardListsWhoIsInTheRegionOfTheViewer() {
    var overworld = server.addSimpleWorld("world");
    var spawn = mock(ProtectedRegion.class);
    var regions = mock(RegionManager.class);
    // The region ends at x = 10.
    when(regions.getApplicableRegions(any(BlockVector3.class)))
        .thenAnswer(
            call -> {
              var at = mock(ApplicableRegionSet.class);
              boolean inside = call.<BlockVector3>getArgument(0).getX() < 10;
              when(at.getRegions()).thenReturn(inside ? Set.of(spawn) : Set.of());
              return at;
            });
    var adapted = mock(com.sk89q.worldedit.world.World.class);
    var container = mock(RegionContainer.class);
    when(container.get(adapted)).thenReturn(regions);
    var platform = mock(WorldGuardPlatform.class);
    when(platform.getRegionContainer()).thenReturn(container);
    var worldGuard = mock(WorldGuard.class);
    when(worldGuard.getPlatform()).thenReturn(platform);
    try (var adapter = mockStatic(BukkitAdapter.class);
        var guard = mockStatic(WorldGuard.class)) {
      guard.when(WorldGuard::getInstance).thenReturn(worldGuard);
      adapter.when(() -> BukkitAdapter.adapt(overworld)).thenReturn(adapted);
      adapter
          .when(() -> BukkitAdapter.adapt(any(Location.class)))
          .thenAnswer(
              call -> {
                var at = call.<Location>getArgument(0);
                return new com.sk89q.worldedit.util.Location(
                    adapted, at.getX(), at.getY(), at.getZ());
              });
      enable(WorldGuardHook.DESCRIPTOR);

      ann.teleport(new Location(overworld, 5, 64, 0));
      al.teleport(new Location(overworld, 6, 64, 0));
      assertEquals("Al Ann", here(ann, "wgr"));

      al.teleport(new Location(overworld, 20, 64, 0));
      assertEquals("Ann", here(ann, "wgr"));
      assertEquals("", here(al, "wgr"), "Al stands in no region");
    }
  }

  @Test
  void theRegionOfTheViewerCannotBeListedOnOtherServers() {
    when(i18n.get(anyString(), any(Player.class), any(Placeholder[].class)))
        .thenAnswer(call -> Component.text(call.<String>getArgument(0)));
    enable(WorldGuardHook.DESCRIPTOR);

    var refused = assertInstanceOf(PlayerSource.NoPage.class, list("nwgr", false));

    assertEquals(Component.text("player_ui.only_here"), refused.reason());
  }
}

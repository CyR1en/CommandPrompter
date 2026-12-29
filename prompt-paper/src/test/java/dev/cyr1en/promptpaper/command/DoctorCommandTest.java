package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.google.gson.JsonParser;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.approval.ApprovalCoordinator;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.factory.PromptFactory;
import dev.cyr1en.promptpaper.hook.HookDescriptor;
import dev.cyr1en.promptpaper.hook.HookManager;
import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import dev.cyr1en.promptpaper.hook.capability.PlaceholderProvider;
import dev.cyr1en.promptpaper.i18n.PaperI18n;
import dev.cyr1en.promptpaper.item.catalog.CatalogSnapshot;
import dev.cyr1en.promptpaper.item.catalog.ItemCatalogRegistry;
import dev.cyr1en.promptpaper.network.ProxyLink;
import dev.cyr1en.promptpaper.preset.DialogPrompt;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.preset.PresetSnapshot;
import dev.cyr1en.promptpaper.preset.SharedFile;
import dev.cyr1en.promptpaper.preset.SharedPresets;
import dev.cyr1en.promptpaper.util.Scheduler;
import io.papermc.paper.ServerBuildInfo;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.yaml.snakeyaml.Yaml;

class DoctorCommandTest extends MockBukkitTest {
  @TempDir Path data;
  private DoctorCommand command;
  private CommandSender sender;
  private PromptFactory factory;
  private PluginMeta meta;

  @BeforeEach
  void setupDoctor() {
    when(plugin.getDataFolder()).thenReturn(data.toFile());
    meta = mock(PluginMeta.class);
    when(meta.getVersion()).thenReturn("3.4.1-test");
    when(plugin.getPluginMeta()).thenReturn(meta);
    var paper = mock(Server.class);
    when(paper.getMinecraftVersion()).thenReturn("26.2.1");
    when(plugin.getServer()).thenReturn(paper);
    factory = mock(PromptFactory.class);
    when(factory.providerCount()).thenReturn(1);
    when(factory.selectedProviderTarget()).thenReturn(Optional.of("26.2"));
    when(plugin.getPromptFactory()).thenReturn(factory);
    when(plugin.getEngine()).thenReturn(mock(PromptEngine.class));
    when(plugin.getApprovalCoordinator()).thenReturn(mock(ApprovalCoordinator.class));
    sender = mock(CommandSender.class);
    when(sender.hasPermission("promptpaper.doctor")).thenReturn(true);
    command = new DoctorCommand(plugin);
  }

  @Test
  void permissionGuardsBothLiteralsHelpAndDirectExecution() {
    var translations =
        spy(new PaperI18n("fr_FR", data.toFile(), getClass().getClassLoader(), plugin.getLogger()));
    when(configLoader.getI18n()).thenReturn(translations);
    var root = new PromptRootCommand(plugin);
    var source = mock(CommandSourceStack.class);
    var player = mock(Player.class);
    when(source.getSender()).thenReturn(player);
    var node = root.build().getChild("doctor");
    assertFalse(node.canUse(source));
    assertFalse(node.getChild("export").canUse(source));
    root.sendHelp(player);
    verify(translations, never()).get("command.doctor.help", player);
    assertFalse(messages(player, 1).contains("/cmdp doctor"));
    assertEquals(0, command.execute(player, false));
    assertEquals(0, command.execute(player, true));
    verify(plugin, never()).getPresetRegistry();
    verify(plugin, never()).getScheduler();

    for (String permission : List.of("promptpaper.doctor", "promptpaper.admin")) {
      clearInvocations(player, translations);
      when(player.hasPermission(permission)).thenReturn(true);
      assertTrue(node.canUse(source));
      assertTrue(node.getChild("export").canUse(source));
      root.sendHelp(player);
      verify(translations).get("command.doctor.help", player);
      var help = messages(player, 1);
      assertTrue(help.contains("/cmdp doctor [export] - Vérifier le plugin actif"), help);
      when(player.hasPermission(permission)).thenReturn(false);
    }
  }

  @Test
  void pluginDeclaresAnOperatorPermissionIncludedInAdmin() throws Exception {
    try (var file = getClass().getResourceAsStream("/paper-plugin.yml")) {
      var permissions = (Map<?, ?>) ((Map<?, ?>) new Yaml().load(file)).get("permissions");
      assertEquals("op", ((Map<?, ?>) permissions.get("promptpaper.doctor")).get("default"));
      var admin = (Map<?, ?>) permissions.get("promptpaper.admin");
      assertEquals(true, ((Map<?, ?>) admin.get("children")).get("promptpaper.doctor"));
    }
  }

  @Test
  void commandAndAliasAcceptOnlyTheFixedExportLiteral() throws Exception {
    var root = new PromptRootCommand(plugin);
    var dispatcher = new CommandDispatcher<CommandSourceStack>();
    var node = root.build();
    dispatcher.getRoot().addChild(node);
    root.aliases().forEach(alias -> dispatcher.register(Commands.literal(alias).redirect(node)));
    var source = mock(CommandSourceStack.class);
    when(source.getSender()).thenReturn(sender);
    for (String prefix : List.of("cmdp", "commandprompter")) {
      assertEquals(1, dispatcher.execute(prefix + " doctor", source));
      assertThrows(
          CommandSyntaxException.class,
          () -> dispatcher.execute(prefix + " doctor export ../../outside", source));
      assertThrows(
          CommandSyntaxException.class,
          () -> dispatcher.execute(prefix + " doctor /tmp/secret", source));
    }
    verify(plugin, never()).getScheduler();
    assertEquals(1, dispatcher.execute("cmdp doctor export", source));
    assertEquals(1, exports().size());
  }

  private void load(String settings, String validators, String category, String alias)
      throws Exception {
    Files.writeString(data.resolve("config.yml"), settings);
    Files.writeString(data.resolve("prompt-config.yml"), validators);
    var loader = new PaperConfigLoader(plugin);
    when(plugin.getConfigLoader()).thenReturn(loader);
    var file =
        Files.writeString(
            data.resolve("presets.json"),
            """
            {
              "prompts": [
                {"id":"private_preset","type":"item","prompt_text":"private_question",
                 "source":"catalog","category":"%s","behavior":{"validator":"%s"}}
              ],
              "post_commands":[{"id":"private_command","command":"say private_text {input:1}",
                  "execution_policy":"on_complete","execute_as":"console"}],
              "approval_gates":[{"id":"private_gate","target":"private_player","message":"private_message"}],
              "conditional_post_commands":[{"id":"private_branch","condition":"1 == 1",
                "execution_policy":"on_complete","if_true":{"command":"say private_action","execute_as":"console"}}]
            }
            """
                .formatted(category, alias));
    var registry = new PresetRegistry(file.toFile(), null);
    registry.reload();
    when(plugin.getPresetRegistry()).thenReturn(registry);
    var catalogs = new ItemCatalogRegistry(data.resolve("item-catalogs.yml").toFile());
    catalogs.publishReload(new CatalogSnapshot(Map.of("all", List.of())));
    when(plugin.getItemCatalogRegistry()).thenReturn(catalogs);
  }

  @Test
  void reportsActualVersionsLoadedCountsAndHealthyOptionalAbsenceWithoutTouchingFiles()
      throws Exception {
    load(
        "Geyser-Anvil-Forms: false",
        """
        Input-Validation:
          Section.with.dots:
            Alias: private_number
            Regex: '[0-9]+'
          Script:
            Alias: private_script
            JS-Expression: 'throw new Error("private_code")'
          Player:
            Alias: private_online
            Online-Player: yes
        """,
        "all",
        "private_number");
    var loader = plugin.getConfigLoader();
    var original = loader.getConfig();
    var registry = plugin.getPresetRegistry();
    var presets = registry.getSnapshot();
    // A reload or even a prepareReload() here could recreate files or replace these edits.
    Files.delete(data.resolve("prompt-config.yml"));
    Files.delete(data.resolve("presets.json"));
    Files.writeString(data.resolve("config.yml"), "broken: [");
    var info = mock(ServerBuildInfo.class);
    when(info.buildNumber()).thenReturn(OptionalInt.of(92));
    try (var build = mockStatic(ServerBuildInfo.class)) {
      build.when(ServerBuildInfo::buildInfo).thenReturn(info);
      assertEquals(1, command.execute(sender, false));
    }
    var message = messages(sender, 1);
    assertTrue(message.contains("3.4.1-test · Minecraft 26.2.1 · Server build 92"), message);
    assertTrue(message.contains("Selected UI provider for Minecraft 26.2"));
    assertTrue(message.contains("Active hooks (0)"));
    assertTrue(message.contains("PlaceholderAPI inactive · Bedrock forms disabled"));
    assertTrue(message.contains("prompts 1 · post-commands 1 · approval gates 1 · conditional 1"));
    assertTrue(message.contains("Active configuration checks passed · usable validators 3"));
    assertTrue(message.contains("All preset validators and catalog categories resolved."));
    assertFalse(message.contains("private_"));
    assertSame(original, loader.getConfig());
    assertSame(presets, registry.getSnapshot());
    assertEquals("broken: [", Files.readString(data.resolve("config.yml")));
    try (var files = Files.list(data)) {
      assertEquals(List.of(data.resolve("config.yml")), files.toList());
    }
    verify(plugin, never()).getScheduler();
  }

  @Test
  void warnsAboutBrokenReferencesAndSettingsWithoutQuotingThem() throws Exception {
    load(
        "Geyser-Anvil-Forms: true\nPrompt-Timeout: 9999\nArgument-Regex: '(.*?)'",
        """
        PlayerUI:
          Skull-Item-Model: 'private_BAD'
        Input-Validation:
          Empty:
            Alias: private_empty
          NoAlias:
            Regex: 'private_regex'
          Malformed:
            Alias: private_script
            JS-Expression: [private_value]
        """,
        "private_category",
        "private_empty");
    var file = data.resolve("presets.json");
    Files.writeString(file, Files.readString(file).replace("private_command", "private_ command"));
    plugin.getPresetRegistry().reload();
    when(factory.providerCount()).thenReturn(0);
    when(factory.selectedProviderTarget()).thenReturn(Optional.empty());
    assertEquals(1, command.execute(sender, true));
    var text = messages(sender, 2);
    assertTrue(text.contains("No matching UI provider"), text);
    assertTrue(text.contains("Check Geyser or Floodgate"));
    assertTrue(text.contains("Active configuration needs attention · usable validators 0"));
    assertTrue(text.contains("Review Syntax"));
    assertTrue(text.contains("Out-of-range settings (1)"));
    assertTrue(text.contains("Ignored item models (1)"));
    assertTrue(text.contains("Unusable validators (3)"));
    assertTrue(text.contains("Unreachable preset IDs (1)"));
    assertTrue(text.contains("Unknown validator references (1)"));
    assertTrue(text.contains("Missing catalog references (1)"));
    var json = Files.readString(exports().getFirst());
    var report = JsonParser.parseString(json).getAsJsonObject();
    assertEquals("WARNINGS", report.get("validation").getAsString());
    assertEquals("FALLBACK", report.get("bedrockForms").getAsString());
    assertEquals(
        1, report.getAsJsonObject("activeConfiguration").get("unresolvedValidators").getAsInt());
    assertFalse((text + json).contains("private_"));
    assertFalse((text + json).contains(data.toString()));
    assertFalse(json.contains("9999"));
  }

  @Test
  void countsTheClampedValuesOfBothFilesAsWrittenAtTheirLastLoad() throws Exception {
    load(
        "Prompt-Timeout: 3601\nMax-Answer-Length: 1\n",
        """
        ConfirmationUI: {GUI: {Confirm-Item: {Slot: -1}, Cancel-Item: {Slot: 26}}}
        DialogUI: {Defaults: {Text: {Width: '1025'}}}
        """,
        "all",
        "private_unknown");
    assertEquals(3, DoctorReport.capture(plugin).activeConfiguration().clampedValues());

    Files.writeString(data.resolve("config.yml"), "Prompt-Timeout: 3600\n");
    assertEquals(3, DoctorReport.capture(plugin).activeConfiguration().clampedValues());
    plugin.getConfigLoader().reload();
    assertEquals(2, DoctorReport.capture(plugin).activeConfiguration().clampedValues());
  }

  @Test
  void checksEveryValidatorReferenceExposedByADialog() throws Exception {
    load("{}", "Input-Validation: {Number: {Alias: ok, Regex: '[0-9]'}}", "all", "ok");
    var dialog = mock(DialogPrompt.class);
    when(dialog.validatorAliases()).thenReturn(List.of("private_row", "ok", "private_row"));
    var registry = mock(PresetRegistry.class);
    var snapshot = new PresetSnapshot(Map.of("private_id", dialog), Map.of(), Map.of(), Map.of());
    when(registry.getSnapshot()).thenReturn(snapshot);
    when(plugin.getPresetRegistry()).thenReturn(registry);

    var report = DoctorReport.capture(plugin);
    assertEquals(DoctorReport.Validation.WARNINGS, report.validation());
    assertEquals(1, report.activeConfiguration().validators());
    assertEquals(2, report.activeConfiguration().unresolvedValidators());
    var text = plain(DoctorCommand.render(plugin.getConfigLoader().getI18n(), report));
    assertTrue(text.contains("Unknown validator references (2)"), text);
    assertFalse(text.contains("private_"));
  }

  @Test
  void capabilitiesComeFromPublishedHooksAndNeverProbeAPlayer() throws Exception {
    load(
        "Geyser-Anvil-Forms: true",
        "Input-Validation: {Number: {Alias: ok, Regex: '[0-9]'}}",
        "all",
        "ok");
    var papi = mock(PlaceholderProvider.class);
    var forms = mock(BedrockFormProvider.class);
    var manager =
        new HookManager(
            plugin,
            List.of(
                HookDescriptor.standalone("placeholderapi")
                    .activate(
                        ctx -> {
                          ctx.provide(PlaceholderProvider.class, papi);
                          return true;
                        })
                    .build(),
                HookDescriptor.standalone("geyser")
                    .activate(
                        ctx -> {
                          ctx.provide(BedrockFormProvider.class, forms);
                          return true;
                        })
                    .build(),
                HookDescriptor.standalone("private_untrusted").activate(ctx -> true).build()),
            ignored -> true,
            (listener, owner) -> {},
            listener -> {});
    manager.enableAll();
    when(plugin.hooks()).thenReturn(manager);
    var player = mock(Player.class);
    var entityScheduler = mock(EntityScheduler.class);
    when(player.getScheduler()).thenReturn(entityScheduler);
    when(player.hasPermission("promptpaper.admin")).thenReturn(true);
    command.execute(player, true);
    var text = messages(player, 1);
    assertTrue(text.contains("PlaceholderAPI, Geyser-Spigot"), text);
    assertTrue(text.contains("PlaceholderAPI ready · Bedrock forms ready"));
    assertFalse(text.contains("private_"));
    ArgumentCaptor<Consumer<ScheduledTask>> reply = ArgumentCaptor.captor();
    verify(entityScheduler).run(eq(plugin), reply.capture(), any());
    reply.getValue().accept(mock(ScheduledTask.class));
    assertTrue(messages(player, 2).contains("Saved doctor-"));
    assertFalse(Files.readString(exports().getFirst()).contains("private_"));
    verifyNoInteractions(papi, forms);
    verify(player, never()).getUniqueId();
    verify(player, never()).getName();

    manager.deactivate("geyser");
    assertEquals(DoctorReport.BedrockForms.FALLBACK, DoctorReport.capture(plugin).bedrockForms());
    manager.deactivate("placeholderapi");
    assertFalse(DoctorReport.capture(plugin).placeholderApi());
  }

  @ParameterizedTest
  @CsvSource({
    "LINKED, Network linked",
    "SILENT, install this plugin on the proxy",
    "WRONG_KEY, Copy network.key",
    "OTHER_VERSION, Update the older side",
    "OTHER_ID, player forwarding is off",
    "SWITCHED_OFF, set Network.Enabled to true",
    "NOBODY, nobody is online",
  })
  void saysHowTheServerStandsWithTheProxy(ProxyLink.Contact contact, String expected)
      throws Exception {
    load("{}", "{}", "all", "private_unknown");
    var link = mock(ProxyLink.class);
    when(link.contact()).thenReturn(contact);
    when(plugin.getProxyLink()).thenReturn(link);
    command.execute(sender, true);
    assertTrue(messages(sender, 2).contains(expected));
    var json = JsonParser.parseString(Files.readString(exports().getFirst())).getAsJsonObject();
    assertEquals(contact.name(), json.get("network").getAsString());
  }

  @Test
  void missingOrFailedChecksAreNotReportedAsZeroOrSuccess() throws Exception {
    load("{}", "{}", "private_category", "private_unknown");
    when(plugin.getItemCatalogRegistry()).thenReturn(null);
    when(plugin.getApprovalCoordinator()).thenReturn(null);
    when(plugin.getPromptFactory()).thenReturn(null);
    when(plugin.getEngine().activeSessionCount())
        .thenThrow(new IllegalStateException("private_error"));
    when(plugin.hooks()).thenReturn(null);
    var report = DoctorReport.capture(plugin);
    assertEquals(DoctorReport.Validation.INCOMPLETE, report.validation());
    assertNull(report.activeConfiguration().unresolvedCategories());
    assertEquals(1, report.activeConfiguration().unresolvedValidators());
    assertNull(report.placeholderApi());
    assertNull(report.pendingApprovals());
    assertNull(report.activeSessions());
    var text = plain(DoctorCommand.render(plugin.getConfigLoader().getI18n(), report));
    assertTrue(text.contains("Active sessions ? · pending approvals ?"));
    assertTrue(text.contains("UI provider status unavailable"));
    assertTrue(text.contains("Preset reference checks incomplete"));
    assertFalse(text.contains("checks passed"));
    assertFalse(text.contains("private_error"));
    when(plugin.getEngine().isReloadInProgress()).thenReturn(true);
    assertNull(DoctorReport.capture(plugin).activeConfiguration());
    verify(plugin.getEngine(), never()).beginReload();
    verify(plugin.getEngine(), never()).endReload();
  }

  @Test
  void exportOnlyWritesTheCapturedReportOffThreadAndRoutesFeedbackBack() throws Exception {
    var main = mock(Scheduler.class);
    when(plugin.getScheduler()).thenReturn(main);
    var override =
        Files.createDirectory(data.resolve("locales")).resolve("messages_en_US.properties");
    Files.writeString(override, "command.doctor.activity=private_local_message");
    load("{}", "{}", "all", "private_unknown");
    when(meta.getVersion())
        .thenReturn("3.4.0-/srv/private_server 123e4567-e89b-12d3-a456-426614174000");
    when(plugin.getServer().getMinecraftVersion()).thenReturn("26.1\nprivate_token");
    when(factory.selectedProviderTarget()).thenReturn(Optional.of("26.1-<red>private_tag"));
    when(plugin.getEngine().activeSessionCount()).thenReturn(7);
    assertEquals(1, command.execute(sender, true));
    assertEquals(List.of(), exports());
    assertTrue(messages(sender, 1).contains("private_local_message"));
    when(plugin.getEngine().activeSessionCount()).thenReturn(0);
    var work = ArgumentCaptor.forClass(Runnable.class);
    verify(main).runAsync(work.capture());
    work.getValue().run();
    verify(sender, times(1)).sendMessage(any(Component.class));
    var files = exports();
    assertEquals(1, files.size());
    var name = files.getFirst().getFileName().toString();
    assertTrue(name.matches("doctor-[0-9]+\\.json"));
    var json = Files.readString(files.getFirst());
    assertFalse(json.contains("private_"));
    assertFalse(json.contains("123e4567"));
    assertFalse(json.contains(data.toString()));
    var report = JsonParser.parseString(json).getAsJsonObject();
    assertTrue(report.get("pluginVersion").isJsonNull());
    assertTrue(report.get("minecraftVersion").isJsonNull());
    assertTrue(report.getAsJsonObject("uiProvider").get("target").isJsonNull());
    assertEquals(7, report.get("activeSessions").getAsInt());
    verify(main).runSync(work.capture());
    work.getValue().run();
    var replies = messages(sender, 2);
    assertTrue(replies.contains("Saved " + name));
    assertFalse(replies.contains(data.toString()));
    assertFalse(replies.contains("private_server"));
    assertFalse(replies.contains("private_token"));
    assertFalse(replies.contains("private_tag"));
  }

  @Test
  void rconGetsTheSnapshotImmediatelyAndTheConsoleGetsTheSaveResult() throws Exception {
    load("{}", "{}", "all", "private_unknown");
    var remote = mock(RemoteConsoleCommandSender.class);
    var console = mock(ConsoleCommandSender.class);
    when(plugin.getServer().getConsoleSender()).thenReturn(console);
    when(remote.hasPermission("promptpaper.doctor")).thenReturn(true);
    command.execute(remote, true);
    assertTrue(messages(remote, 1).contains("CommandPrompterPaper"));
    assertTrue(messages(console, 1).contains("Saved doctor-"));
  }

  @Test
  void exportDoesNotFollowSymlinksOrLeakPathsOnFailure() throws Exception {
    load("{}", "{}", "all", "private_unknown");
    var target = Files.createDirectory(data.resolve("private_target"));
    var link = Files.createSymbolicLink(data.resolve("private_link"), target);
    when(plugin.getDataFolder()).thenReturn(link.toFile());
    command.execute(sender, true);
    var replies = messages(sender, 2);
    assertTrue(replies.contains("Could not confirm that the report was saved"));
    assertFalse(replies.contains(data.toString()));
    assertFalse(replies.contains("private_"));
    try (var files = Files.list(target)) {
      assertTrue(files.findAny().isEmpty());
    }
  }

  @Test
  void saysWhetherTheNetworksPresetsAreUsed() throws Exception {
    load("{}", "{}", "all", "private_number");
    var registry = plugin.getPresetRegistry();
    assertFalse(doctorText().contains("proxy"));

    var post =
        "{\"id\":\"shared\",\"command\":\"say hi\",\"execution_policy\":\"on_complete\","
            + "\"execute_as\":\"player\"}";
    var file = "{\"post_commands\":[" + post + "]}";
    SharedFile.use(registry, file);
    var text = doctorText();
    assertTrue(text.contains("post-commands 2"), text);
    assertTrue(text.contains("Shared presets from the proxy are in use"), text);
    assertFalse(text.contains("presets.json replaces"), text);

    SharedFile.use(registry, file.replace("shared", "private_command"));
    text = doctorText();
    assertTrue(text.contains("this server’s own presets.json replaces: 1"), text);
    assertFalse(text.contains("private_command"), text);
    SharedFile.use(registry, file);

    registry.offerShared("another file");
    text = doctorText();
    assertTrue(text.contains("post-commands 2"), text);
    assertTrue(text.contains("has not arrived here yet"), text);

    var broken = "{\"post_commands\":[{\"id\":\"private_id\"}]}";
    assertThrows(PresetRegistry.PresetLoadException.class, () -> SharedFile.use(registry, broken));
    assertEquals(SharedPresets.Status.REFUSED, DoctorReport.capture(plugin).presets().shared());
    text = doctorText();
    assertTrue(text.contains("post-commands 2"), text);
    assertTrue(text.contains("has a mistake"), text);
    assertFalse(text.contains("private_id"), text);
  }

  /** The network's file is written in the default syntax. */
  @Test
  void saysThatAServerWithItsOwnTemplateSyntaxDoesNotUseThem() throws Exception {
    load("{}", "{}", "all", "private_number");
    var syntax = new TemplateSyntax("[", "]", ":", "\\");
    var registry = new PresetRegistry(data.resolve("presets.json").toFile(), null, () -> syntax);
    registry.reload();
    when(plugin.getPresetRegistry()).thenReturn(registry);
    SharedFile.use(registry, "{}");
    var text = doctorText();
    assertTrue(text.contains("They need the default Syntax.Template"), text);
  }

  private String doctorText() {
    var i18n = plugin.getConfigLoader().getI18n();
    return plain(DoctorCommand.render(i18n, DoctorReport.capture(plugin)));
  }

  @Test
  void allBundlesProvideTheSameDoctorKeysAndPlaceholders() throws Exception {
    var defaults = doctorMessages("en_US");
    assertTrue(defaults.containsKey("command.doctor.help"));
    for (var language :
        List.of("es_ES", "fr_FR", "ja_JP", "ko_KR", "pirate", "pl_PL", "pt_BR", "tl_PH", "zh_CN")) {
      assertEquals(defaults, doctorMessages(language), language);
    }
  }

  private static Map<String, List<String>> doctorMessages(String locale) throws Exception {
    var properties = new Properties();
    try (var stream =
        DoctorCommandTest.class.getResourceAsStream("/messages_" + locale + ".properties")) {
      assertNotNull(stream);
      properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }
    var tokens = Pattern.compile("%\\w+%");
    return properties.stringPropertyNames().stream()
        .filter(key -> key.startsWith("command.doctor."))
        .collect(
            Collectors.toMap(
                key -> key,
                key ->
                    tokens
                        .matcher(properties.getProperty(key))
                        .results()
                        .map(match -> match.group())
                        .sorted()
                        .toList()));
  }

  private List<Path> exports() throws Exception {
    try (var files = Files.list(data)) {
      return files.filter(path -> path.getFileName().toString().startsWith("doctor-")).toList();
    }
  }

  private static String messages(CommandSender sender, int count) {
    var sent = ArgumentCaptor.forClass(Component.class);
    verify(sender, times(count)).sendMessage(sent.capture());
    return sent.getAllValues().stream()
        .map(DoctorCommandTest::plain)
        .collect(Collectors.joining("\n"));
  }

  private static String plain(Component message) {
    return PlainTextComponentSerializer.plainText().serialize(message);
  }
}

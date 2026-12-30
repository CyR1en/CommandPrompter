package dev.cyr1en.promptpaper.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Decision;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.command.ApprovalAnswerCommand;
import dev.cyr1en.promptpaper.command.CancelCommand;
import dev.cyr1en.promptpaper.command.ReloadCommand;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.testutil.QueuedPlayerMock;
import dev.cyr1en.promptpaper.testutil.QueuedServerMock;
import dev.cyr1en.promptpaper.testutil.RealPlugin;
import dev.cyr1en.promptpaper.testutil.TestPlayerMock;
import dev.cyr1en.promptui.api.CommandPrompterAPI;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.regex.Pattern;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.metadata.FixedMetadataValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

/**
 * Several players do random things on several servers, while messages come late, in bursts or not
 * at all. Whatever happens, a command runs once or not at all, what belongs to it runs only then,
 * and nothing is left over.
 *
 * <p>Every command has a number of its own as its last word, by which the commands that ran are
 * known again. A failure names the seed and prints what was done with it.
 *
 * <p>With an even seed every player has a thread of their own, as they can on Folia, and no other
 * thread may touch them.
 */
class RandomPlayTest {
  private static final int RUNS = 30;
  private static final int STEPS = 150;

  /** Longer than anything here waits for. */
  private static final int ALL_LIMITS = 20 * 90;

  private static final List<String> NAMES = List.of("Ann", "Bob", "Cid", "Dan", "Eve");
  private static final List<String> OPEN = List.of(TestProxy.HERE, "survival", "games");

  private static final String CONFIG =
      """
      menu-commands: [tpa]
      servers:
        staff: {hidden: true}
      """;

  private static final String PRESETS =
      """
      {
        "post_commands": [
          {"id": "done", "command": "done {1}", "execution_policy": "on_complete",
           "execute_as": "console"},
          {"id": "log", "command": "log {1}", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "proxy"},
          {"id": "there", "command": "there {1}", "execution_policy": "on_complete",
           "execute_as": "console", "run_on": "{0.server}"},
          {"id": "sorry", "command": "sorry {1}", "execution_policy": "on_cancel",
           "execute_as": "console", "run_on": "proxy"}
        ],
        "approval_gates": [
          {"id": "ask", "target": "{0}", "message": "Trade?", "timeout": 20,
           "on_deny": {"command": "denied {1}", "execute_as": "console", "run_on": "proxy"}}
        ]
      }
      """;

  /** The number in place of the # belongs to the command. */
  private static final List<String> LINES =
      List.of(
          "tell <p:Who #?> <Say what #?> <!note #> <!!pity #>",
          "tell <p:n:Who #?> <Say what #?> <!@log> <!@there> <!!pity #>",
          "tell <Say what #?> #",
          "tell <d:text:Say what #?> # <!!pity #>",
          "tpa <p:n:Who #? -follow> # <!!pity #>",
          "tpa <p:n:Who #? -follow> <Why #?> <!@log> <!@there> <!!pity #>",
          "trade <p:n:With #?> <What #?> <!gate:@ask> <!note #> <!!pity #>",
          "trade <p:n:With #?> <What #?> <!gate:@ask> <!@log> <!@there> <!@sorry>",
          "trade <p:n:With #? -follow> <What #?> <!gate:@ask> <!@log> <!!pity #>",
          "msg <p:Who #?> <Say what #?> <!@log> <!@there> <!!pity #>",
          "msg <p:Who #?> <Say what #?> <!gate:@ask> <!note #> <!!pity #>",
          "server <srv:Where #?> <Say what #?> <!@done> <!note #> <!!pity #>",
          "msg nobody #");

  private static final Pattern NUMBER = Pattern.compile("\\d{4,}");
  private static final List<String> MAIN = List.of("tell", "tpa", "trade", "msg", "server");
  private static final List<String> AFTER_HERE = List.of("note", "done");
  private static final List<String> AFTER = List.of("note", "done", "log", "there");
  private static final List<String> INSTEAD = List.of("pity", "sorry");

  @TempDir Path folder;

  @AfterEach
  void stopServer() {
    if (MockBukkit.isMocked()) MockBukkit.unmock();
  }

  @Test
  void aCommandRunsOnceOrNotAtAllAndNothingIsLeftOver() throws Exception {
    for (int seed = 1; seed <= RUNS; seed++) {
      var play = new Play(seed, Files.createDirectory(folder.resolve("" + seed)));
      try {
        play.run();
      } catch (Throwable failed) {
        play.story.forEach(System.out::println);
        throw new AssertionError("with seed " + seed + ": " + failed.getMessage(), failed);
      } finally {
        MockBukkit.unmock();
      }
    }
  }

  /** What became of one command. */
  private static final class Line {
    final String text;
    final Map<String, Integer> ran = new TreeMap<>();
    boolean saidNotRun;

    /** Whether it failed where it ran. */
    boolean failed;

    /** Whether the player heard that nobody knows if it ran. */
    boolean unsure;

    /** Whether something came between it and what belongs to it, such as a reload. */
    boolean disturbed;

    Line(String text) {
      this.text = text;
    }

    int count(List<String> labels) {
      return labels.stream().mapToInt(label -> ran.getOrDefault(label, 0)).sum();
    }

    boolean isOver() {
      return count(MAIN) > 0 || saidNotRun;
    }

    /** Whether the server with the prompt has to hear of it if the command fails. */
    boolean isForTheProxy() {
      return text.startsWith("msg ") || text.startsWith("server ");
    }

    @Override
    public String toString() {
      return text + " ran " + ran;
    }
  }

  /** Someone who comes and goes. */
  private static final class Visitor {
    final String name;
    TestProxy.Person person;
    boolean vanished;
    long vanishedSince;

    /** The number of the command they were last prompted for. */
    int current;

    /** The same when the server was last reloaded. It tells them a little later. */
    int interrupted;

    /** The number of the last command that they went after someone with, from another server. */
    int followed;

    Inventory menu;
    long deadSince = -1;
    long doneSince = -1;

    /** Whether nothing keeps them from starting the command they are typing. */
    boolean wasFree;

    Visitor(String name) {
      this.name = name;
    }

    TestPlayerMock here() {
      return person == null ? null : person.player();
    }
  }

  private static final class Play {
    final List<String> story = new ArrayList<>();
    final Random random;
    final QueuedServerMock server;
    final CommandPrompter plugin;
    final TestProxy proxy;
    final Map<Integer, Line> lines = new HashMap<>();
    final List<Visitor> visitors = new ArrayList<>();
    final Map<Long, Integer> asked = new HashMap<>();
    final List<CompletableFuture<?>> looked = new ArrayList<>();
    final Map<String, Integer> before;
    final int tasksBefore;
    final TestProxy.Person sam;
    int numbers = 1000;
    int longest;
    long reloaded = -100;
    AssertionError wrong;

    Play(int seed, Path folder) throws Exception {
      random = new Random(seed);
      server = MockBukkit.mock(new QueuedServerMock(seed % 2 == 0));
      var config = "Prompt-Timeout: 20\nFancy-Logger: false\n";
      plugin = RealPlugin.load(server, Map.of("config.yml", config));
      plugin.getLogger().setLevel(Level.OFF);
      RealPlugin.enable(plugin);
      proxy = new TestProxy(plugin, folder);
      proxy.players = person -> player(person.name, person.id);
      proxy.write("config.yml", CONFIG);
      proxy.write("presets.json", PRESETS);
      for (var label : List.of("tell", "tpa", "trade", "note", "done", "pity", "there")) {
        hereRuns(label);
      }
      proxy.command("msg");
      proxy.command(
          "server",
          (person, line) -> {
            var to = line.split(" ")[1];
            if (!proxy.down.contains(to)) proxy.send(person, to);
          });
      for (var name : List.of("survival", "games", "staff")) simulate(name);
      for (var name : NAMES) visitors.add(new Visitor(name));
      come(visitors.getFirst(), TestProxy.HERE); // fetches the shared presets
      pass(20);
      quit(visitors.getFirst());
      pass(ALL_LIMITS);
      before = sizes();
      tasksBefore = tasks();
      proxy.lag = this::lag;
      proxy.others = this::others;
      proxy.works = this::works;
      sam = proxy.join(id("Sam"), "Sam", "staff");
    }

    // ---- The servers ------------------------------------------------------------------------

    private TestPlayerMock player(String name, UUID id) {
      var player = new QueuedPlayerMock(server, name, id);
      var vanished = visitors.stream().anyMatch(v -> v.name.equals(name) && v.vanished);
      player.setMetadata("vanished", new FixedMetadataValue(plugin, vanished));
      player.addAttachment(plugin, "promptpaper.use", true);
      player.addAttachment(plugin, "promptpaper.inline.network", true);
      player.addAttachment(plugin, ActionProvenance.CONSOLE_PERMISSION, true);
      return player;
    }

    private void hereRuns(String label) {
      server
          .getCommandMap()
          .register(
              "test",
              new Command(label) {
                @Override
                public boolean execute(CommandSender sender, String label, String[] args) {
                  ran(label + " " + String.join(" ", args));
                  return true;
                }
              });
    }

    private void simulate(String name) {
      proxy
          .server(name)
          .answer(
              Message.Check.class,
              check -> sometimes(5) ? null : new Message.CheckResult(check.question(), true))
          .answer(
              Message.RunHere.class,
              command -> {
                boolean works = !sometimes(20);
                lines.get(number(command.line())).failed = !works;
                ran(command.line());
                return sometimes(10) ? null : new Message.RanHere(command.number(), works);
              })
          .answer(
              Message.ActionsHere.class,
              action -> {
                ran("there " + String.join(" ", action.values()));
                return null;
              })
          .answer(
              Message.AskTarget.class,
              question ->
                  sometimes(30)
                      ? null
                      : new Message.Answer(
                          question.question(),
                          one(List.of(Decision.YES, Decision.YES, Decision.NO, Decision.BUSY))))
          .answer(
              Message.AskResult.class,
              result -> {
                int times = asked.merge(result.request(), 1, Integer::sum);
                expect(times == 1, () -> "a question was answered twice");
                return null;
              })
          .answer(
              Message.FollowResult.class,
              result -> {
                var line = lines.get((int) result.request());
                expect(line.count(MAIN) == 0, () -> "ran, and was said not to: " + line);
                line.saidNotRun = true;
                return null;
              })
          .answer(
              Message.ListResult.class,
              result -> {
                result
                    .rows()
                    .forEach(row -> expect(!row.name().equals("Sam"), () -> "Sam is hidden"));
                return null;
              });
    }

    /** Remembers what is wrong, because the plugin catches whatever a command throws. */
    private void expect(boolean right, Supplier<String> wrong) {
      if (!right && this.wrong == null) this.wrong = new AssertionError(wrong.get());
    }

    /** What ran on the proxy, which only keeps lists of it. */
    private void ranOnProxy() {
      while (!proxy.ran.isEmpty()) note(proxy.ran.removeFirst().split(": ", 2)[1]);
      while (!proxy.console.isEmpty()) note(proxy.console.removeFirst());
    }

    private void ran(String line) {
      ranOnProxy();
      note(line);
    }

    private void note(String line) {
      story.add(now() + "   ran " + line);
      var label = line.split(" ")[0];
      int number = number(line);
      var known = lines.get(number);
      known.ran.merge(label, 1, Integer::sum);
      // Before the greeting nobody is asked anything, and the proxy runs its command as it is.
      if (line.contains("<")) known.disturbed = true;
      int main = known.count(MAIN);
      expect(known.ran.get(label) == 1, () -> label + " ran twice: " + known);
      expect(main <= 1, () -> "the command ran twice: " + known);
      if (AFTER.contains(label)) {
        expect(main == 1 && !known.failed, () -> label + " ran without a success: " + known);
      }
      expect(
          main == 0 || known.count(INSTEAD) == 0 || known.failed && known.isForTheProxy(),
          () -> "ran, and was given up: " + known);
      expect(main == 0 || !known.saidNotRun, () -> "was said not to run: " + known);
      nobodyKnew(known);
    }

    /** Then this server runs neither what belongs to a success nor what belongs to a failure. */
    private void nobodyKnew(Line line) {
      expect(
          !line.unsure || line.count(INSTEAD) + line.count(AFTER_HERE) == 0,
          () -> "nobody knew whether it ran: " + line);
    }

    /** The last number in it. */
    private static int number(String line) {
      var numbers = NUMBER.matcher(line).results().toList();
      return Integer.parseInt(numbers.getLast().group());
    }

    // ---- Chance -----------------------------------------------------------------------------

    private boolean sometimes(int percent) {
      return random.nextInt(100) < percent;
    }

    private <T> T one(List<T> of) {
      return of.get(random.nextInt(of.size()));
    }

    /** Everything after a late message on the same connection comes in a burst behind it. */
    private int lag() {
      if (!sometimes(15)) return 0;
      return sometimes(90) ? random.nextInt(8) : random.nextInt(Math.max(1, longest));
    }

    /** How many ticks a message takes at most. */
    private int slowest() {
      return 8 + longest;
    }

    /** Another plugin on the proxy may cancel a command, or take longer than the proxy waits. */
    private CompletionStage<String> others(String line) {
      if (sometimes(5)) return CompletableFuture.completedFuture(null);
      if (!sometimes(10)) return CompletableFuture.completedFuture(line);
      var answer = new CompletableFuture<String>();
      proxy.later(() -> answer.complete(line), 50 * random.nextInt(80));
      return answer;
    }

    /** A command of the proxy may fail, or take longer than the proxy waits with its answer. */
    private CompletionStage<Boolean> works(String line) {
      boolean works = !sometimes(20);
      int ticks = one(List.of(0, 0, 0, 10, 30));
      // The one that takes too long counts as done.
      lines.get(number(line)).failed = !works && ticks < 20;
      var over = new CompletableFuture<Boolean>();
      if (ticks == 0) over.complete(works);
      else proxy.later(() -> over.complete(works), 50 * ticks);
      return over;
    }

    private long now() {
      return Bukkit.getCurrentTick();
    }

    // ---- What players do --------------------------------------------------------------------

    void run() throws Exception {
      // Up to twenty seconds. After twelve, a server gives up a move that can still happen.
      longest = one(List.of(1, 40, 100, 200, 400));
      for (int i = 0; i < STEPS; i++) {
        step();
        check();
        pass(one(List.of(0, 0, 1, 1, 2, 5, 20, one(List.of(40, 300)))));
      }
      proxy.lag = () -> 0;
      everyoneCanGoOn();
      for (var visitor : visitors) if (visitor.person != null) quit(visitor);
      proxy.quit(sam);
      pass(ALL_LIMITS);
      nothingIsLeft();
      nothingIsMissing();
    }

    private void pass(int ticks) {
      for (int i = 0; i < ticks; i++) {
        server.getScheduler().performOneTick();
        listen();
      }
      check();
    }

    private void step() throws Exception {
      var visitor = one(visitors);
      if (visitor.person == null) {
        come(visitor, one(List.of(TestProxy.HERE, TestProxy.HERE, "survival", "games")));
        return;
      }
      int what = random.nextInt(100);
      if (what < 3) {
        quit(visitor);
      } else if (what < 9) {
        go(visitor, one(OPEN));
      } else if (what < 13) {
        vanish(visitor);
      } else if (what < 15) {
        tell("reload here");
        reloaded = now();
        for (var each : visitors) {
          each.interrupted = each.current;
          disturb(each);
        }
        var reload = new ReloadCommand(plugin);
        server.asConsole(() -> reload.executeReload(server.getConsoleSender()));
      } else if (what < 17) {
        tell("reload the proxy");
        visitors.forEach(this::disturb);
        proxy.write("config.yml", CONFIG);
      } else if (what < 18) {
        tell("other presets");
        visitors.forEach(this::disturb);
        proxy.write("presets.json", PRESETS + " ".repeat(random.nextInt(3)));
      } else if (what < 21) {
        var down = one(List.of("survival", "games"));
        tell(down + " goes down or up");
        if (!proxy.down.remove(down)) proxy.down.add(down);
      } else if (what < 23) {
        var slow = one(List.of("survival", "games"));
        tell(slow + " hangs or not");
        if (!proxy.hanging.remove(slow)) proxy.hanging.add(slow);
      } else if (visitor.here() != null) {
        server.as(visitor.here(), () -> playHere(visitor));
      } else {
        playThere(visitor);
      }
    }

    private void tell(String what) {
      story.add(now() + " " + what);
    }

    private void come(Visitor visitor, String to) {
      tell(visitor.name + " comes to " + to);
      visitor.vanished = false;
      visitor.person =
          to.equals(TestProxy.HERE)
              ? comeHere(visitor)
              : proxy.join(id(visitor.name), visitor.name, to);
    }

    private TestProxy.Person comeHere(Visitor visitor) {
      var player = player(visitor.name, id(visitor.name));
      server.addPlayer(player);
      return proxy.join(player);
    }

    private static UUID id(String name) {
      return UUID.nameUUIDFromBytes(name.getBytes());
    }

    private void go(Visitor visitor, String to) {
      if (to.equals(visitor.person.server())) return;
      tell(visitor.name + " goes to " + to);
      proxy.send(visitor.person, to);
    }

    /** From now on, what belongs to their last command may be lost. */
    private void disturb(Visitor visitor) {
      var line = lines.get(visitor.current);
      if (line != null) line.disturbed = true;
    }

    private void quit(Visitor visitor) {
      tell(visitor.name + " quits");
      disturb(visitor);
      proxy.quit(visitor.person);
      visitor.person = null;
    }

    private void vanish(Visitor visitor) {
      if (visitor.here() == null && !greeted(visitor)) return;
      visitor.vanished = !visitor.vanished;
      visitor.vanishedSince = now();
      tell(visitor.name + (visitor.vanished ? " vanishes" : " is back"));
      show(visitor);
    }

    private void show(Visitor visitor) {
      // Also for the next server, which has to know it from the start.
      visitor.person.look = TestProxy.look(!visitor.vanished, "", "");
      if (visitor.here() != null) {
        visitor.here().setMetadata("vanished", new FixedMetadataValue(plugin, visitor.vanished));
      } else {
        proxy.server(visitor.person.server()).say(visitor.person, visitor.person.look);
      }
    }

    private boolean greeted(Visitor visitor) {
      return proxy.server(visitor.person.server()).greeted(visitor.person);
    }

    // ---- What players do on the simulated servers -------------------------------------------

    private void playThere(Visitor visitor) {
      if (!greeted(visitor)) return;
      var there = proxy.server(visitor.person.server());
      var target = one(visitors);
      int number = ++numbers;
      int what = random.nextInt(4);
      if (what == 0 && target.person != null) {
        var line = "tpa " + target.name + " " + number;
        tell(visitor.name + " follows with " + line);
        lines.put(number, new Line(line));
        visitor.followed = number;
        there.say(
            visitor.person,
            new Message.Follow(number, target.person.id, line, false, Message.Orders.NONE));
      } else if (what == 1) {
        tell(visitor.name + " asks " + target.name + " with " + number);
        there.say(visitor.person, new Message.Ask(number, target.name, "Trade?", 5_000, false));
        if (sometimes(20)) there.say(visitor.person, new Message.AskCancel(number));
      } else if (what == 2) {
        there.say(
            visitor.person,
            new Message.ListPlayers(number, "", 0, 45, true, sometimes(50), List.of(), ""));
      }
    }

    // ---- What players do on the server under test -------------------------------------------

    private void playHere(Visitor visitor) {
      var player = visitor.here();
      var screens = plugin.getScreenManager();
      int what = random.nextInt(100);
      if (what < 5) {
        tell(visitor.name + " cancels");
        new CancelCommand(plugin).executeCancel(player);
      } else if (what < 10) {
        looked.add(find(player, one(NAMES)));
      } else if (what < 80 && isAsked(player)) {
        boolean yes = sometimes(70);
        tell(visitor.name + (yes ? " approves" : " denies"));
        (yes ? ApprovalAnswerCommand.approve(plugin) : ApprovalAnswerCommand.deny(plugin))
            .executeAnswer(player);
      } else if (what < 85 && screens.hasActiveScreen(player)) {
        answer(visitor);
      } else {
        type(visitor, one(LINES));
      }
    }

    private boolean isAsked(TestPlayerMock player) {
      return plugin.getApprovalCoordinator().presentedNonce(player.getUniqueId()).isPresent();
    }

    private CompletableFuture<?> find(TestPlayerMock player, String name) {
      var players = server.getServicesManager().load(CommandPrompterAPI.class).network();
      return players.find(player, name).toCompletableFuture();
    }

    private void answer(Visitor visitor) {
      var player = visitor.here();
      var screens = plugin.getScreenManager();
      if (sometimes(10)) {
        tell(visitor.name + "'s client stops reading for a while");
        proxy.stall(visitor.person, random.nextInt(slowest()));
      }
      if (screens.hasChatScreen(player)) {
        tell(visitor.name + " says " + visitor.current);
        screens.handleChatInput(player, "" + visitor.current);
        return;
      }
      var menu = menu(player);
      if (menu == null) return;
      if (sometimes(10)) {
        tell(visitor.name + " closes the menu");
        player.closeInventory();
        return;
      }
      var slots = new ArrayList<Integer>();
      for (int slot = 0; slot < menu.getSize(); slot++) {
        if (menu.getItem(slot) != null) slots.add(slot);
      }
      if (slots.isEmpty()) return;
      var heads = slots.stream().filter(slot -> isPick(menu.getItem(slot).getType())).toList();
      int slot = one(heads.isEmpty() || sometimes(10) ? slots : heads);
      tell(visitor.name + " clicks " + plain(menu, slot));
      player.simulateInventoryClick(player.getOpenInventory(), slot);
    }

    private static boolean isPick(Material type) {
      return type == Material.PLAYER_HEAD || type == Material.COMPASS;
    }

    private static String plain(Inventory menu, int slot) {
      return PlainTextComponentSerializer.plainText().serialize(menu.getItem(slot).displayName());
    }

    private static Inventory menu(TestPlayerMock player) {
      var top = player.getOpenInventory().getTopInventory();
      return top != null && top.getType() == InventoryType.CHEST ? top : null;
    }

    private void type(Visitor visitor, String template) {
      int number = ++numbers;
      var line = template.replace("#", "" + number);
      var player = visitor.here();
      boolean free = isFree(player);
      tell(visitor.name + (free ? " types " : " types while busy ") + line + " as " + number);
      listen(visitor);
      lines.put(number, new Line(line));
      visitor.wasFree = free;
      if (!proxy.type(player, line)) {
        var typed = new PlayerCommandPreprocessEvent(player, "/" + line);
        server.getPluginManager().callEvent(typed);
        if (!typed.isCancelled()) server.dispatchCommand(player, line);
      }
      listen(visitor);
      visitor.wasFree = false;
    }

    private boolean isFree(TestPlayerMock player) {
      return !isBusy(player) && !plugin.getEngine().hasActiveApprovalLease(player);
    }

    private boolean isBusy(TestPlayerMock player) {
      return plugin.getScreenManager().hasActiveScreen(player)
          || plugin.getEngine().hasActiveSession(player)
          || plugin.getEngine().hasActiveExecution(player);
    }

    // ---- What has to be true ----------------------------------------------------------------

    private void listen() {
      ranOnProxy();
      visitors.stream().filter(v -> v.here() != null).forEach(this::listen);
    }

    private void listen(Visitor visitor) {
      if (visitor.here() == null) return;
      var menu = menu(visitor.here());
      if (menu != null && menu != visitor.menu) look(visitor, menu);
      visitor.menu = menu;
      for (var text = visitor.here().nextMessage(); text != null; ) {
        story.add(now() + "   " + visitor.name + " reads " + text);
        boolean cancelled = text.contains("command was cancelled");
        boolean unsure = text.contains("may not have run");
        // Nobody can wait for the proxy in vain that soon after a reload.
        boolean before = cancelled || unsure && now() - reloaded < 20;
        int about = before ? visitor.interrupted : visitor.current;
        // Whoever comes here after someone may find them gone.
        var followed = lines.get(visitor.followed);
        if (followed != null && !followed.isOver() && text.contains("no longer there")) {
          about = visitor.followed;
        }
        var line = lines.computeIfAbsent(about, number -> new Line("nothing"));
        if (cancelled
            || text.contains("did not run")
            || text.contains("rompt cancelled")
            || text.contains("timed out")
            || text.contains("withdrawn")) {
          assertTrue(line.count(MAIN) == 0, () -> "ran, and was said not to: " + line);
          line.saidNotRun = true;
        }
        if (unsure) {
          line.unsure = true;
          nobodyKnew(line);
        }
        if (text.contains("already have")
            || text.contains("reserved")
            || text.contains("waiting")) {
          assertTrue(!visitor.wasFree, () -> visitor.name + " is free, but not for " + line);
        }
        text = visitor.here().nextMessage();
      }
      // What they read was about the last command. The next one can start long after it was typed,
      // because the line was on its way to the proxy.
      plugin
          .getEngine()
          .getSession(visitor.here())
          .map(session -> number(session.parsedCommand().toString()))
          .filter(number -> visitor.current != number)
          .ifPresent(
              number -> {
                visitor.current = number;
                visitor.doneSince = -1;
              });
    }

    private void check() {
      listen();
      if (!server.strays.isEmpty()) throw server.strays.getFirst();
      if (wrong != null) throw wrong;
      for (var visitor : visitors) {
        var player = visitor.here();
        if (player == null) {
          visitor.deadSince = visitor.doneSince = -1;
          continue;
        }
        var menu = menu(player);
        boolean dead = menu != null && !plugin.getScreenManager().hasActiveScreen(player);
        if (!dead) visitor.deadSince = -1;
        else if (visitor.deadSince < 0) visitor.deadSince = now();
        else assertTrue(now() - visitor.deadSince < 5, () -> visitor.name + " has a dead menu");

        var line = lines.get(visitor.current);
        boolean over = line != null && line.isOver();
        if (!over || !isBusy(player)) visitor.doneSince = -1;
        else if (visitor.doneSince < 0) visitor.doneSince = now();
        else
          assertTrue(now() - visitor.doneSince < 100, () -> visitor.name + " is kept by " + line);
      }
    }

    private void look(Visitor viewer, Inventory menu) {
      for (int slot = 0; slot < menu.getSize(); slot++) {
        if (menu.getItem(slot) == null) continue;
        var text = plain(menu, slot);
        assertTrue(!text.contains("Sam") && !text.contains("staff"), "a hidden server is shown");
        for (var other : visitors) {
          if (other == viewer || !other.vanished || !text.contains(other.name)) continue;
          assertTrue(
              now() - other.vanishedSince <= longest + 100,
              () -> viewer.name + " sees " + other.name);
        }
      }
    }

    private void everyoneCanGoOn() {
      tell("everything calms down");
      proxy.down.clear();
      proxy.hanging.clear();
      pass(ALL_LIMITS);
      for (var future : looked) assertTrue(future.isDone(), "a lookup never ended");
      for (var visitor : visitors) {
        if (visitor.here() == null) continue;
        assertTrue(isFree(visitor.here()), () -> visitor.name + " is still busy");
        server.as(visitor.here(), () -> type(visitor, "tell <Say what?> #"));
        pass(2);
        var answer = "" + visitor.current;
        server.as(
            visitor.here(),
            () -> plugin.getScreenManager().handleChatInput(visitor.here(), answer));
        pass(2);
        assertEquals(1, lines.get(visitor.current).count(MAIN), visitor.name + " cannot go on");
      }
    }

    private void nothingIsLeft() throws Exception {
      var grown = sizes();
      before.forEach(
          (where, size) -> grown.computeIfPresent(where, (w, now) -> now > size ? now : null));
      grown.values().removeIf(size -> size == 0);
      // Remembered for each server, not for a player.
      grown.keySet().removeAll(List.of("Servers.pings", "NetworkCore.presetProblems"));
      // Those in the file, and the last ones that a server could use.
      grown.remove("SharedPresets.actions");
      assertEquals(Map.of(), grown, "something is left over");
      assertTrue(tasks() <= tasksBefore, () -> tasks() + " tasks wait, not " + tasksBefore);
    }

    /** After a command comes what belongs to it, unless the messages took too long. */
    private void nothingIsMissing() {
      if (longest > 1) return;
      for (var line : lines.values()) {
        if (line.count(MAIN) == 0 || line.disturbed) continue;
        for (var label : AFTER_HERE) {
          boolean belongs = line.text.contains("<!" + label) || line.text.contains("<!@" + label);
          int times = belongs && !line.failed ? 1 : 0;
          assertEquals(times, line.count(List.of(label)), () -> label + " of " + line);
        }
        boolean gaveUp = line.failed && line.isForTheProxy() && line.text.contains("<!!pity");
        assertEquals(gaveUp ? 1 : 0, line.count(List.of("pity")), () -> "pity of " + line);
      }
    }

    private int tasks() {
      return server.getScheduler().getPendingTasks().size();
    }

    /** How much is in every collection of the plugin and the proxy, by the field it is in. */
    private Map<String, Integer> sizes() throws Exception {
      var sizes = new TreeMap<String, Integer>();
      Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
      seen.addAll(List.of(this, proxy));
      measure("server", plugin, sizes, seen);
      measure("proxy", proxy.core(), sizes, seen);
      return sizes;
    }

    private static void measure(
        String where, Object object, Map<String, Integer> sizes, Set<Object> seen)
        throws Exception {
      if (object == null || !seen.add(object)) return;
      if (object instanceof Collection<?> all) sizes.merge(where, all.size(), Integer::sum);
      if (object instanceof Map<?, ?> all) sizes.merge(where, all.size(), Integer::sum);
      if (object instanceof AtomicReference<?> held) measure(where, held.get(), sizes, seen);
      if (!object.getClass().getName().startsWith("dev.cyr1en.prompt")) return;
      for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
        if (!type.getName().startsWith("dev.cyr1en.prompt")) break;
        for (var field : type.getDeclaredFields()) {
          if (field.getType().isPrimitive() || Modifier.isStatic(field.getModifiers())) continue;
          field.setAccessible(true);
          var name = type.getSimpleName() + "." + field.getName();
          measure(name, field.get(object), sizes, seen);
        }
      }
    }
  }
}

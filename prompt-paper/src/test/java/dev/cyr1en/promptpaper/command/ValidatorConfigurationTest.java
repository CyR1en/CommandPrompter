package dev.cyr1en.promptpaper.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.google.gson.JsonPrimitive;
import dev.cyr1en.promptcore.config.ConfigurationException;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.MockBukkitTest;
import dev.cyr1en.promptpaper.config.PaperConfigLoader;
import dev.cyr1en.promptpaper.hook.capability.VanishProvider;
import dev.cyr1en.promptpaper.preset.PresetRegistry;
import dev.cyr1en.promptpaper.screen.playerui.HeadCache;
import dev.cyr1en.promptpaper.validation.InputValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * What each {@code Input-Validation} text in a real {@code prompt-config.yml} means: whether the
 * file loads, what a lookup of an alias returns or throws, which answers pass, and what the doctor
 * report says about the same file.
 */
class ValidatorConfigurationTest extends MockBukkitTest {

  /** The only access this test has to the validator API. */
  private record Validators(PaperConfigLoader loader, CommandPrompter plugin) {
    boolean has(String alias) {
      return loader.getPromptConfig().hasValidator(alias);
    }

    InputValidator validator(String alias, Player player) {
      return loader.getPromptConfig().getInputValidator(alias, player, plugin);
    }
  }

  /** A configuration that loads, with the doctor report's counts of its sections. */
  private record Loaded(String name, String yaml, int usable, int unusable, List<Row> rows) {}

  /** A configuration the loader refuses, with the exception it throws. */
  private record Refused(String name, String yaml, Class<? extends Exception> error) {}

  /**
   * The outcomes for one alias. An outcome is the value returned or the class of the exception
   * thrown.
   *
   * @param has whether a validator is configured for the alias
   * @param message the built validator's failure message, or the exception from building it
   * @param answers the result of validating each answer, empty when building the validator throws
   * @param presetResolves whether the doctor report resolves a preset that names the alias, null
   *     when no preset can name it
   */
  private record Row(
      String alias,
      boolean withPlayer,
      Object has,
      Object message,
      Map<String, Object> answers,
      Boolean presetResolves) {

    Row accepts(String... inputs) {
      return answering(true, inputs);
    }

    Row rejects(String... inputs) {
      return answering(false, inputs);
    }

    private Row answering(boolean valid, String... inputs) {
      var all = new LinkedHashMap<>(answers);
      for (var input : inputs) all.put(input, valid);
      return new Row(alias, withPlayer, has, message, all, presetResolves);
    }

    Row withoutPlayer() {
      return new Row(alias, false, has, message, answers, presetResolves);
    }

    Row butBuildingThrows(Class<? extends Exception> error) {
      return new Row(alias, withPlayer, has, error, Map.of(), presetResolves);
    }

    Row butPresetResolves() {
      return new Row(alias, withPlayer, has, message, answers, true);
    }
  }

  private static Row usable(String alias, String message) {
    return new Row(alias, true, true, message, Map.of(), true);
  }

  private static Row unknown(String alias) {
    return new Row(alias, true, false, IllegalArgumentException.class, Map.of(), false);
  }

  /** Every lookup of the alias throws, and the doctor report counts it as missing. */
  private static Row unreadable(String alias) {
    return new Row(
        alias, true, ConfigurationException.class, ConfigurationException.class, Map.of(), false);
  }

  /** A null or blank alias asks for no validation, so every answer passes. */
  private static Row noValidation(String alias) {
    return new Row(alias, true, false, "", Map.of(), null).accepts("x", "", null);
  }

  private static String sections(String sections) {
    return "Input-Validation:\n" + sections.indent(2);
  }

  private static final List<Loaded> LOADED =
      List.of(
          new Loaded(
              "a new installation",
              null,
              2,
              0,
              List.of(
                  usable("is", "&cPlease enter a valid integer!")
                      .accepts("12")
                      .rejects("x", "1x", "-1", "", null),
                  usable("ss", "&cInput must only consist letters of the alphabet!")
                      .accepts("two words", " ")
                      .rejects("a1", ""),
                  unknown("absent"))),
          new Loaded("no section", "Input-Validation:\n", 0, 0, List.of(unknown("absent"))),
          new Loaded(
              "a regex",
              sections(
                  """
                  project.numbers: {Alias: num, Regex: '[0-9]+', Err-Message: '&cDigits only'}
                  Anything: {Alias: any, Regex: '.*', Err-Message: ''}
                  """),
              2,
              0,
              List.of(
                  usable("num", "&cDigits only").accepts("12").rejects("x", "12x", " 12", "", null),
                  usable("num", "&cDigits only").accepts("12").rejects("x").withoutPlayer(),
                  usable("any", "").accepts("x", "", "  ").rejects((String) null),
                  unknown("NUM"),
                  unknown(" num "),
                  unknown("project.numbers"),
                  unknown("absent"),
                  noValidation(null),
                  noValidation(""),
                  noValidation("  "))),
          new Loaded(
              "a missing message",
              sections(
                  """
                  Regex: {Alias: regex, Regex: 'a'}
                  Script: {Alias: script, JS-Expression: "'%prompt_input%' === 'a'"}
                  Online: {Alias: online, Online-Player: true}
                  Several: {Alias: several, Regex: 'Notch', Online-Player: true}
                  Null: {Alias: 'null', Regex: 'a', Err-Message: ~}
                  """),
              5,
              0,
              List.of(
                  usable("regex", "").accepts("a").rejects("b"),
                  usable("script", "").accepts("a").rejects("b"),
                  usable("online", "").accepts("Notch").rejects("b"),
                  usable("several", "").accepts("Notch").rejects("Asker"),
                  usable("null", "").accepts("a").rejects("b"))),
          new Loaded(
              "a JS expression",
              sections(
                  """
                  Outside a literal:
                    Alias: range
                    JS-Expression: '%prompt_input% >= 1 && %prompt_input% <= 64'
                    Err-Message: 1 to 64
                  Inside a literal:
                    Alias: length
                    JS-Expression: "'%prompt_input%'.length >= 3"
                    Err-Message: too short
                  Outside is a number:
                    Alias: number
                    JS-Expression: "%prompt_input% === 10"
                  Inside is text:
                    Alias: text
                    JS-Expression: "'%prompt_input%' === '10'"
                  Both:
                    Alias: both
                    JS-Expression: "'<%prompt_input%>' === '<' + %prompt_input% + '>'"
                  Statements:
                    Alias: statements
                    JS-Expression: 'var n = %prompt_input%; n > 3'
                  Not a boolean:
                    Alias: truthy
                    JS-Expression: '1'
                  Throws:
                    Alias: throws
                    JS-Expression: 'throw new Error("no")'
                  """),
              8,
              0,
              List.of(
                  usable("range", "1 to 64")
                      .accepts("1", "64", " 7 ", "1e1")
                      .rejects("65", "abc", "", "  ", null),
                  usable("range", "1 to 64").accepts("64").rejects("65").withoutPlayer(),
                  usable("length", "too short")
                      .accepts("abc", "'''", "a\\\"b", "007")
                      .rejects("ab", "", "    ", null),
                  usable("number", "").accepts("10", "10.0").rejects("11", "ten"),
                  usable("text", "").accepts("10").rejects("10.0", "ten"),
                  usable("both", "").accepts("a'b", "10").rejects("10.0"),
                  usable("statements", "").accepts("4").rejects("3"),
                  usable("truthy", "").rejects("x", "1"),
                  usable("throws", "").rejects("x"))),
          new Loaded(
              "a JS expression that keeps a global",
              sections(
                  "Global: {Alias: global, JS-Expression: \"typeof seen === 'undefined' && (seen ="
                      + " true)\"}"),
              1,
              0,
              List.of(usable("global", "").accepts("first", "second"))),
          new Loaded(
              "a JS expression that names the player",
              sections(
                  """
                  Name: {Alias: name, JS-Expression: "BukkitPlayer.getName() === 'Asker'"}
                  Absent: {Alias: none, JS-Expression: "typeof BukkitPlayer === 'undefined'"}
                  Server: {Alias: server, JS-Expression: "BukkitServer.getPlayerExact('Notch') !== null"}
                  Placeholder: {Alias: level, JS-Expression: '%prompt_input% <= %player_level%'}
                  """),
              4,
              0,
              List.of(
                  usable("name", "").accepts("x"),
                  usable("name", "").rejects("x").withoutPlayer(),
                  usable("none", "").rejects("x"),
                  usable("none", "").accepts("x").withoutPlayer(),
                  usable("server", "").accepts("x"),
                  usable("server", "").accepts("x").withoutPlayer(),
                  usable("level", "").accepts("7").rejects("8"),
                  usable("level", "").rejects("7", "8").withoutPlayer())),
          new Loaded(
              "a JS text that is not JavaScript",
              sections(
                  """
                  Broken: {Alias: broken, JS-Expression: '%prompt_input% >=', Err-Message: no}
                  Fine: {Alias: fine, JS-Expression: 'true'}
                  """),
              2,
              0,
              List.of(
                  usable("broken", "no").rejects("1", "", null),
                  usable("broken", "no").rejects("1").withoutPlayer(),
                  usable("fine", "").accepts("1"))),
          new Loaded(
              "an online-player flag",
              sections(
                  """
                  True: {Alias: 'true', Online-Player: true, Err-Message: offline}
                  Yes: {Alias: 'yes', Online-Player: yes}
                  On: {Alias: 'on', Online-Player: on}
                  Text: {Alias: text, Online-Player: "true"}
                  Upper text: {Alias: upper, Online-Player: "TRUE"}
                  False: {Alias: 'false', Online-Player: false}
                  No: {Alias: 'no', Online-Player: no}
                  Text yes: {Alias: text-yes, Online-Player: "yes"}
                  Number: {Alias: number, Online-Player: 1}
                  Empty: {Alias: empty, Online-Player: }
                  """),
              5,
              5,
              List.of(
                  usable("true", "offline")
                      .accepts("Notch", "notch", "Asker")
                      .rejects("Steve", "Ghost", "Not", "", "  ", null),
                  usable("true", "offline").accepts("Notch").rejects("Steve").withoutPlayer(),
                  usable("yes", "").accepts("Notch").rejects("Steve"),
                  usable("on", "").accepts("Notch").rejects("Steve"),
                  usable("text", "").accepts("Notch").rejects("Steve"),
                  usable("upper", "").accepts("Notch").rejects("Steve"),
                  unknown("false"),
                  unknown("no"),
                  unknown("text-yes"),
                  unknown("number"),
                  unknown("empty"))),
          new Loaded(
              "several rules in one section",
              sections(
                  """
                  All:
                    Alias: all
                    Regex: '[A-Z][a-z]+'
                    JS-Expression: "'%prompt_input%'.length <= 5"
                    Online-Player: yes
                    Err-Message: short online name
                  Anything: {Alias: any, Regex: '.*', JS-Expression: 'true'}
                  Regex only: {Alias: regex, Regex: 'a', JS-Expression: ' ', Online-Player: false}
                  Script only: {Alias: script, Regex: '', JS-Expression: 'true'}
                  """),
              4,
              0,
              List.of(
                  usable("all", "short online name")
                      .accepts("Notch", "Asker")
                      .rejects("notch", "Herobrine", "Steve", "Ghost", "", null),
                  usable("any", "").accepts("x").rejects("", "  ", null),
                  usable("regex", "").accepts("a").rejects("b"),
                  usable("script", "").accepts("b").rejects(""))),
          new Loaded(
              "values YAML reads as numbers and booleans",
              sections(
                  """
                  Number: {Alias: 007, Regex: 042, Err-Message: 1.50}
                  Boolean: {Alias: on, JS-Expression: true, Err-Message: yes}
                  """),
              2,
              0,
              List.of(
                  usable("007", "1.50").accepts("042").rejects("42", "34"),
                  unknown("7"),
                  usable("on", "yes").accepts("x"),
                  unknown("true"))),
          new Loaded(
              "sections without a usable alias or rule",
              sections(
                  """
                  Nothing:
                  No alias: {Regex: 'a'}
                  Null alias: {Alias: , Regex: 'a'}
                  Empty alias: {Alias: '', Regex: 'a'}
                  Second empty alias: {Alias: '', Regex: 'b'}
                  Blank alias: {Alias: '  ', Regex: 'a'}
                  No rule: {Alias: bare, Err-Message: unused}
                  Blank rules: {Alias: blank, Regex: ' ', JS-Expression: ''}
                  Last: {Alias: last, Regex: 'a'}
                  """),
              1,
              8,
              List.of(
                  unknown("No alias"),
                  unknown("null"),
                  noValidation(null),
                  noValidation(""),
                  noValidation("  "),
                  unknown("bare"),
                  unknown("blank"),
                  usable("last", "").accepts("a").rejects("b"))),
          new Loaded(
              "a list as JS-Expression",
              sections(
                  """
                  Before: {Alias: before, Regex: 'a'}
                  Script: {Alias: script, JS-Expression: ['true'], Regex: 'a'}
                  After: {Alias: after, Regex: 'a'}
                  """),
              2,
              1,
              List.of(
                  usable("before", "").accepts("a").rejects("b"),
                  unreadable("script"),
                  usable("after", "").accepts("a").rejects("b"),
                  unknown("absent"))),
          new Loaded(
              "a list or a date as Err-Message",
              sections(
                  """
                  Regex: {Alias: regex, Regex: 'a', Err-Message: [two, lines]}
                  Script: {Alias: script, JS-Expression: 'true', Err-Message: {text: no}}
                  Online: {Alias: online, Online-Player: true, Err-Message: 2024-01-01}
                  No rule: {Alias: bare, Err-Message: [two, lines]}
                  After: {Alias: after, Regex: 'a'}
                  """),
              4,
              1,
              List.of(
                  usable("regex", "").butBuildingThrows(ConfigurationException.class),
                  usable("script", "").butBuildingThrows(ConfigurationException.class),
                  usable("online", "").butBuildingThrows(ConfigurationException.class),
                  unknown("bare"),
                  usable("after", "").accepts("a").rejects("b"))),
          new Loaded(
              "a list as Online-Player",
              sections(
                  """
                  Alone: {Alias: alone, Online-Player: [true]}
                  Regex: {Alias: regex, Online-Player: [true], Regex: 'a'}
                  Script: {Alias: script, Online-Player: {on: true}, JS-Expression: 'true'}
                  After: {Alias: after, Regex: 'a'}
                  """),
              3,
              1,
              List.of(
                  unreadable("alone"),
                  usable("regex", "").butBuildingThrows(ConfigurationException.class),
                  usable("script", "").butBuildingThrows(ConfigurationException.class),
                  usable("after", "").accepts("a").rejects("b"))),

          // The loader checks every Regex except one in a section with a blank name.
          new Loaded(
              "a regex that does not compile, in a section with a blank name",
              sections(
                  """
                  ' ': {Alias: open, Regex: '['}
                  After: {Alias: after, Regex: 'a'}
                  """),
              2,
              0,
              List.of(
                  usable("open", "").butBuildingThrows(PatternSyntaxException.class),
                  usable("after", "").accepts("a").rejects("b"),
                  unknown("absent"))),
          new Loaded(
              "a list as Regex, in a section with a blank name",
              sections(
                  """
                  ' ': {Alias: list, Regex: ['a']}
                  After: {Alias: after, Regex: 'a'}
                  """),
              1,
              1,
              List.of(
                  unreadable("list"),
                  usable("after", "").accepts("a").rejects("b"),
                  unknown("absent"))),
          new Loaded(
              "a JS expression and a list as Regex, in a section with a blank name",
              sections("' ': {Alias: list, JS-Expression: 'true', Regex: ['a']}"),
              1,
              0,
              List.of(usable("list", "").butBuildingThrows(ConfigurationException.class))),
          new Loaded(
              "a broken regex before a list as Err-Message and Online-Player",
              sections("' ': {Alias: open, Regex: '[', Err-Message: [no], Online-Player: [true]}"),
              1,
              0,
              List.of(usable("open", "").butBuildingThrows(PatternSyntaxException.class))),
          new Loaded(
              "a JS expression with a list as Err-Message before a broken regex",
              sections("' ': {Alias: open, JS-Expression: 'true', Regex: '[', Err-Message: [no]}"),
              1,
              0,
              List.of(usable("open", "").butBuildingThrows(ConfigurationException.class))),
          new Loaded(
              "a key that is not text, in a section with a blank name",
              sections(
                  """
                  Before: {Alias: before, Regex: 'a'}
                  ' ': {Alias: middle, Regex: 'a', [not, text]: x}
                  After: {Alias: after, Regex: 'a'}
                  """),
              3,
              0,
              List.of(
                  usable("before", "").accepts("a").rejects("b"),
                  unreadable("middle").butPresetResolves(),
                  unreadable("after").butPresetResolves(),
                  unreadable("absent"))));

  private static final List<Refused> REFUSED =
      List.of(
          new Refused(
              "a list as the first Alias",
              sections(
                  """
                  Bad: {Alias: [bad], Regex: 'a'}
                  After: {Alias: after, Regex: 'a'}
                  """),
              ConfigurationException.class),
          new Refused(
              "a list as a middle Alias",
              sections(
                  """
                  Before: {Alias: before, Regex: 'a'}
                  Bad: {Alias: [bad], Regex: 'a'}
                  After: {Alias: after, Regex: 'a'}
                  """),
              ConfigurationException.class),
          new Refused(
              "a list as the last Alias",
              sections(
                  """
                  Before: {Alias: before, Regex: 'a'}
                  Bad: {Alias: [bad], Regex: 'a'}
                  """),
              ConfigurationException.class),
          new Refused(
              "a list as Alias, in a section with a blank name",
              sections("' ': {Alias: [bad], Regex: 'a'}"),
              ConfigurationException.class),
          new Refused(
              "a mapping as Alias without a rule",
              sections("Bad: {Alias: {name: bad}}"),
              ConfigurationException.class),
          new Refused(
              "a date as Alias",
              sections("Bad: {Alias: 2024-01-01, Regex: 'a'}"),
              ConfigurationException.class),
          new Refused(
              "a list as Regex",
              sections(
                  """
                  Before: {Alias: before, Regex: 'a'}
                  Bad: {Alias: bad, JS-Expression: 'true', Regex: ['a']}
                  """),
              ConfigurationException.class),
          new Refused(
              "a regex that does not compile",
              sections(
                  """
                  Before: {Alias: before, Regex: 'a'}
                  Bad: {Alias: bad, Regex: '['}
                  """),
              IllegalArgumentException.class),
          new Refused(
              "a regex that does not compile, without an Alias",
              sections("Bad: {Regex: '['}"),
              IllegalArgumentException.class),
          new Refused(
              "a duplicate alias whose first section has no rule",
              sections(
                  """
                  First: {Alias: bad}
                  Second: {Alias: bad, Regex: 'a'}
                  """),
              IllegalArgumentException.class),
          new Refused(
              "a duplicate blank alias",
              sections(
                  """
                  First: {Alias: ' ', Regex: 'a'}
                  Second: {Alias: ' ', Regex: 'b'}
                  """),
              IllegalArgumentException.class),
          new Refused(
              "a key that is not text",
              sections("Bad: {Alias: bad, Regex: 'a', [not, text]: x}"),
              ConfigurationException.class),
          new Refused(
              "a section with an empty name",
              sections("'': {Alias: bad, Regex: 'a'}"),
              IllegalArgumentException.class),
          new Refused(
              "a section that is text", sections("Bad: text"), ConfigurationException.class),
          new Refused(
              "a list of sections",
              "Input-Validation: [{Alias: bad, Regex: 'a'}]",
              ConfigurationException.class));

  @TempDir private Path data;
  private Player asker;

  @BeforeEach
  void setUpPlayersAndHooks() {
    when(plugin.getDataFolder()).thenReturn(data.toFile());
    asker = createPlayer("Asker");
    createPlayer("Notch");
    createPlayer("Herobrine");
    var ghost = createPlayer("Ghost");
    hooks.replace(VanishProvider.class, ghost::equals);
    var headCache = new HeadCache(plugin, scheduler);
    when(plugin.getHeadCache()).thenReturn(headCache);
    var placeholders = mockPlaceholders();
    when(placeholders.expand(any(Player.class), anyString()))
        .thenAnswer(
            call -> {
              String token = call.getArgument(1);
              return token.equals("%player_level%") ? "7" : token;
            });
  }

  static Stream<Arguments> rows() {
    return LOADED.stream()
        .flatMap(
            loaded ->
                loaded.rows().stream()
                    .map(
                        row ->
                            arguments(
                                named(
                                    loaded.name()
                                        + ", alias "
                                        + row.alias()
                                        + (row.withPlayer() ? "" : " without a player"),
                                    loaded),
                                row)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rows")
  void anAliasAnswersTheSameOnEveryLookup(Loaded loaded, Row expected) throws Exception {
    var validators = load(loaded.yaml());
    assertEquals(expected, observe(validators, expected));
    assertEquals(expected, observe(validators, expected));
  }

  static Stream<Arguments> loaded() {
    return LOADED.stream().map(loaded -> arguments(named(loaded.name(), loaded)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("loaded")
  void theDoctorReportCountsUsableAliasesAndUnusableSections(Loaded loaded) throws Exception {
    load(loaded.yaml());
    assertDoctorCounts(loaded.usable(), loaded.unusable());
  }

  static Stream<Arguments> refused() {
    return REFUSED.stream().map(refused -> arguments(named(refused.name(), refused)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refused")
  void aRefusedConfigurationStopsTheFirstLoad(Refused refused) throws Exception {
    write(refused.yaml());
    assertEquals(refused.error(), outcome(() -> new PaperConfigLoader(plugin)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refused")
  void aRefusedReloadKeepsTheLiveValidators(Refused refused) throws Exception {
    var validators = load(sections("Kept: {Alias: kept, Regex: 'a', Err-Message: no}"));
    write(refused.yaml());

    assertEquals(
        refused.error(),
        outcome(
            () -> {
              validators.loader().reload();
              return "reloaded";
            }));

    for (var row :
        List.of(
            usable("kept", "no").accepts("a").rejects("b"),
            unknown("before"),
            unknown("bad"),
            unknown("after"))) {
      assertEquals(row, observe(validators, row));
    }
    assertDoctorCounts(1, 0);
  }

  private void write(String yaml) throws IOException {
    Files.writeString(data.resolve("prompt-config.yml"), yaml);
  }

  /** Loads the text, or the file the plugin creates itself when the text is null. */
  private Validators load(String yaml) throws IOException {
    if (yaml != null) write(yaml);
    var loader = new PaperConfigLoader(plugin);
    when(plugin.getConfigLoader()).thenReturn(loader);
    return new Validators(loader, plugin);
  }

  /** Looks up the row's alias and validates the row's answers with the one validator it built. */
  private Row observe(Validators validators, Row row) throws Exception {
    var alias = row.alias();
    var has = outcome(() -> validators.has(alias));
    var built = outcome(() -> validators.validator(alias, row.withPlayer() ? asker : null));
    Object message = built;
    var answers = new LinkedHashMap<String, Object>();
    if (built instanceof InputValidator validator) {
      for (var answer : row.answers().keySet()) {
        answers.put(answer, outcome(() -> validator.validate(answer)));
      }
      message = outcome(validator::messageOnFail);
    }
    // A preset cannot name a null or blank validator: its file would not load.
    var presetResolves = alias == null || alias.isBlank() ? null : presetResolves(alias);
    return new Row(alias, row.withPlayer(), has, message, answers, presetResolves);
  }

  private static Object outcome(Supplier<?> action) {
    try {
      return action.get();
    } catch (Exception e) {
      return e.getClass();
    }
  }

  private boolean presetResolves(String alias) throws IOException {
    var file =
        Files.writeString(
            data.resolve("presets.json"),
            """
            {"prompts": [{"id": "ask", "type": "item", "prompt_text": "Pick",
              "source": "catalog", "category": "all", "behavior": {"validator": %s}}]}
            """
                .formatted(new JsonPrimitive(alias)));
    var registry = new PresetRegistry(file.toFile(), null);
    registry.reload();
    when(plugin.getPresetRegistry()).thenReturn(registry);
    return DoctorReport.capture(plugin).activeConfiguration().unresolvedValidators() == 0;
  }

  private void assertDoctorCounts(int usable, int unusable) {
    var configuration = DoctorReport.capture(plugin).activeConfiguration();
    assertEquals(usable, configuration.validators(), "usable aliases");
    assertEquals(unusable, configuration.incompleteValidators(), "unusable sections");
  }
}

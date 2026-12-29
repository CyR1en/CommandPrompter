package dev.cyr1en.promptcore.logic;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.logic.AnswerRef.Part;
import dev.cyr1en.promptcore.logic.condition.AnswerRefOperand;
import dev.cyr1en.promptcore.logic.condition.Condition;
import dev.cyr1en.promptcore.logic.condition.ConditionBindings;
import dev.cyr1en.promptcore.logic.condition.ConditionCompileOptions;
import dev.cyr1en.promptcore.logic.condition.ConditionCompiler;
import dev.cyr1en.promptcore.logic.condition.ConditionEvaluationException;
import dev.cyr1en.promptcore.logic.condition.ConditionParseException;
import dev.cyr1en.promptcore.logic.transform.ReferenceSegment;
import dev.cyr1en.promptcore.logic.transform.TemplateCompiler;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code {N.uuid}} and {@code {N.server}} in templates and conditions. */
class AnswerRefTest {

  private static final Map<String, String> VALUES =
      Map.of("0", "Bob", "0.uuid", "1b2c", "0.server", "Survival", "1", "7");

  @Test
  void aReferenceIsAnAnswerOrSomethingAboutItsPlayer() {
    assertEquals(Optional.of(new AnswerRef(3, Part.ANSWER)), AnswerRef.parse("3"));
    assertEquals(Optional.of(new AnswerRef(3, Part.UUID)), AnswerRef.parse("3.uuid"));
    assertEquals(Optional.of(new AnswerRef(12, Part.SERVER)), AnswerRef.parse("12.server"));
    assertEquals("12.server", new AnswerRef(12, Part.SERVER).toString());
    assertEquals("3", new AnswerRef(3, Part.ANSWER).toString());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "-1", "player", ".uuid", "0.", "0.name", "0.UUID", "0.uuid.server", "a.uuid"})
  void anythingElseIsNoReference(String key) {
    assertEquals(Optional.empty(), AnswerRef.parse(key));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        "send {0} {0.server}; send Bob Survival",
        "{0.server:lower}; survival",
        "{ 0.uuid }; 1b2c",
        "{1.server:default=\"lobby\"}; lobby",
      })
  void aTemplateInsertsWhatIsKnownAboutThePlayer(String source, String expected) {
    assertEquals(expected, TemplateCompiler.compile(source).render(VALUES).getOrThrow());
  }

  @Test
  @SuppressWarnings("deprecation")
  void callersFromBeforeStillFindTheIndexOfAnAnswer() {
    var operand = new AnswerRefOperand(3);
    assertEquals(new AnswerRefOperand(new AnswerRef(3, Part.ANSWER)), operand);
    assertEquals(3, operand.index());
    assertThrows(IllegalArgumentException.class, () -> new AnswerRefOperand(-1));

    var indices =
        TemplateCompiler.compile("{3}{3.uuid}{player}").segments().stream()
            .map(segment -> ((ReferenceSegment) segment).numericIndex())
            .toList();
    assertEquals(List.of(OptionalInt.of(3), OptionalInt.empty(), OptionalInt.empty()), indices);
  }

  /** The separator between a name and its transformer may itself be a dot, or start the part. */
  @ParameterizedTest
  @ValueSource(strings = {".", ".s", ":", "|"})
  void everySeparatorLeavesTheReferenceWhole(String separator) {
    var syntax = new TemplateSyntax("[[", "]]", separator, "\\");
    var template =
        TemplateCompiler.compile("[[0.server" + separator + "upper]] [[0.uuid]]", syntax);

    assertEquals("SURVIVAL 1b2c", template.render(VALUES).getOrThrow());
    assertEquals(
        Optional.of(new AnswerRef(0, Part.SERVER)),
        ((ReferenceSegment) template.segments().getFirst()).answerRef());
  }

  private static ConditionBindings bindings() {
    return new ConditionBindings() {
      @Override
      public Optional<String> getAnswer(int index) {
        return Optional.ofNullable(VALUES.get(String.valueOf(index)));
      }

      @Override
      public Optional<String> getAnswer(AnswerRef ref) {
        return Optional.ofNullable(VALUES.get(ref.toString()));
      }

      @Override
      public Optional<String> getPlaceholder(String placeholder) {
        return Optional.empty();
      }
    };
  }

  @Test
  void aConditionComparesWhatIsKnownAboutThePlayer() {
    assertTrue(Condition.compile("{0.server} equals \"Survival\"").evaluate(bindings()));
    assertFalse(Condition.compile("{0.server} equals \"lobby\"").evaluate(bindings()));
    assertTrue(Condition.compile("{0.uuid} equals \"1b2c\" && {1} == 7").evaluate(bindings()));
  }

  @Test
  void aConditionAcceptsTheConfiguredDelimiters() {
    var options = ConditionCompileOptions.forPreset().withAnswerRefDelimiters("[[", "]]");

    assertTrue(
        ConditionCompiler.compile("[[0.server]] equals \"Survival\"", options)
            .evaluate(bindings()));
    assertTrue(ConditionCompiler.compile("{0.uuid} equals \"1b2c\"", options).evaluate(bindings()));
  }

  @Test
  void aConditionAboutAnUnknownServerFailsAsForAMissingAnswer() {
    var condition = Condition.compile("{1.server} equals \"lobby\"");

    var failure =
        assertThrows(ConditionEvaluationException.class, () -> condition.evaluate(bindings()));

    assertTrue(failure.getMessage().contains("{1.server}"), failure.getMessage());
  }

  @Test
  void bindingsOfPlainAnswersKnowNothingAboutAPlayer() {
    var condition = Condition.compile("{0.uuid} equals \"Bob\"");

    assertThrows(
        ConditionEvaluationException.class,
        () -> condition.evaluate(ConditionBindings.ofAnswers(List.of("Bob"))));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{0.name} equals \"a\"", "{.uuid} equals \"a\"", "{0.} equals \"a\""})
  void aConditionRefusesAnythingElse(String source) {
    assertThrows(ConditionParseException.class, () -> Condition.compile(source));
  }
}

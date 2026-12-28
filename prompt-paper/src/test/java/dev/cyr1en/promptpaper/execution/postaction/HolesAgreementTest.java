package dev.cyr1en.promptpaper.execution.postaction;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptnetwork.Holes;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateSegment;
import dev.cyr1en.promptpaper.execution.postaction.template.CompiledActionTemplate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The server that prompted finds the gaps of a command with the template compiler, and the side
 * that runs it finds them with {@link Holes}. If they ever disagreed, a value would land in the
 * wrong place of a console command.
 */
class HolesAgreementTest {
  private static final int TEMPLATES = 400_000;

  /** Pieces that mean something to either side, alone or next to each other. */
  private static final List<String> PIECES =
      List.of(
          "{0}",
          "{1:upper}",
          "{ 0 }",
          "{input}",
          "{input:2:lower}",
          "{player}",
          "{0.uuid}",
          "{0:default=\"a } b\"}",
          "{0:default=\"\\\"\"}",
          "{0:default=\"\\\\\"}",
          "{0:default=\"%x%\"}",
          "{0:math(*2)}",
          "{0:math(+1)",
          "%player_name%",
          "%a%",
          "%a b%",
          "%%",
          "%",
          "\\%",
          "\\{",
          "\\}",
          "\\\\",
          "\\\"",
          "\\",
          "\"",
          "{",
          "}",
          ":",
          "say",
          " ",
          "x",
          "é",
          "/",
          "%_",
          "a.b-c",
          "%-a%",
          "{0:nope}");

  @Test
  void bothSidesFindTheSameGapsInRandomTemplates() {
    var random = new Random(20_261_228);
    int compiled = 0;
    int withGaps = 0;
    for (int i = 0; i < TEMPLATES; i++) {
      var text = new StringBuilder();
      for (int n = 1 + random.nextInt(9); n > 0; n--) {
        text.append(PIECES.get(random.nextInt(PIECES.size())));
      }
      var source = text.toString();
      CompiledActionTemplate template;
      try {
        template =
            ActionTemplateCompiler.compile(
                source, TemplateSyntax.DEFAULT, ActionTrustLevel.TRUSTED_PRESET);
      } catch (RuntimeException refused) {
        continue; // No server ever loads a file with this command.
      }
      compiled++;
      if (!RunOnOrders.gaps(template).isEmpty()) withGaps++;
      assertEquals(marked(template), marked(Holes.split(source)), source);
    }
    assertTrue(compiled > TEMPLATES / 10, "only " + compiled + " templates compiled");
    assertTrue(withGaps > TEMPLATES / 20, "only " + withGaps + " templates had gaps");
  }

  /**
   * Fixed text joined, each stretch ending with the kind of the gap after it, so that neighbouring
   * pieces of text do not count. The kind matters: only values of {@code {…}} are held to a single
   * argument.
   */
  private static List<String> marked(CompiledActionTemplate template) {
    var parts = new ArrayList<String>(List.of(""));
    for (var segment : template.segments()) {
      if (segment instanceof ActionTemplateSegment.Literal literal) add(parts, literal.text());
      else {
        add(parts, segment instanceof ActionTemplateSegment.Reference ? "\n{" : "\n%");
        parts.add("");
      }
    }
    return parts;
  }

  private static List<String> marked(List<Holes.Part> split) {
    var parts = new ArrayList<String>(List.of(""));
    for (var part : split) {
      if (part.hole()) {
        add(parts, "\n" + part.text().charAt(0));
        parts.add("");
      } else {
        add(parts, part.text());
      }
    }
    return parts;
  }

  private static void add(List<String> parts, String text) {
    parts.set(parts.size() - 1, parts.getLast() + text);
  }
}

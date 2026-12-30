package dev.cyr1en.promptpaper.preset;

import com.google.gson.annotations.SerializedName;
import dev.cyr1en.promptcore.logic.transform.CompiledTemplate;
import dev.cyr1en.promptcore.logic.transform.LiteralSegment;
import dev.cyr1en.promptcore.logic.transform.TemplateSegment;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateSegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Immutable trusted action definition containing a pre-compiled command template, execution target
 * context, and scheduled tick delay.
 *
 * <p>Constructed only from trusted administrative sources such as {@code presets.json}.
 *
 * @param command the pre-compiled command template
 * @param executeAs whether the command is dispatched as player or console
 * @param delayTicks the dispatch delay in server ticks (0..72000)
 * @param allowArgs whether an answer this action inserts may be several arguments or a selector
 *     when it runs as console; defaults to {@code false}
 * @param runOn where it runs instead of here, or null; only in the network's file
 */
public record TrustedPresetAction(
    CompiledTemplate command,
    @SerializedName("execute_as") ExecuteAs executeAs,
    @SerializedName("delay_ticks") int delayTicks,
    @SerializedName("allow_args") boolean allowArgs,
    @SerializedName("run_on") RunOn runOn) {

  public static final int MAX_COMMAND_LENGTH = 1024;
  public static final int MAX_DELAY_TICKS = 72000;
  private static final Pattern C0_CONTROLS = Pattern.compile("[\\u0000-\\u001F\\u007F]");

  public TrustedPresetAction {
    Objects.requireNonNull(command, "command template must not be null");
    Objects.requireNonNull(executeAs, "execute_as must not be null");
    if (command.source().length() > MAX_COMMAND_LENGTH) {
      throw new IllegalArgumentException(
          "Action command length ("
              + command.source().length()
              + ") exceeds maximum limit of "
              + MAX_COMMAND_LENGTH);
    }
    if (C0_CONTROLS.matcher(command.source()).find()) {
      throw new IllegalArgumentException(
          "Action command contains forbidden raw C0 control characters");
    }
    if (delayTicks < 0 || delayTicks > MAX_DELAY_TICKS) {
      throw new IllegalArgumentException(
          "delay_ticks must be between 0 and " + MAX_DELAY_TICKS + ", got: " + delayTicks);
    }
    RunOn.check(runOn, executeAs);
  }

  public TrustedPresetAction(CompiledTemplate command, ExecuteAs executeAs, int delayTicks) {
    this(command, executeAs, delayTicks, false, null);
  }

  /** This action with {@code allow_args} set as given. */
  public TrustedPresetAction withAllowArgs(boolean allowArgs) {
    return new TrustedPresetAction(command, executeAs, delayTicks, allowArgs, runOn);
  }

  /** This action with {@code run_on} set as given. */
  public TrustedPresetAction withRunOn(RunOn runOn) {
    return new TrustedPresetAction(command, executeAs, delayTicks, allowArgs, runOn);
  }

  public static TrustedPresetAction of(
      CompiledTemplate command, ExecuteAs executeAs, int delayTicks) {
    return new TrustedPresetAction(command, executeAs, delayTicks);
  }

  public static TrustedPresetAction of(CompiledTemplate command, ExecuteAs executeAs) {
    return new TrustedPresetAction(command, executeAs, 0);
  }

  public static TrustedPresetAction of(String commandSource, ExecuteAs executeAs, int delayTicks) {
    return of(commandSource, executeAs, delayTicks, TemplateSyntax.DEFAULT);
  }

  public static TrustedPresetAction of(
      String commandSource, ExecuteAs executeAs, int delayTicks, TemplateSyntax syntax) {
    Objects.requireNonNull(commandSource, "command source must not be null");
    Objects.requireNonNull(syntax, "syntax must not be null");
    if (commandSource.isBlank()) {
      throw new IllegalArgumentException("Action command cannot be empty or blank");
    }
    if (commandSource.length() > MAX_COMMAND_LENGTH) {
      throw new IllegalArgumentException(
          "Action command length ("
              + commandSource.length()
              + ") exceeds maximum limit of "
              + MAX_COMMAND_LENGTH);
    }
    if (C0_CONTROLS.matcher(commandSource).find()) {
      throw new IllegalArgumentException(
          "Action command contains forbidden raw C0 control characters");
    }
    // Compile exactly as dispatch does, so {input:N} and other action-template forms that run
    // are also accepted at load; then keep the result as a core template for direct rendering.
    var action =
        ActionTemplateCompiler.compile(commandSource, syntax, ActionTrustLevel.TRUSTED_PRESET);
    List<TemplateSegment> segments = new ArrayList<>();
    for (ActionTemplateSegment segment : action.segments()) {
      segments.add(
          switch (segment) {
            case ActionTemplateSegment.Literal literal -> new LiteralSegment(literal.text());
            case ActionTemplateSegment.Reference reference -> reference.reference();
            case ActionTemplateSegment.Papi papi -> new LiteralSegment("%" + papi.token() + "%");
          });
    }
    return new TrustedPresetAction(
        new CompiledTemplate(commandSource, segments), executeAs, delayTicks);
  }

  public static TrustedPresetAction of(String commandSource, ExecuteAs executeAs) {
    return of(commandSource, executeAs, 0, TemplateSyntax.DEFAULT);
  }

  public static TrustedPresetAction of(
      String commandSource, ExecuteAs executeAs, TemplateSyntax syntax) {
    return of(commandSource, executeAs, 0, syntax);
  }
}

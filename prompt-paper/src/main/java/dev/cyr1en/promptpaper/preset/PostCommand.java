package dev.cyr1en.promptpaper.preset;

import com.google.gson.annotations.SerializedName;
import java.util.Objects;

/**
 * Post-command definition: a side-effect command that fires when a prompt flow reaches the
 * configured lifecycle state.
 *
 * <p>Post-commands are referenced from command strings via {@code <!@id>}. The {@code command}
 * template supports session-scoped placeholders ({@code {player}}, {@code {input}}, {@code
 * {input:N}}, plus PAPI {@code %...%}) which are substituted at execution time.
 *
 * @param id the unique identifier referenced by {@code <!@id>} tags
 * @param command the raw command template (without the leading slash)
 * @param executionPolicy when the command should fire
 * @param executeAs the execution context (console or player)
 * @param delayTicks optional delay (in server ticks) before dispatch; defaults to {@code 0}
 * @param allowArgs whether an answer this command inserts may be several arguments or a selector
 *     when it runs as console; defaults to {@code false}
 * @param runOn where it runs instead of here, or null; only in the network's file
 */
public record PostCommand(
    String id,
    String command,
    @SerializedName("execution_policy") ExecutionPolicy executionPolicy,
    @SerializedName("execute_as") ExecuteAs executeAs,
    @SerializedName("delay_ticks") int delayTicks,
    @SerializedName("allow_args") boolean allowArgs,
    @SerializedName("run_on") RunOn runOn) {

  public static final int MAX_DELAY_TICKS = 72000;

  public PostCommand {
    Objects.requireNonNull(id, "id must not be null");
    Objects.requireNonNull(command, "command must not be null");
    Objects.requireNonNull(executionPolicy, "execution_policy must not be null");
    Objects.requireNonNull(executeAs, "execute_as must not be null");
    if (delayTicks < 0 || delayTicks > MAX_DELAY_TICKS) {
      throw new IllegalArgumentException(
          "delay_ticks must be between 0 and " + MAX_DELAY_TICKS + ", got: " + delayTicks);
    }
    RunOn.check(runOn, executeAs);
  }

  public PostCommand(
      String id,
      String command,
      ExecutionPolicy executionPolicy,
      ExecuteAs executeAs,
      int delayTicks,
      boolean allowArgs) {
    this(id, command, executionPolicy, executeAs, delayTicks, allowArgs, null);
  }

  public PostCommand(
      String id,
      String command,
      ExecutionPolicy executionPolicy,
      ExecuteAs executeAs,
      int delayTicks) {
    this(id, command, executionPolicy, executeAs, delayTicks, false);
  }
}

package dev.cyr1en.promptpaper.screen;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptcore.PromptTag;
import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptcore.logic.AnswerRef;
import dev.cyr1en.promptcore.logic.condition.ConditionBindings;
import dev.cyr1en.promptcore.logic.condition.ConditionEvaluationException;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptcore.session.PromptSession;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.CommandPrompterConfig;
import dev.cyr1en.promptpaper.engine.CommandOrigin;
import dev.cyr1en.promptpaper.engine.PromptEngine;
import dev.cyr1en.promptpaper.execution.coordinator.ExecutionCoordinator;
import dev.cyr1en.promptpaper.execution.postaction.ConsoleAnswerRule;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateLimits;
import dev.cyr1en.promptpaper.execution.postaction.template.PapiReferenceResolver;
import dev.cyr1en.promptpaper.execution.runtime.SessionAnswers;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptui.ComponentUtil;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Applies the current validation policy without advancing, retrying or cancelling a session. */
final class ScreenAnswerValidator {
  private static final Pattern C0_CONTROLS = Pattern.compile("[\\u0000-\\u001F\\u007F]");
  private static final Pattern ASCII_INTEGER = Pattern.compile("-?[0-9]+");
  private static final Pattern LINE_BREAKS = Pattern.compile("\\r\\n|[\\r\\n]");

  private final CommandPrompter plugin;
  private final PromptEngine engine;

  ScreenAnswerValidator(CommandPrompter plugin, PromptEngine engine) {
    this.plugin = plugin;
    this.engine = engine;
  }

  static String stripControls(String value) {
    return C0_CONTROLS.matcher(value).replaceAll("");
  }

  private static String clean(String rawAnswer) {
    // A command has no line breaks: a multiline dialog row's breaks separate words, so they become
    // spaces before the remaining control characters are stripped.
    return stripControls(LINE_BREAKS.matcher(rawAnswer != null ? rawAnswer : "").replaceAll(" "));
  }

  private static String normalize(String cleanAnswer, PromptTag tag) {
    return tag.sanitize() ? PromptSession.sanitize(cleanAnswer) : cleanAnswer;
  }

  /**
   * Whose name the proxy has to look up before {@link #validate} can check this answer: the answer
   * itself, or nobody. A player on this server needs no question, unless they are vanished. An
   * answer at once would then give them away, because the proxy takes a moment for everyone who is
   * offline and may not answer at all.
   *
   * @param fieldAlias the validator of the dialog field the answer comes from, or null
   */
  Optional<String> nameToLookUp(
      Player player, String rawAnswer, PromptTag tag, String fieldAlias, CommandOrigin origin) {
    var snapshot = plugin.getConfigLoader().snapshot();
    var validators = snapshot.validators();
    if (!validators.checksNetwork(tag.validatorAlias(), origin)
        && !validators.checksNetwork(fieldAlias, origin)) {
      return Optional.empty();
    }
    var clean = clean(rawAnswer);
    if (clean.length() > snapshot.config().maxAnswerLength()) return Optional.empty();
    var name = normalize(clean, tag);
    if (name.isBlank()) return Optional.empty();
    var here = Bukkit.getPlayerExact(name);
    return here == null || plugin.hooks().vanish().isVanished(here)
        ? Optional.of(name)
        : Optional.empty();
  }

  /**
   * Finds out which of these names belong to players on other servers. The result is there at once
   * if nobody has to be asked, and empty if the proxy or a player's server did not answer. Without
   * a proxy part, nobody is elsewhere.
   */
  CompletableFuture<Optional<Set<String>>> findElsewhere(Player player, Set<String> names) {
    var network = plugin.network();
    // If this link ends before the answer comes, that does not mean that nobody is elsewhere.
    boolean linked = network.linked(player);
    var elsewhere = ConcurrentHashMap.<String>newKeySet();
    var silent = new AtomicBoolean();
    var answers =
        names.stream()
            .map(
                name ->
                    network
                        .ask(
                            player,
                            Network.REPLY,
                            Message.ConfirmResult.class,
                            n -> new Message.Confirm(n, name, List.of(), ""))
                        .thenAccept(
                            answer -> {
                              if (answer.isEmpty() || answer.get().silent()) silent.set(true);
                              // The proxy also finds a player by UUID, which is not a name.
                              else if (answer.get().found() != null
                                  && answer.get().found().name().equalsIgnoreCase(name)) {
                                elsewhere.add(name);
                              }
                            }))
            .toArray(CompletableFuture[]::new);
    return CompletableFuture.allOf(answers)
        .thenApply(
            done ->
                silent.get()
                        && (linked
                            || network.standing(player.getUniqueId()) != Network.Standing.ABSENT)
                    ? Optional.empty()
                    : Optional.of(Set.copyOf(elsewhere)));
  }

  /**
   * Returns the normalized answer when valid, or null when rejected.
   *
   * @param answerIndex the index this answer gets in the session's answers
   * @param names who the proxy found for the answers of this prompt
   */
  String validate(
      Player player,
      String rawAnswer,
      PromptTag tag,
      int answerIndex,
      boolean delegated,
      NetworkNames names) {
    var cleanAnswer = clean(rawAnswer);
    var snapshot = plugin.getConfigLoader().snapshot();
    var i18n = snapshot.i18n();
    var settings = snapshot.config();
    int maxLen = settings != null ? settings.maxAnswerLength() : 256;
    if (cleanAnswer.length() > maxLen) {
      plugin
          .getPluginLogger()
          .debug(
              "Answer length ("
                  + cleanAnswer.length()
                  + ") exceeds maximum ("
                  + maxLen
                  + ") for "
                  + player.getName());
      player.sendMessage(
          i18n.get(
              "validation.answer_too_long", player, Placeholder.of("max", String.valueOf(maxLen))));
      return null;
    }
    if (isUnsafeConsoleAnswer(player, cleanAnswer, tag, answerIndex, delegated, settings)) {
      plugin
          .getPluginLogger()
          .debug(
              "Console-bound answer rejected (empty, whitespace or selector) for "
                  + player.getName());
      player.sendMessage(i18n.get("validation.delegated_single_argument", player));
      return null;
    }
    var answer = normalize(cleanAnswer, tag);
    switch (tag.type()) {
      case INTEGER -> {
        try {
          // parseInt also accepts '+' and non-ASCII digits, which the answer is then dispatched
          // with and command parsers reject.
          if (!ASCII_INTEGER.matcher(answer).matches()) throw new NumberFormatException(answer);
          Integer.parseInt(answer);
        } catch (NumberFormatException e) {
          plugin.getPluginLogger().debug("Integer validation failed for " + player.getName());
          player.sendMessage(i18n.get("validation.invalid_integer", player));
          return null;
        }
      }
      case STRING -> {
        if (answer.isBlank()) {
          plugin
              .getPluginLogger()
              .debug("String validation failed (blank) for " + player.getName());
          player.sendMessage(i18n.get("validation.invalid_string", player));
          return null;
        }
      }
      case NONE -> {}
    }

    if (tag.validatorAlias() != null && !tag.validatorAlias().isBlank()) {
      var validator = names.bind(snapshot.validators(), tag.validatorAlias(), player, plugin);
      var valid = validator.validate(answer);
      plugin
          .getPluginLogger()
          .debug(
              "Validator "
                  + tag.validatorAlias()
                  + " for "
                  + player.getName()
                  + ": valid="
                  + valid);
      if (!valid) {
        var msg = validator.messageOnFail();
        if (msg != null && !msg.isBlank()) {
          var expanded = PapiTextUtil.expandForPlayer(plugin, player, msg);
          if (!expanded.isBlank()) player.sendMessage(ComponentUtil.mini(expanded));
        }
        return null;
      }
    }
    return answer;
  }

  /**
   * Whether the answer must be one literal argument and is not ({@link ConsoleAnswerRule}). That
   * holds for every answer in a session started by {@code /consoledelegate} or {@code
   * /playerdelegate}, whose answers are dispatched with console or temporarily elevated
   * permissions, unless the tag carries {@code -allowargs}; and, whoever typed the command, for
   * every answer a preset action that runs as console references, unless that action sets {@code
   * allow_args}. {@code -allowargs} on the tag does not lift the second.
   */
  private boolean isUnsafeConsoleAnswer(
      Player player,
      String answer,
      PromptTag tag,
      int answerIndex,
      boolean delegated,
      CommandPrompterConfig settings) {
    boolean guarded =
        (delegated && !tag.allowsArgs())
            || consoleGuardedReferences(player, settings)
                .contains(new AnswerRef(answerIndex, AnswerRef.Part.ANSWER));
    return guarded && ConsoleAnswerRule.isUnsafe(answer, tag.sanitize());
  }

  /**
   * Whether what is known about a picked player may go where the session's commands put it: the
   * same rule as for the answer itself, applied to {@code {N.uuid}} and {@code {N.server}}. The
   * player is told when it may not.
   */
  boolean acceptsPick(
      Player player, PickedPlayer picked, PromptTag tag, int answerIndex, boolean delegated) {
    var snapshot = plugin.getConfigLoader().snapshot();
    var guarded = new HashSet<>(consoleGuardedReferences(player, snapshot.config()));
    if (delegated && !tag.allowsArgs()) {
      engine
          .getInceptionArtifacts(player.getUniqueId())
          .ifPresent(
              artifacts ->
                  guarded.addAll(
                      ConsoleAnswerRule.inlineReferences(
                          artifacts.originalPostCommands(), snapshot.config().templateSyntax())));
    }
    for (var part : List.of(AnswerRef.Part.UUID, AnswerRef.Part.SERVER)) {
      if (guarded.contains(new AnswerRef(answerIndex, part))
          && ConsoleAnswerRule.isUnsafe(SessionAnswers.partOf(picked, part), false)) {
        player.sendMessage(snapshot.i18n().get("validation.delegated_single_argument", player));
        return false;
      }
    }
    return true;
  }

  /** What console preset actions of the player's session reference. */
  private Set<AnswerRef> consoleGuardedReferences(Player player, CommandPrompterConfig settings) {
    var artifacts = engine.getInceptionArtifacts(player.getUniqueId()).orElse(null);
    if (artifacts == null) return Set.of();
    var templateSyntax = settings != null ? settings.templateSyntax() : TemplateSyntax.DEFAULT;
    return ConsoleAnswerRule.guardedReferences(
        artifacts.presetSnapshot(),
        artifacts.originalPostCommands(),
        artifacts.planDefinition() != null
            ? artifacts.planDefinition().preDispatchGates()
            : List.of(),
        templateSyntax);
  }

  /**
   * Evaluate breakIf against accepted and candidate answers, failing closed on resolution errors.
   */
  Optional<CancelReason> breakReason(
      Player player,
      PromptTag tag,
      List<String> candidateAnswers,
      Map<Integer, PickedPlayer> pickedPlayers) {
    if (tag == null || tag.breakIf() == null) {
      return Optional.empty();
    }
    var session = engine.getSession(player).orElse(null);
    var existingAnswers = session != null ? session.answers() : List.<String>of();
    var combinedAnswers = new ArrayList<String>(existingAnswers.size() + candidateAnswers.size());
    combinedAnswers.addAll(existingAnswers);
    combinedAnswers.addAll(candidateAnswers);
    try {
      boolean shouldBreak =
          tag.breakIf()
              .evaluate(
                  new BreakIfBindings(
                      new SessionAnswers(combinedAnswers, pickedPlayers),
                      ExecutionCoordinator.defaultPapiResolver(plugin, player)));
      if (shouldBreak) {
        plugin
            .getPluginLogger()
            .debug("BreakIf condition met for " + player.getName() + ": " + tag.breakIf().source());
        return Optional.of(CancelReason.MANUAL);
      }
      return Optional.empty();
    } catch (Throwable t) {
      var msg =
          t.getMessage() != null
              ? C0_CONTROLS.matcher(t.getMessage()).replaceAll("")
              : t.getClass().getSimpleName();
      if (msg.length() > 128) {
        msg = msg.substring(0, 128);
      }
      plugin
          .getPluginLogger()
          .warn(
              "BreakIf evaluation failed for %s: %s",
              player.getName(),
              tag.breakIf().hasPapiRefs() ? "invalid condition or PlaceholderAPI value" : msg);
      return Optional.of(CancelReason.ERROR);
    }
  }

  private record BreakIfBindings(SessionAnswers answers, PapiReferenceResolver placeholders)
      implements ConditionBindings {
    @Override
    public Optional<String> getAnswer(int index) {
      return getAnswer(new AnswerRef(index, AnswerRef.Part.ANSWER));
    }

    @Override
    public Optional<String> getAnswer(AnswerRef ref) {
      return Optional.ofNullable(answers.get(ref));
    }

    @Override
    public Optional<String> getPlaceholder(String placeholder) {
      return resolvePlaceholder(placeholders, placeholder);
    }
  }

  private static Optional<String> resolvePlaceholder(PapiReferenceResolver resolver, String key) {
    Optional<String> resolved;
    try {
      resolved = resolver.resolve(key);
    } catch (Throwable failure) {
      throw new ConditionEvaluationException("PlaceholderAPI resolution failed", failure);
    }
    var value =
        resolved.orElseThrow(
            () -> new ConditionEvaluationException("PlaceholderAPI value is unavailable"));
    if (value.length() > ActionTemplateLimits.MAX_INPUT_LENGTH) {
      throw new ConditionEvaluationException("PlaceholderAPI value exceeds the length limit");
    }
    if (C0_CONTROLS.matcher(value).find()) {
      throw new ConditionEvaluationException("PlaceholderAPI value contains a control character");
    }
    return resolved;
  }
}

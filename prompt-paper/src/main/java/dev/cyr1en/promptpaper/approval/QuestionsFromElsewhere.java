package dev.cyr1en.promptpaper.approval;

import dev.cyr1en.promptcore.i18n.Placeholder;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptnetwork.Message.Decision;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.approval.ApprovalCoordinator.TimeoutScheduler;
import dev.cyr1en.promptpaper.execution.runtime.ExecutionId;
import dev.cyr1en.promptpaper.preset.ApprovalGateDefinition;
import dev.cyr1en.promptpaper.screen.confirmation.ConfirmationRateLimiter;
import dev.cyr1en.promptpaper.util.CancellableTask;
import java.time.Duration;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.entity.Player;

/**
 * Questions to players on this server from someone on another one. The proxy brings them and waits
 * for the answer.
 *
 * <p>They use the capabilities and leases of this server's own approval requests. So a player has
 * one question at a time, whichever kind it is, and answers both kinds in the same way.
 *
 * <p>Everything about a question happens on the scheduler of the player who is asked. Whoever takes
 * it out of {@link #open} ends it, so it is answered at most once.
 */
final class QuestionsFromElsewhere {

  /** Stands where the id of a gate would. The gate itself is on the other server. */
  private static final String GATE = "network";

  /** Far more than people ask, and too few for another server to keep a player from prompts. */
  private static final int SHOWN_PER_MINUTE = 6;

  private static final class Question {
    final long number;
    final String asker;
    final ApprovalCapability capability;
    volatile CancellableTask timeout = () -> {};

    Question(long number, String asker, ApprovalCapability capability) {
      this.number = number;
      this.asker = asker;
      this.capability = capability;
    }
  }

  private final CommandPrompter plugin;
  private final ApprovalCapabilityRegistry capabilities;
  private final PlayerInteractionLeaseRegistry leases;
  private final ChatApprovalPresenter presenter;
  private final TimeoutScheduler timeouts;
  private final Predicate<Player> occupied;
  private final ConfirmationRateLimiter shown;
  private final Map<UUID, Question> open = new ConcurrentHashMap<>();

  /**
   * @param occupied whether a player is in the middle of something and cannot be asked now
   */
  QuestionsFromElsewhere(
      CommandPrompter plugin,
      ApprovalCapabilityRegistry capabilities,
      PlayerInteractionLeaseRegistry leases,
      ChatApprovalPresenter presenter,
      TimeoutScheduler timeouts,
      Predicate<Player> occupied) {
    this.plugin = plugin;
    this.capabilities = capabilities;
    this.leases = leases;
    this.presenter = presenter;
    this.timeouts = timeouts;
    this.occupied = occupied;
    InstantSource time = capabilities::now;
    this.shown =
        new ConfirmationRateLimiter(
            time.withZone(ZoneOffset.UTC), SHOWN_PER_MINUTE, Duration.ofMinutes(1));
  }

  /**
   * Shows a question. The same one again takes the place of the first. A player who has seen many
   * others within a minute counts as busy.
   */
  void ask(Player target, Message.AskTarget asked) {
    var uuid = target.getUniqueId();
    var before = open.get(uuid);
    boolean again = before != null && before.number == asked.question();
    if (again) {
      end(before);
    }
    int millis = Math.clamp(asked.millis(), 1, ApprovalGateDefinition.MAX_TIMEOUT * 1_000);
    var capability =
        again || shown.attemptCount(uuid) < SHOWN_PER_MINUTE
            ? reserve(target, asked.asker(), Math.ceilDiv(millis, 1_000))
            : Optional.<ApprovalCapability>empty();
    if (capability.isEmpty()) {
      plugin.network().tell(target, new Message.Answer(asked.question(), Decision.BUSY));
      return;
    }
    if (!again) {
      shown.tryAcquire(uuid);
    }
    var question = new Question(asked.question(), plain(asked.askerName()), capability.get());
    open.put(uuid, question);
    question.timeout =
        timeouts.schedule(
            target, Math.ceilDiv(millis, 50), () -> close(target, question), () -> end(question));
    presenter.present(
        target,
        question.capability,
        content(target, question, asked),
        text(target, "command.approval.typed_hint"));
  }

  private Optional<ApprovalCapability> reserve(Player target, UUID asker, int seconds) {
    var uuid = target.getUniqueId();
    var id = ExecutionId.create();
    if (occupied.test(target) || leases.acquire(uuid, id, null).isEmpty()) {
      return Optional.empty();
    }
    var ttl = ApprovalCoordinator.capabilityBackstopTtl(seconds);
    var capability = capabilities.register(id, GATE, asker, 0, uuid, ttl);
    if (capability.isEmpty()) {
      leases.releaseIfExact(uuid, id);
    }
    return capability;
  }

  private Component content(Player target, Question question, Message.AskTarget asked) {
    var asker = Placeholder.of("player", question.asker);
    var heading =
        asked.askerServer().isEmpty()
            ? text(target, "network.approval.asked", asker)
            : text(
                target,
                "network.approval.asked_from",
                asker,
                Placeholder.of("server", plain(asked.askerServer())));
    // An empty parent, so that the text does not take over how the heading looks.
    return Component.empty()
        .append(heading)
        .append(Component.newline())
        .append(Component.text(ChatApprovalPresenter.sanitize(asked.text())));
  }

  /** Whether this capability belongs to a question from another server. */
  boolean has(ApprovalCapability capability) {
    var question = open.get(capability.target());
    return question != null && question.capability.equals(capability);
  }

  void answer(Player target, ApprovalCapability capability, boolean yes) {
    var question = open.get(target.getUniqueId());
    if (question == null || !question.capability.equals(capability) || !end(question)) {
      return;
    }
    var answer = new Message.Answer(question.number, yes ? Decision.YES : Decision.NO);
    plugin.network().tell(target, answer);
  }

  void cancel(Player target, long number) {
    var question = open.get(target.getUniqueId());
    if (question != null && question.number == number) {
      close(target, question);
    }
  }

  /** The proxy asks again if this server links up within the time that is left. */
  void unlinked(Player target) {
    var question = open.get(target.getUniqueId());
    if (question != null) {
      close(target, question);
    }
  }

  /** The player has left. The proxy asks them again if they are on another server now. */
  void quit(UUID target) {
    shown.reset(target);
    var question = open.get(target);
    if (question != null) {
      end(question);
    }
  }

  private void close(Player target, Question question) {
    if (end(question)) {
      sayClosed(target, question.asker);
    }
  }

  void sayClosed(Player target, String asker) {
    target.sendMessage(text(target, "network.approval.closed", Placeholder.of("player", asker)));
  }

  private boolean end(Question question) {
    var capability = question.capability;
    if (!open.remove(capability.target(), question)) {
      return false;
    }
    question.timeout.cancel();
    capabilities.invalidateNonce(capability.nonce());
    leases.releaseIfExact(capability.target(), capability.executionId());
    return true;
  }

  Optional<String> nonce(UUID target) {
    var question = open.get(target);
    return question == null
        ? Optional.empty()
        : capabilities.getByNonce(question.capability.nonce()).map(ApprovalCapability::nonce);
  }

  /** The name of the one who asks this player, ready for a message. */
  Optional<String> asker(UUID target) {
    return Optional.ofNullable(open.get(target)).map(question -> question.asker);
  }

  int count() {
    return open.size();
  }

  void clear() {
    open.values().forEach(this::end);
    shown.clear();
  }

  private Component text(Player player, String key, Placeholder... values) {
    return plugin.getConfigLoader().getI18n().get(key, player, values);
  }

  /** A name from another server, which must not bring its own formatting into a message. */
  private static String plain(String name) {
    return MiniMessage.miniMessage().escapeTags(ChatApprovalPresenter.sanitize(name));
  }
}

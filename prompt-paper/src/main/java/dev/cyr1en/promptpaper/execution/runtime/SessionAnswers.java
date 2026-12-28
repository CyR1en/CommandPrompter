package dev.cyr1en.promptpaper.execution.runtime;

import dev.cyr1en.promptcore.logic.AnswerRef;
import dev.cyr1en.promptpaper.network.PickedPlayer;
import java.util.List;
import java.util.Map;

/**
 * What {@code {N}}, {@code {N.uuid}} and {@code {N.server}} stand for in one session.
 *
 * @param answers the answers in prompt order
 * @param pickedPlayers who was picked in PlayerUI, by answer index
 */
public record SessionAnswers(List<String> answers, Map<Integer, PickedPlayer> pickedPlayers) {

  public SessionAnswers {
    answers = answers != null ? List.copyOf(answers) : List.of();
    pickedPlayers = pickedPlayers != null ? Map.copyOf(pickedPlayers) : Map.of();
  }

  /** Returns the value, or null if there is no such answer or it is not known. */
  public String get(AnswerRef ref) {
    if (ref.index() >= answers.size()) return null;
    return ref.part() == AnswerRef.Part.ANSWER
        ? answers.get(ref.index())
        : partOf(pickedPlayers.get(ref.index()), ref.part());
  }

  /** As {@link #get(AnswerRef)}, for a reference key such as {@code 0.uuid}. */
  public String get(String key) {
    return AnswerRef.parse(key).map(this::get).orElse(null);
  }

  /** What is known about a picked player, or null. */
  public static String partOf(PickedPlayer picked, AnswerRef.Part part) {
    if (picked == null) return null;
    return switch (part) {
      case ANSWER -> picked.name();
      case UUID -> picked.id().toString();
      case SERVER -> picked.server().isEmpty() ? null : picked.server();
    };
  }
}

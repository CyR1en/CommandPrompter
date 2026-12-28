package dev.cyr1en.promptpaper.execution.postaction;

import dev.cyr1en.promptcore.logic.transform.MathMode;
import dev.cyr1en.promptcore.logic.transform.TemplateSyntax;
import dev.cyr1en.promptnetwork.Message;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.execution.dispatch.ActionProvenance;
import dev.cyr1en.promptpaper.execution.dispatch.ActionTrustLevel;
import dev.cyr1en.promptpaper.execution.dispatch.DispatchSanitizer;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateBindings;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateCompiler;
import dev.cyr1en.promptpaper.execution.postaction.template.ActionTemplateSegment;
import dev.cyr1en.promptpaper.execution.postaction.template.CompiledActionTemplate;
import dev.cyr1en.promptpaper.execution.postaction.template.PapiReferenceResolver;
import dev.cyr1en.promptpaper.execution.runtime.InputCompletion;
import dev.cyr1en.promptpaper.network.Network;
import dev.cyr1en.promptpaper.preset.ExecuteAs;
import dev.cyr1en.promptpaper.preset.ExecutionPolicy;
import dev.cyr1en.promptpaper.preset.SharedPresets;
import dev.cyr1en.promptpaper.preset.TrustedPresetAction;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.bukkit.entity.Player;

/**
 * Turns the {@code run_on} commands of a session into orders for the proxy, and sends them.
 *
 * <p>This server decides whether a command applies and fills in the gaps. The command itself stays
 * here: the side that runs it has its own copy. An order that cannot be made is left out and the
 * console learns why, because the proxy would otherwise refuse the player's command along with it.
 */
public final class RunOnOrders {
  private final CommandPrompter plugin;

  public RunOnOrders(CommandPrompter plugin) {
    this.plugin = plugin;
  }

  /**
   * The orders of a session, and what was decided about its shared presets on the way. A condition
   * must not be asked a second time after the command has run: with another answer, both branches
   * would run, or none.
   */
  public static final class Decision {
    public static final Decision NONE = new Decision(Message.Orders.NONE, Map.of());

    private final Message.Orders orders;
    private final Map<Integer, ResolvedPostAction> byPostCommand;

    private Decision(Message.Orders orders, Map<Integer, ResolvedPostAction> byPostCommand) {
      this.orders = orders;
      this.byPostCommand = byPostCommand;
    }

    public Message.Orders orders() {
      return orders;
    }

    /** The action already chosen for the post-command at this index, or null. */
    ResolvedPostAction of(int index) {
      return byPostCommand.get(index);
    }
  }

  /**
   * Decides about every post-command that has a {@code run_on}, in one of its branches at least.
   */
  public Decision decide(
      Player player,
      InputCompletion completion,
      ExecutionPolicy policy,
      PapiReferenceResolver placeholders,
      TemplateSyntax syntax) {
    var snapshot = completion.capturedPresetSnapshot();
    var decided = new HashMap<Integer, ResolvedPostAction>();
    var orders = new ArrayList<Message.Order>();
    for (int i = 0; i < completion.postCommands().size(); i++) {
      var post = completion.postCommands().get(i);
      if (post == null || !post.isPreset() || !snapshot.runsElsewhere(post.command())) continue;
      try {
        var action = PostActionResolver.resolve(post, policy, completion, placeholders, syntax);
        if (action == null) continue;
        decided.put(i, action);
        if (action.runOn() != null) {
          orders.add(order(player, completion, action, placeholders, MathMode.LEGACY));
        }
      } catch (PostActionResolutionException | IllegalArgumentException e) {
        decided.putIfAbsent(i, ResolvedPostAction.noOp());
        skipped(player, post.command(), e.getMessage());
      }
    }
    return new Decision(orders(player, snapshot.sharedHash(), orders), decided);
  }

  /** Sends the {@code on_deny} action of a gate. */
  public void sendOnDeny(
      Player player,
      InputCompletion completion,
      String gateId,
      TrustedPresetAction onDeny,
      PapiReferenceResolver placeholders,
      TemplateSyntax syntax) {
    var path = SharedPresets.onDenyPath(gateId);
    try {
      var template =
          ActionTemplateCompiler.compile(
              onDeny.command().source(), syntax, ActionTrustLevel.TRUSTED_PRESET);
      var provenance =
          ActionProvenance.trustedPreset(gateId, completion.dispatchContext().isConsoleDelegated());
      var action =
          ResolvedPostAction.ofPreset(
                  template,
                  onDeny.executeAs(),
                  onDeny.delayTicks(),
                  onDeny.allowArgs(),
                  provenance,
                  gateId)
              .elsewhere(onDeny.runOn(), path);
      var order = order(player, completion, action, placeholders, MathMode.STRICT);
      var hash = completion.capturedPresetSnapshot().sharedHash();
      send(player, orders(player, hash, List.of(order)));
    } catch (RuntimeException e) {
      skipped(player, path, e.getMessage());
    }
  }

  /** Sends orders whose command did not take them along. */
  public void send(Player player, Message.Orders orders) {
    if (orders.isEmpty()) return;
    var linked = network().standing(player.getUniqueId()) != Network.Standing.ABSENT;
    network()
        .ask(
            player,
            Network.COMMAND,
            Message.ActionsResult.class,
            request -> new Message.Actions(request, orders))
        .thenAccept(
            answer -> {
              if (answer.isEmpty()) {
                notSent(
                    player,
                    orders,
                    linked ? "the proxy did not answer" : "this server is not linked to a proxy");
              } else if (answer.get().outcome() != Message.Outcome.ACCEPTED) {
                notSent(player, orders, "the proxy refused: " + answer.get().reason());
              }
            });
  }

  /** Tells the console about orders that nobody will run. */
  public void notSent(Player player, Message.Orders orders, String reason) {
    if (orders.isEmpty()) return;
    var paths = orders.list().stream().map(Message.Order::path).collect(Collectors.joining(", "));
    skipped(player, paths, reason);
  }

  private Message.Orders orders(Player player, String hash, List<Message.Order> list) {
    if (list.isEmpty()) return Message.Orders.NONE;
    if (list.size() > Message.Orders.LIMIT) {
      skipped(player, "run_on", "more than " + Message.Orders.LIMIT + " in one command");
      return Message.Orders.NONE;
    }
    var orders = new Message.Orders(hash, list);
    var current = network().greeting(player.getUniqueId()).map(Message.Hello::presets);
    if (current.isPresent() && !current.get().equals(hash)) {
      notSent(player, orders, "the proxy has another presets.json than this prompt started with");
      return Message.Orders.NONE;
    }
    return orders;
  }

  private static Message.Order order(
      Player player,
      InputCompletion completion,
      ResolvedPostAction action,
      PapiReferenceResolver placeholders,
      MathMode math) {
    if (action.executeAs() == ExecuteAs.CONSOLE
        && !action.provenance().isConsoleAuthorized(player)) {
      throw new IllegalArgumentException(
          "the player lacks the permission " + ActionProvenance.CONSOLE_PERMISSION);
    }
    UUID picked = null;
    if (!action.runOn().onProxy()) {
      var target = completion.pickedPlayers().get(action.runOn().answer());
      if (target == null) {
        throw new IllegalArgumentException(
            "answer " + action.runOn().answer() + " was not picked in PlayerUI");
      }
      picked = target.id();
    }
    if (action.guardsAnswers()) {
      var unsafe =
          ConsoleAnswerRule.firstUnsafeAnswer(action.template(), completion.sessionAnswers());
      if (unsafe.isPresent()) {
        throw new IllegalArgumentException(
            "answer " + unsafe.getAsInt() + " is not a single argument");
      }
    }
    var bindings =
        ActionTemplateBindings.of(completion.sessionAnswers(), player.getName(), placeholders);
    var values = new ArrayList<String>();
    for (var gap : gaps(action.template())) {
      var value = value(action.template(), gap, bindings, math);
      // The other side sees only this value, and holds it to the same rule.
      if (action.guardsAnswers()
          && ConsoleAnswerRule.takesAnswer(gap)
          && ConsoleAnswerRule.isUnsafe(value, false)) {
        throw new IllegalArgumentException("an answer is not a single argument once filled in");
      }
      values.add(value);
    }
    return new Message.Order(action.path(), picked, values);
  }

  private static String value(
      CompiledActionTemplate template,
      ActionTemplateSegment gap,
      ActionTemplateBindings bindings,
      MathMode math) {
    var result =
        new CompiledActionTemplate(template.source(), template.trustLevel(), List.of(gap))
            .render(bindings, math);
    if (result.isFailure()) throw new IllegalArgumentException(result.error().message());
    return result.renderedText();
  }

  /** The parts of a command that something is filled into, in order. */
  static List<ActionTemplateSegment> gaps(CompiledActionTemplate template) {
    return template.segments().stream()
        .filter(segment -> !(segment instanceof ActionTemplateSegment.Literal))
        .toList();
  }

  private void skipped(Player player, String what, String reason) {
    if (plugin == null || plugin.getPluginLogger() == null) return;
    plugin
        .getPluginLogger()
        .warn(
            what
                + " did not run for "
                + player.getName()
                + ": "
                + DispatchSanitizer.sanitizeDetail(reason));
  }

  private Network network() {
    return plugin == null ? Network.ABSENT : plugin.network();
  }
}

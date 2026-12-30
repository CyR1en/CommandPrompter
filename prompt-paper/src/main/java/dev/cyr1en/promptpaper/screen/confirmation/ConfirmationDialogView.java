package dev.cyr1en.promptpaper.screen.confirmation;

import dev.cyr1en.promptcore.CancelReason;
import dev.cyr1en.promptpaper.config.sub.DialogConfig;
import dev.cyr1en.promptpaper.screen.PromptInputReceiver;
import dev.cyr1en.promptpaper.screen.dialog.DialogLifecycle;
import dev.cyr1en.promptui.ComponentUtil;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.DialogBase.DialogAfterAction;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Native Paper Adventure Dialog implementation of {@link ConfirmationView}.
 *
 * <p>Presents a native modal confirmation dialog with heading/body, confirm action, and decline
 * action. All operations run on the player's entity scheduler. Emits {@link
 * ConfirmationOutcome.Confirmed} or {@link ConfirmationOutcome.Declined} exactly once, and emits
 * nothing on programmatic close.
 */
public class ConfirmationDialogView implements ConfirmationView, PromptInputReceiver {

  private static final Component DEFAULT_TITLE = Component.text("Confirmation");
  private static final Component DEFAULT_CONFIRM_LABEL = Component.text("Confirm");
  private static final Component DEFAULT_DECLINE_LABEL = Component.text("Cancel");

  private final Plugin plugin;
  private final Player player;
  private final Component title;
  private final Component body;
  private final Component confirmLabel;
  private final Component confirmTooltip;
  private final Component declineLabel;
  private final Component declineTooltip;
  private final DialogLauncher launcher;
  private final Duration responseLifetime;
  private final boolean closeInventoryOnOpen;

  private Consumer<ConfirmationOutcome> callback;
  private Consumer<Throwable> failureCallback;

  private boolean open;
  private boolean dialogShown;
  private boolean programmaticClose;
  private long openGeneration;
  private ScheduledTask pendingOpenTask;

  @FunctionalInterface
  public interface DialogLauncher {
    void show(Player player, Runnable onConfirm, Runnable onDecline) throws Exception;

    default void close(Player player) {
      try {
        player.closeDialog();
      } catch (Throwable ignored) {
      }
    }
  }

  public ConfirmationDialogView(Plugin plugin, Player player) {
    this(plugin, player, DEFAULT_TITLE, (Component) null);
  }

  public ConfirmationDialogView(Plugin plugin, Player player, Component title, Component body) {
    this(plugin, player, title, body, DEFAULT_CONFIRM_LABEL, DEFAULT_DECLINE_LABEL);
  }

  public ConfirmationDialogView(
      Plugin plugin,
      Player player,
      Component title,
      Component body,
      Component confirmLabel,
      Component declineLabel) {
    this(plugin, player, title, body, confirmLabel, null, declineLabel, null);
  }

  public ConfirmationDialogView(
      Plugin plugin,
      Player player,
      Component title,
      Component body,
      Component confirmLabel,
      Component confirmTooltip,
      Component declineLabel,
      Component declineTooltip) {
    this(
        plugin,
        player,
        title,
        body,
        confirmLabel,
        confirmTooltip,
        declineLabel,
        declineTooltip,
        null);
  }

  public ConfirmationDialogView(
      Plugin plugin,
      Player player,
      Component title,
      Component body,
      Component confirmLabel,
      Component confirmTooltip,
      Component declineLabel,
      Component declineTooltip,
      DialogLauncher launcher) {
    this(
        plugin,
        player,
        title,
        body,
        confirmLabel,
        confirmTooltip,
        declineLabel,
        declineTooltip,
        launcher,
        ClickCallback.DEFAULT_LIFETIME);
  }

  ConfirmationDialogView(
      Plugin plugin,
      Player player,
      Component title,
      Component body,
      Component confirmLabel,
      Component confirmTooltip,
      Component declineLabel,
      Component declineTooltip,
      DialogLauncher launcher,
      Duration responseLifetime) {
    this(
        plugin,
        player,
        title,
        body,
        confirmLabel,
        confirmTooltip,
        declineLabel,
        declineTooltip,
        launcher,
        responseLifetime,
        true);
  }

  ConfirmationDialogView(
      Plugin plugin,
      Player player,
      Component title,
      Component body,
      Component confirmLabel,
      Component confirmTooltip,
      Component declineLabel,
      Component declineTooltip,
      DialogLauncher launcher,
      Duration responseLifetime,
      boolean closeInventoryOnOpen) {
    this.plugin = Objects.requireNonNull(plugin, "plugin must not be null");
    this.player = Objects.requireNonNull(player, "player must not be null");
    this.title = title != null ? title : DEFAULT_TITLE;
    this.body = body;
    this.confirmLabel = confirmLabel != null ? confirmLabel : DEFAULT_CONFIRM_LABEL;
    this.confirmTooltip = confirmTooltip;
    this.declineLabel = declineLabel != null ? declineLabel : DEFAULT_DECLINE_LABEL;
    this.declineTooltip = declineTooltip;
    this.launcher = launcher;
    this.responseLifetime = responseLifetime;
    this.closeInventoryOnOpen = closeInventoryOnOpen;
  }

  public ConfirmationDialogView(Plugin plugin, Player player, String title, String body) {
    this(
        plugin,
        player,
        title != null ? ComponentUtil.mini(title) : DEFAULT_TITLE,
        body != null ? ComponentUtil.mini(body) : null);
  }

  public ConfirmationDialogView(
      Plugin plugin,
      Player player,
      String title,
      String body,
      String confirmLabel,
      String declineLabel) {
    this(
        plugin,
        player,
        title != null ? ComponentUtil.mini(title) : DEFAULT_TITLE,
        body != null ? ComponentUtil.mini(body) : null,
        confirmLabel != null ? ComponentUtil.mini(confirmLabel) : DEFAULT_CONFIRM_LABEL,
        declineLabel != null ? ComponentUtil.mini(declineLabel) : DEFAULT_DECLINE_LABEL);
  }

  public ConfirmationDialogView(
      Plugin plugin,
      Player player,
      String title,
      String body,
      String confirmLabel,
      String confirmTooltip,
      String declineLabel,
      String declineTooltip) {
    this(
        plugin,
        player,
        title != null ? ComponentUtil.mini(title) : DEFAULT_TITLE,
        body != null ? ComponentUtil.mini(body) : null,
        confirmLabel != null ? ComponentUtil.mini(confirmLabel) : DEFAULT_CONFIRM_LABEL,
        confirmTooltip != null ? ComponentUtil.mini(confirmTooltip) : null,
        declineLabel != null ? ComponentUtil.mini(declineLabel) : DEFAULT_DECLINE_LABEL,
        declineTooltip != null ? ComponentUtil.mini(declineTooltip) : null);
  }

  public ConfirmationDialogView(
      Plugin plugin, Player player, DialogConfig dialogConfig, Component body) {
    this(
        plugin,
        player,
        dialogConfig.title() != null ? ComponentUtil.mini(dialogConfig.title()) : DEFAULT_TITLE,
        body,
        dialogConfig.confirm() != null && dialogConfig.confirm().label() != null
            ? ComponentUtil.mini(dialogConfig.confirm().label())
            : DEFAULT_CONFIRM_LABEL,
        dialogConfig.confirm() != null && dialogConfig.confirm().tooltip() != null
            ? ComponentUtil.mini(dialogConfig.confirm().tooltip())
            : null,
        dialogConfig.cancel() != null && dialogConfig.cancel().label() != null
            ? ComponentUtil.mini(dialogConfig.cancel().label())
            : DEFAULT_DECLINE_LABEL,
        dialogConfig.cancel() != null && dialogConfig.cancel().tooltip() != null
            ? ComponentUtil.mini(dialogConfig.cancel().tooltip())
            : null,
        null,
        ClickCallback.DEFAULT_LIFETIME,
        dialogConfig.closeInventoryOnOpen());
  }

  public ConfirmationDialogView(
      Plugin plugin, Player player, DialogConfig dialogConfig, String body) {
    this(plugin, player, dialogConfig, body != null ? ComponentUtil.mini(body) : null);
  }

  private DialogLauncher resolveLauncher() {
    return launcher != null ? launcher : new NativeDialogLauncher();
  }

  @Override
  public synchronized void open(Consumer<ConfirmationOutcome> callback) {
    if (open) return;
    this.callback = Objects.requireNonNull(callback, "callback must not be null");
    this.programmaticClose = false;
    this.dialogShown = false;
    this.pendingOpenTask = null;
    final long openToken = ++this.openGeneration;
    var handledSyncFailure = new AtomicReference<Throwable>();
    ScheduledTask scheduledTask;

    try {
      var activeLauncher = resolveLauncher();
      this.open = true;

      Consumer<ScheduledTask> openAction =
          task -> {
            boolean shouldCloseInventory;
            synchronized (this) {
              if (!open || programmaticClose || this.openGeneration != openToken) return;
              this.pendingOpenTask = null;
              shouldCloseInventory = closeInventoryOnOpen;
            }
            if (shouldCloseInventory && DialogLifecycle.hasOpenContainerInventory(player)) {
              try {
                player.closeInventory();
              } catch (RuntimeException ignored) {
              }
            }
            Throwable failure = null;
            synchronized (this) {
              if (!open || programmaticClose || this.openGeneration != openToken) return;
              try {
                activeLauncher.show(
                    player, () -> handleConfirm(openToken), () -> handleDecline(openToken));
                this.dialogShown = true;
              } catch (Throwable t) {
                failure = t;
              }
            }
            if (failure != null) {
              try {
                handleOpenFailure(failure, openToken);
              } catch (Throwable rethrown) {
                handledSyncFailure.set(rethrown);
                throw rethrown;
              }
            }
          };
      Runnable retiredAction =
          () -> {
            boolean shouldFail;
            synchronized (this) {
              if (this.openGeneration != openToken) return;
              this.pendingOpenTask = null;
              shouldFail = open && !programmaticClose;
            }
            if (shouldFail) {
              handleOpenFailure(
                  new IllegalStateException(
                      "Entity scheduler retired before dialog could be opened"),
                  openToken);
            }
          };
      var deferForInventoryClose =
          closeInventoryOnOpen && DialogLifecycle.hasOpenContainerInventory(player);
      scheduledTask =
          deferForInventoryClose
              ? player.getScheduler().runDelayed(plugin, openAction, retiredAction, 1L)
              : player.getScheduler().run(plugin, openAction, retiredAction);
    } catch (Throwable t) {
      if (handledSyncFailure.get() == t) {
        rethrowUnchecked(t);
      }
      handleOpenFailure(t, openToken);
      return;
    }

    if (scheduledTask == null) {
      handleOpenFailure(
          new IllegalStateException("Failed to schedule dialog open on entity scheduler"),
          openToken);
    } else if (this.openGeneration == openToken && open && !dialogShown && !programmaticClose) {
      this.pendingOpenTask = scheduledTask;
    }
  }

  @Override
  public void close() {
    ScheduledTask pending;
    boolean wasShown;
    synchronized (this) {
      if (!open) return;
      this.open = false;
      wasShown = this.dialogShown;
      this.dialogShown = false;
      this.programmaticClose = true;
      this.openGeneration++;
      this.callback = null;
      pending = this.pendingOpenTask;
      this.pendingOpenTask = null;
    }

    if (pending != null) {
      try {
        pending.cancel();
      } catch (Throwable ignored) {
      }
    }
    if (wasShown) {
      closeClientDialog();
    }
  }

  /**
   * Cancels a deferred open and drops pending callbacks without closing an already-shown client
   * dialog, so teardown can still close it on the client when appropriate.
   */
  void invalidatePendingOpen() {
    ScheduledTask pending;
    synchronized (this) {
      pending = this.pendingOpenTask;
      this.pendingOpenTask = null;
      this.callback = null;
      this.failureCallback = null;
      this.openGeneration++;
      if (!dialogShown) {
        this.open = false;
        this.programmaticClose = true;
      }
    }
    if (pending != null) {
      try {
        pending.cancel();
      } catch (Throwable ignored) {
      }
    }
  }

  @Override
  public void onDialogDismissed(CancelReason reason, boolean cancelPending) {
    Consumer<ConfirmationOutcome> cb;
    ScheduledTask pending;
    boolean wasShown;
    synchronized (this) {
      if (!open || programmaticClose || (!cancelPending && !dialogShown)) return;
      this.open = false;
      wasShown = this.dialogShown;
      this.dialogShown = false;
      this.programmaticClose = true;
      this.openGeneration++;
      cb = this.callback;
      this.callback = null;
      pending = this.pendingOpenTask;
      this.pendingOpenTask = null;
    }

    if (pending != null) {
      try {
        pending.cancel();
      } catch (Throwable ignored) {
      }
    }
    if (wasShown) {
      closeClientDialogDirect();
    }

    if (cb != null) {
      cb.accept(ConfirmationOutcome.cancelled(reason != null ? reason : CancelReason.GUI_EXIT));
    }
  }

  @Override
  public synchronized boolean isOpen() {
    return open;
  }

  @Override
  public synchronized void onOpenFailure(Consumer<Throwable> failureCallback) {
    this.failureCallback = failureCallback;
  }

  private void handleConfirm(long expectedToken) {
    try {
      player
          .getScheduler()
          .run(
              plugin,
              task -> {
                Consumer<ConfirmationOutcome> cb;
                synchronized (this) {
                  if (!open || programmaticClose || this.openGeneration != expectedToken) return;
                  this.open = false;
                  this.dialogShown = false;
                  this.programmaticClose = true;
                  this.openGeneration++;
                  cb = this.callback;
                  this.callback = null;
                }

                closeClientDialogDirect();

                if (cb != null) {
                  cb.accept(ConfirmationOutcome.confirmed());
                }
              },
              null);
    } catch (Throwable t) {
      Consumer<ConfirmationOutcome> cb;
      synchronized (this) {
        if (!open || programmaticClose || this.openGeneration != expectedToken) return;
        this.open = false;
        this.dialogShown = false;
        this.programmaticClose = true;
        this.openGeneration++;
        cb = this.callback;
        this.callback = null;
      }
      if (cb != null) {
        cb.accept(ConfirmationOutcome.confirmed());
      }
    }
  }

  private void handleDecline(long expectedToken) {
    try {
      player
          .getScheduler()
          .run(
              plugin,
              task -> {
                Consumer<ConfirmationOutcome> cb;
                synchronized (this) {
                  if (!open || programmaticClose || this.openGeneration != expectedToken) return;
                  this.open = false;
                  this.dialogShown = false;
                  this.programmaticClose = true;
                  this.openGeneration++;
                  cb = this.callback;
                  this.callback = null;
                }

                closeClientDialogDirect();

                if (cb != null) {
                  cb.accept(ConfirmationOutcome.declined());
                }
              },
              null);
    } catch (Throwable t) {
      Consumer<ConfirmationOutcome> cb;
      synchronized (this) {
        if (!open || programmaticClose || this.openGeneration != expectedToken) return;
        this.open = false;
        this.dialogShown = false;
        this.programmaticClose = true;
        this.openGeneration++;
        cb = this.callback;
        this.callback = null;
      }
      if (cb != null) {
        cb.accept(ConfirmationOutcome.declined());
      }
    }
  }

  private void handleOpenFailure(Throwable t, long expectedToken) {
    Consumer<Throwable> failureCb;
    ScheduledTask pending;
    synchronized (this) {
      if (this.openGeneration != expectedToken) return;
      this.open = false;
      this.dialogShown = false;
      this.openGeneration++;
      this.callback = null;
      pending = this.pendingOpenTask;
      this.pendingOpenTask = null;
      failureCb = this.failureCallback;
    }
    if (pending != null) {
      try {
        pending.cancel();
      } catch (Throwable ignored) {
      }
    }
    if (failureCb != null) {
      failureCb.accept(t);
    } else {
      rethrowUnchecked(t);
    }
  }

  private static void rethrowUnchecked(Throwable t) {
    if (t instanceof RuntimeException re) {
      throw re;
    }
    if (t instanceof Error err) {
      throw err;
    }
    throw new RuntimeException(t);
  }

  private void closeClientDialog() {
    try {
      player.getScheduler().run(plugin, task -> closeClientDialogDirect(), null);
    } catch (Throwable refused) {
      // A disabled plugin cannot schedule (plugin disable tears screens down this way).
      closeClientDialogDirect();
    }
  }

  private void closeClientDialogDirect() {
    try {
      if (launcher != null) {
        launcher.close(player);
      } else {
        player.closeDialog();
      }
    } catch (Throwable ignored) {
    }
  }

  private class NativeDialogLauncher implements DialogLauncher {

    @Override
    public void show(Player targetPlayer, Runnable onConfirm, Runnable onDecline) {
      var options = DialogLifecycle.clickOptions(responseLifetime);

      var confirmBtnBuilder =
          ActionButton.builder(confirmLabel)
              .action(
                  DialogAction.customClick(
                      (view, audience) -> {
                        if (DialogLifecycle.isOwner(targetPlayer, audience)) onConfirm.run();
                      },
                      options));
      if (confirmTooltip != null && !confirmTooltip.equals(Component.empty())) {
        confirmBtnBuilder.tooltip(confirmTooltip);
      }
      var confirmBtn = confirmBtnBuilder.build();

      var declineBtnBuilder =
          ActionButton.builder(declineLabel)
              .action(
                  DialogAction.customClick(
                      (view, audience) -> {
                        if (DialogLifecycle.isOwner(targetPlayer, audience)) onDecline.run();
                      },
                      options));
      if (declineTooltip != null && !declineTooltip.equals(Component.empty())) {
        declineBtnBuilder.tooltip(declineTooltip);
      }
      var declineBtn = declineBtnBuilder.build();

      var baseBuilder =
          DialogBase.builder(title)
              .canCloseWithEscape(false)
              .pause(false)
              .afterAction(DialogAfterAction.NONE);

      if (body != null && !body.equals(Component.empty())) {
        baseBuilder.body(List.of(DialogBody.plainMessage(body)));
      }

      var dialog =
          Dialog.create(
              factory ->
                  factory
                      .empty()
                      .base(baseBuilder.build())
                      .type(
                          io.papermc.paper.registry.data.dialog.type.DialogType.confirmation(
                              confirmBtn, declineBtn)));

      targetPlayer.showDialog(dialog);
    }

    @Override
    public void close(Player targetPlayer) {
      try {
        targetPlayer.closeDialog();
      } catch (Throwable ignored) {
      }
    }
  }

  public Plugin getPlugin() {
    return plugin;
  }

  public Player getPlayer() {
    return player;
  }

  public Component getTitle() {
    return title;
  }

  public Component getBody() {
    return body;
  }

  public Component getConfirmLabel() {
    return confirmLabel;
  }

  public Component getConfirmTooltip() {
    return confirmTooltip;
  }

  public Component getDeclineLabel() {
    return declineLabel;
  }

  public Component getDeclineTooltip() {
    return declineTooltip;
  }

  public DialogLauncher getLauncher() {
    return launcher;
  }
}

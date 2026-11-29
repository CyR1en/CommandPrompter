package dev.cyr1en.promptpaper.util;

import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.CommandPrompterConfig;
import java.util.ArrayList;
import java.util.IllegalFormatException;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

/**
 * Configurable logger that emits output through Paper's {@link ComponentLogger}. Supports a {@code
 * fancy} mode with color-gradient prefixes and level-based default colors, plus a {@code debug}
 * mode that automatically prepends the calling class name via {@link StackWalker}.
 *
 * <p>A message logged <b>without</b> arguments is plain text: it is never used as a {@link
 * String#format} pattern nor parsed as MiniMessage, because callers routinely build it by
 * concatenating dynamic (often player-typed) text. A message logged <b>with</b> arguments is a
 * constant template: its {@link String#format}-style specifiers are replaced by the arguments and
 * its MiniMessage markup (such as {@code <green>...</green>}) is rendered, while each argument is
 * inserted as plain text. Pass dynamic text only as an argument, never concatenated into a
 * template. In both cases line breaks and other control characters in dynamic text are shown
 * escaped (for example {@code \n}), so they cannot start a forged console line.
 */
public class PluginLogger {

  private static final StackWalker STACK_WALKER =
      StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
  private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

  // MiniMessage gradient definitions.
  private static final String NORMAL_GRADIENT = "#c6a0f6:#8aadf4";
  private static final String DEBUG_GRADIENT = "#ee99a0:#f5a97f";

  private static final String PREFIX_DEFAULT = "[CommandPrompter]";

  private static final TextColor WARN_COLOR = TextColor.fromHexString("#f5a97f");
  private static final TextColor ERR_COLOR = TextColor.fromHexString("#ed8796");
  private static final TextColor DEBUG_COLOR = TextColor.fromHexString("#eed49f");

  /** Tag name prefix for the placeholders that carry format arguments into a template. */
  private static final String ARG_TAG = "cp_log_arg_";

  private final CommandPrompter plugin;
  private final ComponentLogger componentLogger;

  private volatile Component prefix;
  private volatile Component debugPrefix;
  private volatile boolean isFancy;
  private volatile boolean debugMode;

  public PluginLogger(CommandPrompter plugin) {
    this(plugin, ComponentLogger.logger(""));
  }

  PluginLogger(CommandPrompter plugin, ComponentLogger componentLogger) {
    this.plugin = plugin;
    this.componentLogger = componentLogger;
    isFancy = true;
    debugMode = false;
    rebuildPrefixes();
  }

  /** Rebuilds prefixes and debug flag from the current config values. */
  public void reload(CommandPrompterConfig config) {
    isFancy = config.fancyLogger();
    debugMode = config.debugMode();
    rebuildPrefixes();
  }

  /** Reloads configuration from the plugin's current config file. */
  public void reload() {
    reload(plugin.getConfigLoader().getConfig());
  }

  private void rebuildPrefixes() {
    // Derive the debug prefix name from the default prefix.
    var plainPrefix = PREFIX_DEFAULT;
    var debugName = plainPrefix.substring(0, plainPrefix.length() - 1) + "-Debug]";

    var sepText = ">>";
    var sep =
        isFancy
            ? MINI_MESSAGE.deserialize("<color:#a6da95>" + sepText + "</color>")
            : Component.text(sepText);
    var normal =
        isFancy
            ? MINI_MESSAGE.deserialize(
                "<gradient:" + NORMAL_GRADIENT + ">" + plainPrefix + "</gradient>")
            : Component.text(plainPrefix);
    var debug =
        isFancy
            ? MINI_MESSAGE.deserialize(
                "<gradient:" + DEBUG_GRADIENT + ">" + debugName + "</gradient>")
            : Component.text(debugName);

    this.prefix = normal.append(Component.space()).append(sep).append(Component.space());
    this.debugPrefix = debug.append(Component.space()).append(sep).append(Component.space());
  }

  // Public API

  /** Logs an informational message with the standard prefix. */
  public void info(String msg, Object... args) {
    emit(Level.INFO, prefix, render(msg, args));
  }

  /** Logs a warning message, colorized in fancy mode. */
  public void warn(String msg, Object... args) {
    emit(Level.WARNING, prefix, colorize(WARN_COLOR, render(msg, args)));
  }

  /** Logs a severe/error message, colorized red in fancy mode. */
  public void err(String msg, Object... args) {
    emit(Level.SEVERE, prefix, colorize(ERR_COLOR, render(msg, args)));
  }

  /**
   * Logs a debug message only when debug mode is enabled. Automatically prepends the calling class
   * name via {@link StackWalker}.
   */
  public void debug(String msg, Object... args) {
    if (!debugMode) return;
    var caller = STACK_WALKER.getCallerClass();
    var callerName =
        caller != null && !caller.getSimpleName().isBlank() ? caller.getSimpleName() : "?";
    var tagged = Component.text("[" + callerName + "] - ").append(render(msg, args));
    emit(Level.INFO, debugPrefix, colorize(DEBUG_COLOR, tagged));
  }

  // Internals

  private Component colorize(TextColor color, Component body) {
    return isFancy ? Component.text().color(color).append(body).build() : body;
  }

  /**
   * Renders a message. Without arguments {@code msg} is plain text. With arguments it is a constant
   * template: each valid {@link String#format} specifier is formatted with its argument and
   * inserted as unparsed text, and the rest of the template is parsed as MiniMessage.
   */
  static Component render(String msg, Object... args) {
    if (msg == null) return Component.text("null");
    if (args == null || args.length == 0) return Component.text(neutralize(msg));

    var template = new StringBuilder();
    var resolvers = new ArrayList<TagResolver>();
    var matcher = FormatUtil.FORMAT_SPECIFIER_PATTERN.matcher(msg);
    int last = 0;
    int nextArg = 0;
    while (matcher.find()) {
      template.append(msg, last, matcher.start());
      last = matcher.end();
      var spec = matcher.group();
      if (spec.equals("%%")) {
        template.append('%');
        continue;
      }
      if (spec.equals("%n")) {
        template.append(System.lineSeparator());
        continue;
      }
      int argIndex;
      var index = matcher.group(1);
      if (index != null) {
        argIndex = Integer.parseInt(index, 0, index.length() - 1, 10) - 1;
        spec = "%" + spec.substring(1 + index.length());
      } else {
        argIndex = nextArg++;
      }
      var arg = argIndex >= 0 && argIndex < args.length ? args[argIndex] : null;
      var name = ARG_TAG + resolvers.size();
      resolvers.add(Placeholder.unparsed(name, neutralize(formatOne(spec, arg))));
      template.append('<').append(name).append('>');
    }
    template.append(msg, last, msg.length());
    return MINI_MESSAGE.deserialize(template.toString(), TagResolver.resolver(resolvers));
  }

  private static String formatOne(String spec, Object arg) {
    try {
      return String.format(spec, arg);
    } catch (IllegalFormatException e) {
      return String.valueOf(arg);
    }
  }

  /**
   * Escapes line breaks and other control characters (except tab) so dynamic text always stays on
   * the log line it was written to.
   */
  static String neutralize(String text) {
    StringBuilder out = null;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      boolean unsafe = (Character.isISOControl(c) && c != '\t') || c == '\u2028' || c == '\u2029';
      if (!unsafe) {
        if (out != null) out.append(c);
        continue;
      }
      if (out == null) out = new StringBuilder(text.length() + 16).append(text, 0, i);
      switch (c) {
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        default -> out.append(String.format("\\u%04X", (int) c));
      }
    }
    return out == null ? text : out.toString();
  }

  /** Dispatches {@code body}, appended to {@code pre}, at the given {@link Level}. */
  private void emit(Level level, Component pre, Component body) {
    var composed = pre.append(body);
    switch (level.getName()) {
      case "SEVERE" -> componentLogger.error(composed);
      case "WARNING" -> componentLogger.warn(composed);
      case "FINE", "FINER", "CONFIG" -> componentLogger.debug(composed);
      case "FINEST" -> componentLogger.trace(composed);
      default -> componentLogger.info(composed);
    }
  }
}

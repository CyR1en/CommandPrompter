package dev.cyr1en.promptpaper.i18n;

import dev.cyr1en.promptcore.i18n.AbstractI18n;
import dev.cyr1en.promptui.ComponentUtil;
import java.io.File;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * Paper-specific i18n implementation.
 *
 * <p>Produces {@link Component} instances from translated message strings using the following
 * formatting pipeline:
 *
 * <ol>
 *   <li>{@link #preFormat} — expands external placeholders via the configured expander (backed by
 *       {@code PlaceholderService} in production, safe no-op when absent)
 *   <li>{@link AbstractI18n#applyPlaceholders} — replaces {@code %key%} tokens with the supplied
 *       {@link Placeholder} values
 *   <li>{@link #postFormat} — parses the resulting string with MiniMessage to produce the final
 *       {@link Component}
 * </ol>
 *
 * <p>Call sites use the inherited {@link #get(String, Placeholder...)} and {@link #get(String,
 * Player, Placeholder...)} overloads.
 */
public class PaperI18n extends AbstractI18n<Component, Player> {

  private final BiFunction<Player, String, String> placeholderExpander;

  /**
   * Constructs and immediately loads the merged property set for the given locale without external
   * placeholder expansion.
   */
  public PaperI18n(String locale, File baseDir, ClassLoader pluginClassLoader, Logger logger) {
    this(locale, baseDir, pluginClassLoader, logger, (player, text) -> text);
  }

  /**
   * Constructs and immediately loads the merged property set for the given locale, using {@code
   * placeholderExpander} to expand player-scoped placeholders before message substitution.
   */
  public PaperI18n(
      String locale,
      File baseDir,
      ClassLoader pluginClassLoader,
      Logger logger,
      BiFunction<Player, String, String> placeholderExpander) {
    super(locale, baseDir, pluginClassLoader, logger);
    this.placeholderExpander = Objects.requireNonNull(placeholderExpander, "placeholderExpander");
  }

  /**
   * Expands external placeholders in {@code text} for the given player.
   *
   * <p>This runs <em>before</em> the custom {@code %key%} substitution so that expanded results can
   * themselves contain {@code %key%} tokens if needed.
   */
  @Override
  protected String preFormat(String text, Player context) {
    if (text == null || text.isEmpty() || context == null) return text;
    var expanded = placeholderExpander.apply(context, text);
    return expanded != null ? expanded : text;
  }

  /**
   * Parses the fully substituted string with MiniMessage (plus legacy {@code §} codes from
   * PlaceholderAPI) and returns a {@link Component}. Literal {@code &} characters are preserved.
   *
   * @param text the substituted message string (MiniMessage-formatted)
   * @param context unused for this implementation
   * @return the parsed {@link Component}
   */
  @Override
  protected Component postFormat(String text, Player context) {
    return ComponentUtil.miniSection(text);
  }
}

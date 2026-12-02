package dev.cyr1en.promptui;

import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Validates and applies {@code minecraft:item_model} keys to Bukkit {@link ItemMeta} / {@link
 * ItemStack} instances.
 *
 * <p>Blank or {@code null} values are treated as unset (no-op). Non-blank values must match
 * lowercase Minecraft resource-location syntax ({@code [namespace:]path}, up to {@value
 * #MAX_KEY_LENGTH} characters); bare paths default to the {@code minecraft:} namespace via {@link
 * NamespacedKey#fromString(String)}.
 *
 * <p>Application degrades cleanly when running against pre-1.21.4 runtimes or test shims that do
 * not implement {@link ItemMeta#setItemModel(NamespacedKey)}.
 */
public final class ItemModelUtil {

  public static final int MAX_KEY_LENGTH = 256;
  public static final Pattern KEY_PATTERN = Pattern.compile("^(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+$");
  private static final Pattern C0_CONTROLS = Pattern.compile("[\\u0000-\\u001F\\u007F]");

  private ItemModelUtil() {}

  /**
   * Returns {@code true} when {@code raw} is a syntactically valid {@code item_model} resource
   * location.
   */
  public static boolean isValid(String raw) {
    return parse(raw).isPresent();
  }

  /**
   * Parses {@code raw} into a {@link NamespacedKey}, returning {@link Optional#empty()} if {@code
   * raw} is {@code null}, blank, exceeds {@value #MAX_KEY_LENGTH} characters, contains control
   * characters, or violates resource-location syntax.
   */
  public static Optional<NamespacedKey> parse(String raw) {
    if (raw == null || raw.isBlank()) return Optional.empty();
    if (raw.length() > MAX_KEY_LENGTH) return Optional.empty();
    if (C0_CONTROLS.matcher(raw).find()) return Optional.empty();
    if (!KEY_PATTERN.matcher(raw).matches()) return Optional.empty();
    return Optional.ofNullable(NamespacedKey.fromString(raw));
  }

  /**
   * Resolves a configured {@code item_model} string to a {@link NamespacedKey}.
   *
   * <p>{@code null} and blank values return {@link Optional#empty()} silently. Non-blank invalid
   * values invoke {@code warn} (if non-null) and return {@link Optional#empty()}.
   */
  public static Optional<NamespacedKey> resolve(String raw, String context, Consumer<String> warn) {
    if (raw == null || raw.isBlank()) return Optional.empty();
    var parsed = parse(raw);
    if (parsed.isEmpty() && warn != null) {
      warn.accept("[ItemModel] Invalid item_model '" + raw + "' in " + context + ", ignoring");
    }
    return parsed;
  }

  /**
   * Applies the configured {@code item_model} to {@code meta} if valid, logging via {@code warn}
   * when non-blank and malformed.
   *
   * @return {@code true} if {@link ItemMeta#setItemModel(NamespacedKey)} succeeded
   */
  public static boolean apply(ItemMeta meta, String raw, String context, Consumer<String> warn) {
    var key = resolve(raw, context, warn);
    if (key.isEmpty() || meta == null) return false;
    return applyKey(meta, key.get());
  }

  /**
   * Convenience overload that resolves and applies {@code item_model} directly onto an {@link
   * ItemStack}'s {@link ItemMeta}.
   *
   * @return {@code true} if the item model was written back to {@code item}
   */
  public static boolean apply(ItemStack item, String raw, String context, Consumer<String> warn) {
    var key = resolve(raw, context, warn);
    if (key.isEmpty() || item == null) return false;
    var meta = item.getItemMeta();
    if (meta == null) return false;
    if (!applyKey(meta, key.get())) return false;
    item.setItemMeta(meta);
    return true;
  }

  private static boolean applyKey(ItemMeta meta, NamespacedKey key) {
    try {
      meta.setItemModel(key);
      return true;
    } catch (NoSuchMethodError | AbstractMethodError e) {
      return false;
    }
  }
}

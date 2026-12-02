package dev.cyr1en.promptui;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.Nullable;

/**
 * Validates and applies {@code minecraft:item_model} keys to Bukkit {@link ItemMeta} / {@link
 * ItemStack} instances.
 *
 * <p>Blank or {@code null} values are treated as unset (no-op). Non-blank values must match
 * lowercase Minecraft resource-location syntax ({@code [namespace:]path}) whose canonical {@code
 * namespace:path} form is at most {@value #MAX_KEY_LENGTH} characters; bare paths default to the
 * {@code minecraft:} namespace via {@link NamespacedKey#fromString(String)}.
 *
 * <p>Application degrades cleanly when running against pre-1.21.4 runtimes or test shims that do
 * not implement {@link ItemMeta#setItemModel(NamespacedKey)}, and provides an {@link Applier} test
 * seam mirroring {@link dev.cyr1en.promptui.util.BedrockUtil}.
 */
public final class ItemModelUtil {

  public static final int MAX_KEY_LENGTH = 256;
  public static final int MAX_LOG_VALUE_LENGTH = 64;
  public static final Pattern KEY_PATTERN = Pattern.compile("^(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+$");

  /** Strategy for writing a resolved {@code item_model} key onto an {@link ItemMeta}. */
  @FunctionalInterface
  public interface Applier {
    boolean apply(ItemMeta meta, NamespacedKey key);
  }

  private static volatile @Nullable Applier customApplier;
  private static final AtomicBoolean unsupportedLogged = new AtomicBoolean(false);

  private ItemModelUtil() {}

  /**
   * Installs a custom {@link Applier} for unit tests running against API shims without {@link
   * ItemMeta#setItemModel(NamespacedKey)}. Pass {@code null} to restore default behavior.
   */
  public static void setApplier(@Nullable Applier applier) {
    customApplier = applier;
  }

  /** Resets any custom test applier and one-time unsupported-API warning state. */
  public static void reset() {
    customApplier = null;
    unsupportedLogged.set(false);
  }

  /**
   * Returns {@code true} when {@code raw} is a syntactically valid {@code item_model} resource
   * location.
   */
  public static boolean isValid(String raw) {
    return parse(raw).isPresent();
  }

  /**
   * Parses {@code raw} into a {@link NamespacedKey}, returning {@link Optional#empty()} if {@code
   * raw} is {@code null}, blank, violates resource-location syntax, or produces a canonical key
   * longer than {@value #MAX_KEY_LENGTH} characters.
   */
  public static Optional<NamespacedKey> parse(String raw) {
    if (raw == null || raw.isBlank()) return Optional.empty();
    if (raw.length() > MAX_KEY_LENGTH) return Optional.empty();
    if (!KEY_PATTERN.matcher(raw).matches()) return Optional.empty();
    var key = NamespacedKey.fromString(raw);
    if (key == null || key.toString().length() > MAX_KEY_LENGTH) return Optional.empty();
    return Optional.of(key);
  }

  /**
   * Formats a raw untrusted {@code item_model} value safely for warning logs by replacing control
   * characters and truncating values longer than {@value #MAX_LOG_VALUE_LENGTH} characters.
   */
  public static String summarize(String raw) {
    if (raw == null) return "null";
    int limit = Math.min(raw.length(), MAX_LOG_VALUE_LENGTH);
    var sb = new StringBuilder(limit + 3);
    for (int i = 0; i < limit; i++) {
      char c = raw.charAt(i);
      if (c < 0x20 || c == 0x7F) {
        sb.append('?');
      } else {
        sb.append(c);
      }
    }
    if (raw.length() > MAX_LOG_VALUE_LENGTH) {
      sb.append("...");
    }
    return sb.toString();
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
      warn.accept(
          "[ItemModel] Invalid item_model '" + summarize(raw) + "' in " + context + ", ignoring");
    }
    return parsed;
  }

  /**
   * Applies the configured {@code item_model} string to {@code meta} if valid, logging via {@code
   * warn} when non-blank and malformed.
   *
   * @return {@code true} if the item model was applied
   */
  public static boolean apply(ItemMeta meta, String raw, String context, Consumer<String> warn) {
    var key = resolve(raw, context, warn);
    if (key.isEmpty() || meta == null) return false;
    return applyKey(meta, key.get(), warn);
  }

  /**
   * Applies a pre-validated {@link NamespacedKey} directly to {@code meta}.
   *
   * @return {@code true} if the item model was applied
   */
  public static boolean apply(ItemMeta meta, NamespacedKey key) {
    if (meta == null || key == null) return false;
    return applyKey(meta, key, null);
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
    if (!applyKey(meta, key.get(), warn)) return false;
    item.setItemMeta(meta);
    return true;
  }

  /**
   * Applies a pre-validated {@link NamespacedKey} directly onto an {@link ItemStack}'s {@link
   * ItemMeta}.
   *
   * @return {@code true} if the item model was written back to {@code item}
   */
  public static boolean apply(ItemStack item, NamespacedKey key) {
    if (item == null || key == null) return false;
    var meta = item.getItemMeta();
    if (meta == null) return false;
    if (!applyKey(meta, key, null)) return false;
    item.setItemMeta(meta);
    return true;
  }

  private static boolean applyKey(ItemMeta meta, NamespacedKey key, Consumer<String> warn) {
    Applier override = customApplier;
    if (override != null) {
      return override.apply(meta, key);
    }
    try {
      meta.setItemModel(key);
      return true;
    } catch (NoSuchMethodError | AbstractMethodError e) {
      if (unsupportedLogged.compareAndSet(false, true) && warn != null) {
        warn.accept(
            "[ItemModel] ItemMeta#setItemModel is unavailable on this server API; item_model"
                + " overrides will be skipped");
      }
      return false;
    }
  }
}

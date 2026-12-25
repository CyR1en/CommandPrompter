package dev.cyr1en.promptpaper.hook.capability;

import dev.cyr1en.promptpaper.screen.playerui.CacheFilter;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Exposes live hook-contributed player-list filters alongside the reserved filter key patterns
 * declared by all hook descriptors (so unavailable hook keys match nobody rather than being
 * misparsed as built-in filters).
 */
public final class PlayerFilterService {

  private final Supplier<List<CacheFilter>> activeFiltersSupplier;
  private final Supplier<List<Pattern>> reservedPatternsSupplier;

  public PlayerFilterService(
      Supplier<List<CacheFilter>> activeFiltersSupplier,
      Supplier<List<Pattern>> reservedPatternsSupplier) {
    this.activeFiltersSupplier = activeFiltersSupplier;
    this.reservedPatternsSupplier = reservedPatternsSupplier;
  }

  /** Returns the currently active hook-provided filters from the latest atomic hook snapshot. */
  public List<CacheFilter> activeFilters() {
    return activeFiltersSupplier.get();
  }

  /** Returns all filter key patterns reserved by hook descriptors. */
  public List<Pattern> reservedPatterns() {
    return reservedPatternsSupplier.get();
  }
}

package dev.cyr1en.promptpaper.hook.capability;

import dev.cyr1en.promptpaper.hook.FilterKey;
import dev.cyr1en.promptpaper.screen.playerui.CacheFilter;
import java.util.List;
import java.util.function.Supplier;

/**
 * Exposes live hook-contributed player-list filters alongside the reserved filter keys declared by
 * all hook descriptors (so unavailable hook keys match nobody rather than being misparsed as
 * built-in filters).
 */
public final class PlayerFilterService {

  private final Supplier<List<CacheFilter>> activeFiltersSupplier;
  private final Supplier<List<FilterKey>> reservedFiltersSupplier;

  public PlayerFilterService(
      Supplier<List<CacheFilter>> activeFiltersSupplier,
      Supplier<List<FilterKey>> reservedFiltersSupplier) {
    this.activeFiltersSupplier = activeFiltersSupplier;
    this.reservedFiltersSupplier = reservedFiltersSupplier;
  }

  /** Returns the currently active hook-provided filters from the latest atomic hook snapshot. */
  public List<CacheFilter> activeFilters() {
    return activeFiltersSupplier.get();
  }

  /** Returns all filter keys reserved by hook descriptors. */
  public List<FilterKey> reservedFilters() {
    return reservedFiltersSupplier.get();
  }
}

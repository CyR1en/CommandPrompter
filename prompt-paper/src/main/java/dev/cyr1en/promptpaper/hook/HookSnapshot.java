package dev.cyr1en.promptpaper.hook;

import dev.cyr1en.promptpaper.screen.playerui.CacheFilter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable read snapshot published atomically by {@link HookManager} via a {@code volatile}
 * reference, providing lock-free, Folia-safe capability lookups across region and async threads.
 */
final class HookSnapshot {

  private final Set<String> activeHookIds;
  private final Map<Class<?>, List<Object>> capabilities;
  private final List<CacheFilter> filters;
  private final List<Pattern> reservedFilterPatterns;

  HookSnapshot(
      Set<String> activeHookIds,
      Map<Class<?>, List<Object>> capabilities,
      List<CacheFilter> filters,
      List<Pattern> reservedFilterPatterns) {
    this.activeHookIds = Set.copyOf(activeHookIds);
    var copy = new LinkedHashMap<Class<?>, List<Object>>(capabilities.size());
    capabilities.forEach((k, v) -> copy.put(k, List.copyOf(v)));
    this.capabilities = Map.copyOf(copy);
    this.filters = List.copyOf(filters);
    this.reservedFilterPatterns = List.copyOf(reservedFilterPatterns);
  }

  static HookSnapshot empty(List<Pattern> reservedFilterPatterns) {
    return new HookSnapshot(Set.of(), Map.of(), List.of(), reservedFilterPatterns);
  }

  boolean isActive(String hookId) {
    return activeHookIds.contains(hookId);
  }

  Set<String> activeHookIds() {
    return activeHookIds;
  }

  @SuppressWarnings("unchecked")
  <T> List<T> providers(Class<T> capabilityType) {
    var list = capabilities.get(capabilityType);
    if (list == null || list.isEmpty()) return List.of();
    return (List<T>) list;
  }

  <T> Optional<T> firstProvider(Class<T> capabilityType) {
    var list = providers(capabilityType);
    return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
  }

  List<CacheFilter> filters() {
    return filters;
  }

  List<Pattern> reservedFilterPatterns() {
    return reservedFilterPatterns;
  }
}

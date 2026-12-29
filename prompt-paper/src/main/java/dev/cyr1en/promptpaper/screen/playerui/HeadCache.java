package dev.cyr1en.promptpaper.screen.playerui;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import dev.cyr1en.promptpaper.CommandPrompter;
import dev.cyr1en.promptpaper.config.PromptConfig;
import dev.cyr1en.promptpaper.hook.FilterKey;
import dev.cyr1en.promptpaper.util.PapiTextUtil;
import dev.cyr1en.promptpaper.util.Scheduler;
import dev.cyr1en.promptui.ComponentUtil;
import dev.cyr1en.promptui.ItemModelUtil;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Maintains a bounded LRU cache of player-head {@link ItemStack}s used by {@link PlayerUIScreen}
 * for tab-completion buttons.
 *
 * <p>The cache is a memoization layer only, never the display source: the player list shown by
 * {@link PlayerUIScreen} is derived fresh from Bukkit, so the cache bound ({@code
 * PlayerUI.Cache-Size}, {@code <= 0} meaning unbounded) only limits how many heads are kept in
 * memory (2.x parity). The most-recently-used entries survive eviction, and an evicted entry is
 * simply recomputed on the next access.
 */
public class HeadCache implements Listener {

  private static final Pattern SKIN = Pattern.compile("[A-Za-z0-9_-]{1,64}");
  private static final Pattern SEPARATORS = Pattern.compile("[;\\s]*");
  private static final Pattern UNFINISHED_SERVER = Pattern.compile("srv[^;]*$");

  /** How many warnings are remembered. Players can type any number of filters that do not exist. */
  private static final int WARNINGS = 200;

  private final CommandPrompter plugin;
  private final Scheduler scheduler;
  private final NamespacedKey ownerKey;
  // Compound operations hold the map's own lock (synchronized (cache)), but not while a head is
  // built: a placeholder of another plugin may take long, and on Folia every region needs the lock.
  private final Map<UUID, CachedHead> cache;
  // How often heads were dropped from the cache; guarded by the cache lock.
  private int drops;
  // The config the cached heads were built with; guarded by the cache lock. A reload publishes a
  // new PromptConfig, and heads built with the old name format or model data are dropped.
  private PromptConfig cachedWith;
  private final List<CacheFilter> filters;
  // What the console was warned about last, since the last reload; guarded by the cache lock.
  private final Set<String> warned =
      Collections.newSetFromMap(
          new LinkedHashMap<>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
              return size() > WARNINGS;
            }
          });

  /**
   * A built head plus what it was built from: the textures key ({@code null} for a head built
   * without textures) and the name text before placeholder expansion. All live in one value, so
   * there is no second structure to keep in sync. The item never leaves the cache, only copies do,
   * so its name is always the one made from {@code nameText}.
   */
  private record CachedHead(ItemStack item, String textures, String nameText) {

    /**
     * Returns whether naming the head from {@code text} now would give the name it already has.
     * That needs the same text, and a text that expansion cannot change: a provider only replaces
     * {@code %} tokens, and a display text over the length limit is cut only while a provider is
     * active.
     */
    boolean isNamedFrom(String text) {
      return text.equals(nameText)
          && text.indexOf('%') < 0
          && text.length() <= PapiTextUtil.MAX_DISPLAY_LENGTH;
    }
  }

  public HeadCache(CommandPrompter plugin, Scheduler scheduler) {
    this.plugin = plugin;
    this.scheduler = scheduler;
    this.cachedWith = plugin.getConfigLoader().getPromptConfig();
    this.ownerKey = new NamespacedKey(plugin, "head_owner");
    this.cache =
        Collections.synchronizedMap(
            new LinkedHashMap<UUID, CachedHead>(16, 0.75f, true) {
              @Override
              protected boolean removeEldestEntry(Map.Entry<UUID, CachedHead> eldest) {
                int max = cachedWith.cacheSize();
                return max > 0 && size() > max;
              }
            });
    this.filters = new ArrayList<>();
  }

  /**
   * Registers the built-in player-list filters (world, radial, self, permission, network, server).
   * Hook-contributed filters and reserved unavailable-hook patterns are resolved dynamically from
   * {@code plugin.hooks()}.
   */
  public void registerBuiltInFilters() {
    registerFilter(new CacheFilter.WorldFilter());
    registerFilter(new CacheFilter.RadialFilter());
    registerFilter(new CacheFilter.SelfFilter());
    registerFilter(new CacheFilter.PermissionFilter());
    registerFilter(new CacheFilter.NetworkFilter());
    registerFilter(new CacheFilter.ServerFilter());
  }

  public void registerFilter(CacheFilter filter) {
    if (filter != null && !filters.contains(filter)) filters.add(filter);
  }

  public List<CacheFilter> getFilters() {
    var combined = new ArrayList<>(filters);
    for (var hookFilter : activeHookFilters()) {
      if (!combined.contains(hookFilter)) combined.add(hookFilter);
    }
    return List.copyOf(combined);
  }

  /**
   * Parses a combined filter key (e.g. {@code r10s}) into the ordered list of {@link CacheFilter}
   * instances it encodes.
   *
   * <p>The input is consumed deterministically from cursor 0. At each cursor position every
   * registered filter is tried with its regex anchored at the cursor ({@code matcher.region(cursor,
   * key.length())} + {@code matcher.lookingAt()}); the longest match wins, with ties going to the
   * earliest registered filter — this prevents short keys (e.g. {@code w}) from shadowing longer
   * integration keys (e.g. {@code wgrm...;}). Each matched token is reconstructed via {@link
   * CacheFilter#reConstruct(String)} on the exact matched substring so hooks can extract their
   * parameters.
   *
   * <p>A key reserved by an optional hook whose filter is not registered (the hook's plugin is
   * absent) is consumed as one token and becomes a filter that matches nobody, with a warning, so
   * the picker is empty instead of restricted by unrelated built-in filters.
   *
   * <p>If no filter matches at a cursor position, the entire unrecognized span is skipped
   * (advancing until a position matches or the input ends), one debug line is logged with the
   * skipped substring, and parsing continues. Returns {@link List#of()} for null/blank input and
   * never returns null.
   */
  public List<CacheFilter> extractFilters(String filterKey) {
    var result = new ArrayList<CacheFilter>();
    for (var part : readFilter(filterKey)) {
      if (part.filter() == null) {
        plugin
            .getPluginLogger()
            .debug("PlayerUI skipping unrecognized filter token: '" + part.text() + "'");
        continue;
      }
      if (part.filter() instanceof UnavailableHookFilter) {
        warnOnce(
            "missing " + part.text(),
            "PlayerUI filter '"
                + part.text()
                + "' needs a plugin that is not installed or not hooked; it matches no players");
      }
      result.add(part.filter());
    }
    return result;
  }

  /**
   * One part of a filter.
   *
   * @param text the part as written
   * @param filter what it means, or null if nothing on this server knows it
   */
  record FilterPart(String text, CacheFilter filter) {

    /** Whether nobody can match it here, because it is unknown or its plugin is missing. */
    boolean unusable() {
      return filter == null || filter instanceof UnavailableHookFilter;
    }

    /** Whether it would name a server if it ended with a {@code ;}. */
    boolean unfinishedServer() {
      return filter == null && UNFINISHED_SERVER.matcher(text).matches();
    }
  }

  /**
   * Warns the console, unless it was already warned about the same thing since the last reload. It
   * is again after {@value #WARNINGS} other things.
   */
  public void warnOnce(String about, String warning) {
    synchronized (cache) {
      forgetOldConfig();
      if (!warned.add(about)) return;
    }
    plugin.getPluginLogger().warn(warning);
  }

  /**
   * Splits a filter as {@link #extractFilters} does, but logs nothing and keeps what is unknown. A
   * {@code ;} or space that belongs to no part only separates them and is left out. The name of a
   * server without its {@code ;} is one unknown part, although its letters could be filters.
   */
  List<FilterPart> readFilter(String filterKey) {
    if (filterKey == null || filterKey.isBlank()) return List.of();
    var result = new ArrayList<FilterPart>();
    int cursor = 0;
    while (cursor < filterKey.length()) {
      if (UNFINISHED_SERVER.matcher(filterKey).region(cursor, filterKey.length()).lookingAt()) {
        result.add(new FilterPart(filterKey.substring(cursor), null));
        break;
      }
      var match = longestMatchAt(filterKey, cursor);
      if (match == null) {
        int skipStart = cursor;
        do {
          cursor++;
        } while (cursor < filterKey.length() && longestMatchAt(filterKey, cursor) == null);
        var skipped = filterKey.substring(skipStart, cursor);
        if (!SEPARATORS.matcher(skipped).matches()) result.add(new FilterPart(skipped, null));
        continue;
      }
      var token = filterKey.substring(cursor, match.end());
      result.add(new FilterPart(token, match.filter().reConstruct(token)));
      cursor = match.end();
    }
    return result;
  }

  private record TokenMatch(CacheFilter filter, int end) {}

  /**
   * Returns the registered filter whose regex matches anchored at {@code pos} with the largest
   * match end, or null if none match. Ties keep the earliest registered filter because iteration
   * order is registration order and a candidate only replaces the best when it is strictly longer.
   */
  private TokenMatch longestMatchAt(String key, int pos) {
    TokenMatch best = null;
    for (CacheFilter filter : filters) {
      var matcher = filter.getRegexKey().matcher(key);
      matcher.region(pos, key.length());
      if (matcher.lookingAt() && (best == null || matcher.end() > best.end())) {
        best = new TokenMatch(filter, matcher.end());
      }
    }
    for (CacheFilter filter : activeHookFilters()) {
      var matcher = filter.getRegexKey().matcher(key);
      matcher.region(pos, key.length());
      if (matcher.lookingAt() && (best == null || matcher.end() > best.end())) {
        best = new TokenMatch(filter, matcher.end());
      }
    }
    // A registered filter wins over a reserved key of the same length.
    for (var reserved : reservedHookFilters()) {
      var matcher = reserved.pattern().matcher(key);
      matcher.region(pos, key.length());
      if (matcher.lookingAt() && (best == null || matcher.end() > best.end())) {
        best = new TokenMatch(new UnavailableHookFilter(reserved), matcher.end());
      }
    }
    return best;
  }

  private List<CacheFilter> activeHookFilters() {
    var hooks = plugin.hooks();
    return hooks != null ? hooks.filters().activeFilters() : List.of();
  }

  private List<FilterKey> reservedHookFilters() {
    var hooks = plugin.hooks();
    return hooks != null ? hooks.filters().reservedFilters() : List.of();
  }

  /** Stands in for a hook filter whose plugin is absent: it matches no player. */
  private static final class UnavailableHookFilter extends CacheFilter {
    private final FilterKey key;

    UnavailableHookFilter(FilterKey key) {
      super(key.pattern(), "UnavailableHook");
      this.key = key;
    }

    @Override
    public CacheFilter reConstruct(String promptKey) {
      return this;
    }

    @Override
    public boolean onlyHere() {
      return key.onlyHere();
    }

    @Override
    public Predicate<Player> matcher(Viewer viewer) {
      return player -> false;
    }
  }

  /**
   * Returns a copy of the cached {@link Material#PLAYER_HEAD} for the given player, creating and
   * styling it on cache miss. Its name uses {@code PlayerUI.Skull-Name-Format}, with placeholders
   * as they were when the head was built. The caller may change the copy.
   *
   * <p>Vanished players always return {@link Optional#empty()} without caching, so no path
   * (filtered or unfiltered) can reveal them and no stale empty entry survives after the player
   * unvanishes.
   */
  public Optional<ItemStack> getHeadFor(Player player) {
    var cached = cachedHeadFor(player);
    return cached != null ? Optional.of(cached.item().clone()) : Optional.empty();
  }

  /**
   * Returns the head from {@link #getHeadFor(Player)} named in the given format, with placeholders
   * as they are now. The caller may change the returned copy.
   *
   * <p>A name that differs from the cached one is written to the copy only. The cached head keeps
   * the configured format, so pickers with different filter formats do not undo each other's names.
   */
  public Optional<ItemStack> getHeadFor(Player player, String format) {
    var cached = cachedHeadFor(player);
    if (cached == null) return Optional.empty();
    var head = cached.item().clone();
    var nameText = formatName(format, player.getName());
    if (!cached.isNamedFrom(nameText)) {
      var meta = head.getItemMeta();
      if (meta != null) {
        meta.displayName(displayName(player, nameText));
        head.setItemMeta(meta);
      }
    }
    return Optional.of(head);
  }

  /**
   * Returns a head with the plain name of a player whose own thread is busy: the one that was built
   * last, or else one without their skin. Any thread may ask.
   */
  Optional<ItemStack> getLastHeadOf(Player player) {
    if (isVanished(player)) return Optional.empty();
    CachedHead last;
    synchronized (cache) {
      forgetOldConfig();
      last = cache.get(player.getUniqueId());
    }
    var name = player.getName();
    var shownName = Component.text(name).decoration(TextDecoration.ITALIC, false);
    if (last == null) return Optional.of(remoteHead(player.getUniqueId(), name, "", shownName));
    var head = last.item().clone();
    head.editMeta(meta -> meta.displayName(shownName));
    return Optional.of(head);
  }

  /**
   * Returns the text that {@link #getHeadFor(Player, String)} would name the head with, without
   * building a head.
   */
  public String shownName(Player player, String format) {
    return PlainTextComponentSerializer.plainText()
        .serialize(displayName(player, formatName(format, player.getName())));
  }

  /** Returns the player's cache entry, built on a miss, or null if they are vanished or offline. */
  private CachedHead cachedHeadFor(Player player) {
    if (isVanished(player)) return null;
    var uuid = player.getUniqueId();
    var liveTextures = texturesOf(player.getPlayerProfile());
    int dropsBefore;
    synchronized (cache) {
      forgetOldConfig();
      // A head built from other textures (none yet, or a skin changed mid-session, e.g. by a skin
      // plugin after join) is rebuilt. Every other cached head is reused as-is.
      var cached = cache.get(uuid);
      if (cached != null && Objects.equals(cached.textures(), liveTextures)) return cached;
      dropsBefore = drops;
    }
    var head = createHead(player, liveTextures);
    synchronized (cache) {
      forgetOldConfig();
      // The player may have left or the settings may have changed while the head was built.
      if (head != null && drops == dropsBefore) cache.put(uuid, head);
    }
    return head;
  }

  /** Starts over when a reload has published a new config. Call with the cache lock held. */
  private void forgetOldConfig() {
    var current = plugin.getConfigLoader().getPromptConfig();
    if (current == cachedWith) return;
    cachedWith = current;
    reBuildCache();
    warned.clear();
  }

  /**
   * Returns the name of the player a head from this cache belongs to, or null if the item is not
   * such a head. The name is stored on the item itself, so heads without an owning profile can
   * still be identified.
   */
  public String getOwnerName(ItemStack head) {
    if (head == null) return null;
    var meta = head.getItemMeta();
    if (meta == null) return null;
    var name = meta.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
    if (name != null) return name;
    if (meta instanceof SkullMeta skull && skull.getOwningPlayer() != null) {
      return skull.getOwningPlayer().getName();
    }
    return null;
  }

  /**
   * Builds the head for an online player, or returns null (nothing is cached) if the player is
   * offline.
   *
   * <p>A skull whose profile has no skin and no cape makes the server call {@link
   * PlayerProfile#update()}, an uncached Mojang profile request that can never succeed for
   * non-Mojang UUIDs (such as offline-mode version 3 UUIDs). So a textured player gets their live
   * profile, an untextured player with a non-version-4 UUID gets a plain head, and only untextured
   * version 4 (Mojang) UUIDs keep the lookup-based {@link SkullMeta#setOwningPlayer} fallback. The
   * player name is written to the item's persistent data so plain heads stay selectable.
   */
  private CachedHead createHead(Player player, String textures) {
    if (!Bukkit.getOnlinePlayers().contains(player)) return null;
    var promptConfig = plugin.getConfigLoader().getPromptConfig();
    var nameText = formatName(promptConfig.skullNameFormat(), player.getName());
    var skull = new ItemStack(Material.PLAYER_HEAD);
    var meta = (SkullMeta) Bukkit.getItemFactory().getItemMeta(Material.PLAYER_HEAD);
    if (meta != null) {
      if (textures != null) {
        meta.setPlayerProfile(player.getPlayerProfile());
      } else if (player.getUniqueId().version() == 4) {
        meta.setOwningPlayer(player);
      }
      style(meta, player.getName(), displayName(player, nameText));
      skull.setItemMeta(meta);
    }
    return new CachedHead(skull, textures, nameText);
  }

  /**
   * Makes a head for a player who may be on another server. It is not kept, because nothing here
   * hears of it when that player changes their skin or leaves.
   *
   * @param skin the last part of the skin's address on Mojang's texture server. Without one the
   *     head stays plain, so that this server does not look the profile up.
   */
  ItemStack remoteHead(UUID id, String name, String skin, Component shownName) {
    var skull = new ItemStack(Material.PLAYER_HEAD);
    skull.editMeta(
        SkullMeta.class,
        meta -> {
          if (SKIN.matcher(skin).matches()) {
            // Without the name: one with the prefix of a Bedrock player can be too long for it.
            var profile = Bukkit.createProfile(id);
            profile.setProperty(textures(skin));
            meta.setPlayerProfile(profile);
          }
          style(meta, name, shownName);
        });
    return skull;
  }

  /**
   * The skin as a profile carries it. {@code PlayerTextures} does not work for somebody who is
   * here: their profile has this skin already, and Paper removes one that is set again unchanged.
   */
  private static ProfileProperty textures(String skin) {
    var address = "http://textures.minecraft.net/texture/" + skin;
    var json = "{\"textures\":{\"SKIN\":{\"url\":\"" + address + "\"}}}";
    var encoded = Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    return new ProfileProperty("textures", encoded);
  }

  /** Gives a head its name, its owner and the looks from the settings. */
  private void style(SkullMeta meta, String owner, Component shownName) {
    var promptConfig = plugin.getConfigLoader().getPromptConfig();
    meta.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, owner);
    meta.displayName(shownName);
    if (promptConfig.skullCustomModelData() != 0) {
      applyCustomModelData(meta, promptConfig.skullCustomModelData());
    }
    ItemModelUtil.apply(
        meta,
        promptConfig.skullItemModel(),
        "PlayerUI.Skull-Item-Model",
        msg -> {
          if (plugin.getPluginLogger() != null) plugin.getPluginLogger().warn(msg);
        });
  }

  /** Expands the placeholders in a formatted name for the head's owner and parses the result. */
  private Component displayName(Player owner, String nameText) {
    return ComponentUtil.mini("<!italic>" + PapiTextUtil.expandForPlayer(plugin, owner, nameText));
  }

  /** Substitutes the owner name and escaped percents while preserving PlaceholderAPI tokens. */
  public static String formatName(String format, String name) {
    var result = new StringBuilder(format.length());
    for (int i = 0; i < format.length(); i++) {
      char current = format.charAt(i);
      if (current != '%' || i + 1 == format.length()) {
        result.append(current);
        continue;
      }
      int tokenEnd = papiTokenEnd(format, i);
      if (tokenEnd > 0) {
        result.append(format, i, tokenEnd + 1);
        i = tokenEnd;
      } else {
        switch (format.charAt(i + 1)) {
          case 's' -> {
            result.append(name);
            i++;
          }
          case '%' -> {
            result.append('%');
            i++;
          }
          default -> result.append(current);
        }
      }
    }
    return result.toString();
  }

  /**
   * Returns the index of the closing {@code %} when {@code format} starts a PlaceholderAPI token
   * ({@code %<identifier>_<params>%}) at {@code open}, or {@code -1} otherwise. Requiring an
   * identifier + underscore + non-empty params keeps format directives like {@code
   * %s-%player_health%}, {@code %s-%%}, and {@code %s_%player_health%} from being mistaken for a
   * single placeholder token while preserving complete tokens such as {@code %s_rank%}.
   */
  private static int papiTokenEnd(String format, int open) {
    int n = format.length();
    int i = open + 1;
    if (i >= n || !isAsciiAlphaNum(format.charAt(i))) return -1;
    while (i < n && (isAsciiAlphaNum(format.charAt(i)) || format.charAt(i) == '-')) i++;
    if (i >= n || format.charAt(i) != '_') return -1;
    int idLen = i - (open + 1);
    if (idLen == 0 || format.charAt(i - 1) == '-') return -1;
    int paramsStart = i + 1;
    int end = paramsStart;
    while (end < n && isPapiParamChar(format.charAt(end))) end++;
    if (end == paramsStart || end >= n || format.charAt(end) != '%') return -1;
    return end;
  }

  private static boolean isAsciiAlphaNum(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
  }

  private static boolean isPapiParamChar(char c) {
    return isAsciiAlphaNum(c) || c == '_' || c == '.' || c == ':' || c == '-';
  }

  /**
   * Returns the profile's skin and cape URLs as one key, or null if it has neither (the same check
   * the server makes before looking a skull profile up).
   */
  private static String texturesOf(PlayerProfile profile) {
    if (profile == null) return null;
    var textures = profile.getTextures();
    if (textures.isEmpty()) return null;
    return textures.getSkin() + "|" + textures.getCape();
  }

  @SuppressWarnings("deprecation")
  private void applyCustomModelData(SkullMeta meta, int cmData) {
    try {
      var cmd = meta.getCustomModelDataComponent();
      cmd.setFloats(List.of((float) cmData));
      meta.setCustomModelDataComponent(cmd);
    } catch (NoSuchMethodError e) {
      meta.setCustomModelData(cmData);
    }
  }

  public void invalidate(Player player) {
    synchronized (cache) {
      cache.remove(player.getUniqueId());
      drops++;
    }
  }

  /**
   * Returns copies of all cached heads, excluding entries whose owner is offline or has vanished
   * after being cached. The caller may change them.
   */
  public List<ItemStack> getHeads() {
    List<Map.Entry<UUID, CachedHead>> entries;
    synchronized (cache) {
      forgetOldConfig();
      entries = cache.entrySet().stream().map(e -> Map.entry(e.getKey(), e.getValue())).toList();
    }
    return entries.stream()
        .filter(
            entry -> {
              var cachedPlayer = Bukkit.getPlayer(entry.getKey());
              return cachedPlayer != null && !isVanished(cachedPlayer);
            })
        .map(entry -> entry.getValue().item().clone())
        .toList();
  }

  /** Returns copies of all cached heads sorted alphabetically by display name. */
  public List<ItemStack> getHeadsSorted() {
    var list = new ArrayList<>(getHeads());
    var serializer = PlainTextComponentSerializer.plainText();
    list.sort(
        (s1, s2) -> {
          var d1 = s1.getItemMeta() != null ? s1.getItemMeta().displayName() : null;
          var d2 = s2.getItemMeta() != null ? s2.getItemMeta().displayName() : null;
          var n1 = d1 != null ? serializer.serialize(d1) : "";
          var n2 = d2 != null ? serializer.serialize(d2) : "";
          return n1.compareToIgnoreCase(n2);
        });
    return list;
  }

  public int size() {
    return cache.size();
  }

  /**
   * Rebuilds the cache from currently online non-vanished players, then executes the callback.
   * Processing is batched across ticks to avoid blocking the server thread.
   */
  public void buildCache(Runnable callback) {
    reBuildCache();
    var players = new ArrayList<Player>(Bukkit.getOnlinePlayers());
    players.removeIf(this::isVanished);
    processBatch(players, 0, callback, new AtomicBoolean());
  }

  private static final int BATCH_SIZE = 25;

  private void processBatch(
      List<Player> players, int start, Runnable callback, AtomicBoolean callbackCompleted) {
    int end = Math.min(start + BATCH_SIZE, players.size());
    if (start >= end) {
      if (callbackCompleted.compareAndSet(false, true)) callback.run();
      return;
    }
    var remaining = new AtomicInteger(end - start);
    for (int i = start; i < end; i++) {
      Player p = players.get(i);
      var playerCompleted = new AtomicBoolean();
      Runnable completePlayer =
          () -> {
            if (playerCompleted.compareAndSet(false, true) && remaining.decrementAndGet() == 0) {
              continueBatch(players, end, callback, callbackCompleted);
            }
          };
      try {
        var task =
            p.getScheduler()
                .run(
                    plugin,
                    scheduledTask -> {
                      try {
                        getHeadFor(p);
                      } finally {
                        completePlayer.run();
                      }
                    },
                    completePlayer);
        if (task == null) completePlayer.run();
      } catch (Throwable t) {
        completePlayer.run();
      }
    }
  }

  private void continueBatch(
      List<Player> players, int end, Runnable callback, AtomicBoolean callbackCompleted) {
    if (end < players.size()) {
      try {
        scheduler.runLater(() -> processBatch(players, end, callback, callbackCompleted), 1);
      } catch (Throwable t) {
        if (callbackCompleted.compareAndSet(false, true)) callback.run();
      }
    } else {
      if (callbackCompleted.compareAndSet(false, true)) callback.run();
    }
  }

  public void reBuildCache() {
    synchronized (cache) {
      cache.clear();
      drops++;
    }
  }

  @EventHandler
  public void onPlayerJoin(PlayerJoinEvent event) {
    // Use PlayerJoinEvent so player is in online players list when cache updates.
    var player = event.getPlayer();
    var vanished = isVanished(player);
    plugin
        .getPluginLogger()
        .debug(
            "Player join: name="
                + player.getName()
                + " vanished="
                + vanished
                + " cacheDelay="
                + plugin.getConfigLoader().getPromptConfig().cacheDelay());
    if (vanished) return;
    var delay = plugin.getConfigLoader().getPromptConfig().cacheDelay();
    if (delay > 0) {
      try {
        var task =
            player
                .getScheduler()
                .runDelayed(plugin, scheduledTask -> getHeadFor(player), null, delay);
        if (task == null) {
          plugin
              .getPluginLogger()
              .debug("Head-cache join task retired for " + player.getUniqueId());
        }
      } catch (Exception e) {
        plugin
            .getPluginLogger()
            .debug(
                "Unable to schedule head-cache join task for "
                    + player.getUniqueId()
                    + ": "
                    + e.getMessage());
      }
    } else {
      getHeadFor(player);
    }
  }

  @EventHandler
  public void onPlayerQuit(PlayerQuitEvent event) {
    var player = event.getPlayer();
    plugin.getPluginLogger().debug("Player quit, removing from head cache: " + player.getName());
    invalidate(player);
  }

  /** Returns true if the given player is hidden by any active vanish plugin. */
  public boolean isVanished(Player player) {
    var hooks = plugin.hooks();
    return hooks != null && hooks.vanish().isVanished(player);
  }
}

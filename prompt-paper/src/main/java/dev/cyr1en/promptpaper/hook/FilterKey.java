package dev.cyr1en.promptpaper.hook;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Pure-JDK metadata for a hook-contributed player filter token. Declared once on a hook's {@link
 * HookDescriptor} so both {@code HeadCache}'s unavailable-key reservation and the live filter share
 * the exact same regex pattern and config key without loading optional plugin classes.
 */
public sealed interface FilterKey permits FilterKey.Simple, FilterKey.Parameterized {

  Pattern pattern();

  String configKey();

  /** Whether it depends on where the viewer stands, so it can only match players of this server. */
  boolean onlyHere();

  /**
   * Parameterless filter key such as {@code tt}, {@code tn}, {@code ht}, {@code lpo}, {@code wgr}.
   */
  record Simple(Pattern pattern, String configKey, boolean onlyHere) implements FilterKey {
    public Simple {
      Objects.requireNonNull(pattern, "pattern");
      Objects.requireNonNull(configKey, "configKey");
    }
  }

  /**
   * Parameterized filter key with capture group 1 extracting the parameter, such as {@code
   * lpg([^;\s]+);} or {@code wgrm([^;\s]+);}.
   */
  record Parameterized(Pattern pattern, String configKey) implements FilterKey {
    public Parameterized {
      Objects.requireNonNull(pattern, "pattern");
      Objects.requireNonNull(configKey, "configKey");
    }

    @Override
    public boolean onlyHere() {
      return false;
    }
  }

  static Simple simple(String regex, String configKey) {
    return new Simple(Pattern.compile(regex), configKey, false);
  }

  /** A key that depends on where the viewer stands. */
  static Simple onlyHere(String regex, String configKey) {
    return new Simple(Pattern.compile(regex), configKey, true);
  }

  static Parameterized parameterized(String regex, String configKey) {
    return new Parameterized(Pattern.compile(regex), configKey);
  }
}

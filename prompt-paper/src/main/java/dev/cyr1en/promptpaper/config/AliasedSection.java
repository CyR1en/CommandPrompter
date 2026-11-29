package dev.cyr1en.promptpaper.config;

import dev.cyr1en.promptcore.config.YamlDocument;
import java.util.Set;

public interface AliasedSection {

  YamlDocument rawConfig();

  /**
   * Returns {@code query} from the one subsection of {@code section} whose {@code key} equals
   * {@code keyVal}, or an empty string. Values are never combined from different subsections.
   */
  default String getInputValidationValue(String section, String key, String keyVal, String query) {
    var raw = rawConfig();
    Set<String> validations = raw.getKeys(section);
    for (var k : validations) {
      // k comes from the file and may contain a dot; key and query are fixed field names.
      String subPath = YamlDocument.path(section, k);
      if (!raw.getKeys(subPath).contains(key)) continue;
      if (keyVal.equals(raw.getString(subPath + "." + key))) {
        return asserted(raw, subPath, key, keyVal, query);
      }
    }
    return "";
  }

  default String asserted(
      YamlDocument doc, String basePath, String key, String keyVal, String query) {
    Set<String> keys = doc.getKeys(basePath);
    if (!keys.contains("Alias")) return "";
    var cfgAlias = doc.getString(basePath + "." + key);
    cfgAlias = cfgAlias != null ? cfgAlias : "";
    if (cfgAlias.equals(keyVal)) {
      var regex = doc.getString(basePath + "." + query);
      return regex != null ? regex : "";
    }
    return "";
  }
}

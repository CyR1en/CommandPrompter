package dev.cyr1en.promptcore.config;

import dev.cyr1en.promptcore.config.annotations.field.ConfigNode;
import dev.cyr1en.promptcore.config.annotations.field.IntegerConstraint;
import dev.cyr1en.promptcore.config.annotations.field.Match;
import dev.cyr1en.promptcore.config.annotations.field.NodeComment;
import dev.cyr1en.promptcore.config.annotations.field.NodeDefault;
import dev.cyr1en.promptcore.config.annotations.field.NodeName;
import dev.cyr1en.promptcore.config.annotations.type.ConfigHeader;
import dev.cyr1en.promptcore.config.annotations.type.ConfigPath;
import dev.cyr1en.promptcore.config.annotations.type.Configuration;
import dev.cyr1en.promptcore.config.annotations.type.SectionComment;
import dev.cyr1en.promptcore.config.annotations.type.SectionComments;
import dev.cyr1en.promptcore.config.handlers.ConfigTypeHandlerFactory;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

public class RecordConfigLoader {

  private final File dataFolder;
  private final Consumer<String> warnings;

  public RecordConfigLoader(File dataFolder) {
    this(dataFolder, warning -> {});
  }

  /**
   * Creates a loader that reports problems that do not stop a load, such as an {@link
   * IntegerConstraint} value clamped into range, to {@code warnings}. A warning is reported on
   * every load that reads the value, whether or not the file is rewritten.
   */
  public RecordConfigLoader(File dataFolder, Consumer<String> warnings) {
    this.dataFolder = dataFolder;
    this.warnings = Objects.requireNonNull(warnings, "warnings");
  }

  /**
   * Loads a record from its file, adding the defaults of nodes the file does not have.
   *
   * @param sections builds the record's first component from the document, once the defaults are in
   *     it. The record's other components are the values of its nodes. What this throws rejects the
   *     file, which is then left as it was.
   */
  public <T> T getConfig(Class<T> configClass, Function<YamlDocument, ?> sections) {
    if (configClass.getAnnotation(Configuration.class) == null)
      throw new IllegalArgumentException(
          "Class " + configClass.getSimpleName() + " is missing @Configuration annotation");

    var pathAnnotation = configClass.getAnnotation(ConfigPath.class);
    var filePath =
        pathAnnotation == null ? configClass.getSimpleName() + ".yml" : pathAnnotation.value();
    if (!filePath.endsWith(".yml")) filePath += ".yml";

    File file = new File(dataFolder, filePath);
    SnakeYamlDocument config = new SnakeYamlDocument(file);

    var headerAnnotation = configClass.getAnnotation(ConfigHeader.class);
    var header =
        headerAnnotation == null
            ? new String[] {configClass.getSimpleName(), "Configuration"}
            : headerAnnotation.value();

    var configValues = new ArrayList<>();

    for (Field field : configClass.getDeclaredFields()) {
      if (field.getAnnotation(ConfigNode.class) == null) continue;

      var nameAnnotation = field.getAnnotation(NodeName.class);
      String nodeName = nameAnnotation != null ? nameAnnotation.value() : field.getName();

      var handler = ConfigTypeHandlerFactory.getHandler(field.getType());

      if (config.get(nodeName) == null) {
        var defaultAnnotation = field.getAnnotation(NodeDefault.class);
        var nodeDefault = defaultAnnotation != null ? handler.getDefault(field) : null;

        var commentAnnotation = field.getAnnotation(NodeComment.class);
        var nodeComment = commentAnnotation != null ? commentAnnotation.value() : new String[] {};

        if (nodeDefault != null) {
          handler.setValue(config, nodeName, nodeDefault, nodeComment);
        }
      } else {
        var commentAnnotation = field.getAnnotation(NodeComment.class);
        if (commentAnnotation != null) {
          config.set(nodeName, config.get(nodeName), commentAnnotation.value());
        }
      }

      if (field.isAnnotationPresent(Match.class)) {
        var matchAnnotation = field.getAnnotation(Match.class);
        var regex = matchAnnotation.regex();
        final Pattern pattern;
        try {
          pattern = Pattern.compile(regex);
        } catch (RuntimeException e) {
          throw new ConfigurationException(
              "Invalid regex for configuration path '"
                  + nodeName
                  + "' in "
                  + file.getAbsolutePath()
                  + ": "
                  + regex,
              e);
        }
        String valStr = config.getString(nodeName);
        if (valStr != null) {
          var res = pattern.matcher(valStr).matches();
          if (!res) {
            throw new IllegalArgumentException(
                "Configured value for '"
                    + nodeName
                    + "' does not match required pattern: "
                    + regex
                    + " (got: "
                    + valStr
                    + ")");
          }
        }
      }

      var value = handler.getValue(config, nodeName, field);
      warnIfClamped(filePath, config, nodeName, field, value);
      configValues.add(value);
    }

    var sectionComments = configClass.getAnnotation(SectionComments.class);
    if (sectionComments != null) {
      for (SectionComment sc : sectionComments.value()) {
        config.setComments(sc.path(), sc.comments());
      }
    }

    configValues.addFirst(sections.apply(config));

    try {
      var recordConfig =
          configClass.getDeclaredConstructors()[0].newInstance(configValues.toArray());
      @SuppressWarnings("unchecked")
      var out = (T) recordConfig;
      // Dump only after every value and the record constructor have validated successfully. A
      // malformed value therefore cannot cause a partially defaulted configuration to be saved.
      config.save(header);
      return out;
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof RuntimeException runtime) throw runtime;
      throw new RuntimeException(
          "Failed to instantiate config: " + configClass.getSimpleName(), e.getCause());
    } catch (InstantiationException | IllegalAccessException e) {
      throw new RuntimeException("Failed to instantiate config: " + configClass.getSimpleName(), e);
    }
  }

  /**
   * Reports an integer that {@link IntegerConstraint} moved into range. The clamped value is not
   * written back, so the file keeps the admin's value and the warning repeats on every load.
   */
  private void warnIfClamped(
      String filePath, SnakeYamlDocument config, String nodeName, Field field, Object value) {
    var constraint = field.getAnnotation(IntegerConstraint.class);
    if (constraint == null || !(value instanceof Integer used) || config.get(nodeName) == null) {
      return;
    }
    int written = config.getInt(nodeName);
    if (written == used) return;
    warnings.accept(
        filePath
            + ": '"
            + nodeName
            + "' is "
            + written
            + ", outside the allowed range "
            + constraint.min()
            + " to "
            + constraint.max()
            + "; using "
            + used
            + ".");
  }

  /**
   * Returns how many integers in a document lie outside the range their {@link IntegerConstraint}
   * allows. The record holds the clamped value of each.
   */
  public static int clampedValues(YamlDocument document, Class<?> configClass) {
    int count = 0;
    for (var field : configClass.getDeclaredFields()) {
      var range = field.getAnnotation(IntegerConstraint.class);
      if (range == null) continue;
      var name = field.getAnnotation(NodeName.class);
      var path = name == null ? field.getName() : name.value();
      if (document.get(path) == null) continue;
      int raw = document.getInt(path);
      if (raw < range.min() || raw > range.max()) count++;
    }
    return count;
  }

  /** Reads the record from its file again, as {@link #getConfig} does. */
  public <T> T reload(Class<T> configClass, Function<YamlDocument, ?> sections) {
    return getConfig(configClass, sections);
  }
}

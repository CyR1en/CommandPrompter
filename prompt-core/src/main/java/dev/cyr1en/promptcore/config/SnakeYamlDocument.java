package dev.cyr1en.promptcore.config;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.comments.CommentLine;
import org.yaml.snakeyaml.comments.CommentType;
import org.yaml.snakeyaml.composer.Composer;
import org.yaml.snakeyaml.constructor.Constructor;
import org.yaml.snakeyaml.constructor.DuplicateKeyException;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.parser.ParserImpl;
import org.yaml.snakeyaml.reader.StreamReader;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;
import org.yaml.snakeyaml.serializer.AnchorGenerator;

public class SnakeYamlDocument implements YamlDocument {

  /** Tags SnakeYAML gives plain scalars that a text-valued setting reads by their spelling. */
  private static final Set<Tag> TYPED_SCALAR_TAGS = Set.of(Tag.BOOL, Tag.INT, Tag.FLOAT);

  /** Tags of plain mapping keys that are read as their spelling, since keys are always names. */
  private static final Set<Tag> TEXT_KEY_TAGS =
      Set.of(Tag.BOOL, Tag.INT, Tag.FLOAT, Tag.NULL, Tag.TIMESTAMP);

  private final File file;
  private final Map<String, Object> data;
  private final Map<String, String[]> commentsMap = new LinkedHashMap<>();
  private final Yaml yaml;

  /**
   * The file as SnakeYAML composed it, before any value was typed, or null when there is no file or
   * it could not be composed. It is never constructed, so aliases and merge keys are intact.
   */
  private final Node source;

  /** Keys in {@link #source} composed as text, with the tag YAML would have given them. */
  private final Map<Node, Tag> textKeys = new IdentityHashMap<>();

  /** Whether {@link #source} holds the file's comments, so a save can keep them. */
  private final boolean sourceHasComments;

  /** Whether the file existed when it was read. */
  private final boolean existed;

  /**
   * How many places in {@link #data} hold each map or list. A YAML alias makes several paths hold
   * the same Java map, which {@link #set} copies before writing so each path keeps its own value.
   */
  private final Map<Object, Integer> references = new IdentityHashMap<>();

  /** Whether {@link #data} contains itself through an alias. */
  private boolean recursive;

  /** Paths changed by {@link #set}; their values no longer come from {@link #source}. */
  private final Set<List<String>> changedPaths = new LinkedHashSet<>();

  public SnakeYamlDocument(File file) {
    if (file == null) throw new IllegalArgumentException("Configuration file must not be null");
    this.file = file;
    DumperOptions dumperOptions = new DumperOptions();
    dumperOptions.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
    dumperOptions.setIndent(2);
    LoaderOptions loaderOptions = loaderOptions(false);
    this.yaml =
        new Yaml(
            new Constructor(loaderOptions),
            new Representer(dumperOptions),
            dumperOptions,
            loaderOptions);

    this.existed = file.exists();
    if (!existed) {
      this.data = new LinkedHashMap<>();
      this.source = null;
      this.sourceHasComments = false;
      return;
    }

    final String text;
    try {
      text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
      Object loaded = loadData(text);
      if (loaded == null) {
        this.data = new LinkedHashMap<>();
      } else if (loaded instanceof Map<?, ?> map) {
        @SuppressWarnings("unchecked")
        Map<String, Object> cast = (Map<String, Object>) map;
        this.data = cast;
      } else {
        throw new ConfigurationException(
            "Configuration file "
                + file.getAbsolutePath()
                + " must contain a YAML mapping at the root, but found "
                + typeName(loaded));
      }
    } catch (ConfigurationException e) {
      throw e;
    } catch (DuplicateKeyException e) {
      throw new ConfigurationException(
          "Duplicate YAML key in configuration file " + file.getAbsolutePath() + ": " + e, e);
    } catch (MarkedYAMLException e) {
      throw new ConfigurationException(parseFailure(e), e);
    } catch (IOException | RuntimeException e) {
      throw new ConfigurationException(
          "Failed to read or parse configuration file " + file.getAbsolutePath() + ": " + e, e);
    }
    Node withComments = composeSource(text, true, textKeys);
    this.sourceHasComments = withComments != null;
    this.source = withComments != null ? withComments : composeSource(text, false, textKeys);
    countReferences(data, java.util.Collections.newSetFromMap(new IdentityHashMap<>()));
  }

  private void countReferences(Object value, Set<Object> ancestors) {
    if (!(value instanceof Map<?, ?>) && !(value instanceof List<?>)) return;
    if (ancestors.contains(value)) recursive = true;
    Integer seen = references.put(value, references.getOrDefault(value, 0) + 1);
    if (seen != null) return;
    ancestors.add(value);
    var children = value instanceof Map<?, ?> map ? map.values() : (List<?>) value;
    for (Object child : children) countReferences(child, ancestors);
    ancestors.remove(value);
  }

  private static LoaderOptions loaderOptions(boolean processComments) {
    LoaderOptions options = new LoaderOptions();
    options.setAllowDuplicateKeys(false);
    options.setProcessComments(processComments);
    return options;
  }

  /** Loads YAML text into plain Java values, as {@link Yaml#load} does, with text keys. */
  private static Object loadData(String text) {
    LoaderOptions options = loaderOptions(false);
    var constructor = new Constructor(options);
    constructor.setAllowDuplicateKeys(options.isAllowDuplicateKeys());
    constructor.setComposer(composer(text, options, null));
    return constructor.getSingleData(Object.class);
  }

  /**
   * Composes the source tree, for reading values by their spelling and for saving the file with its
   * comments. Only a convenience: the data is already loaded, so failure returns null.
   */
  private static Node composeSource(String text, boolean comments, Map<Node, Tag> textKeys) {
    textKeys.clear();
    try {
      return composer(text, loaderOptions(comments), textKeys).getSingleNode();
    } catch (RuntimeException e) {
      return null;
    }
  }

  private static Composer composer(String text, LoaderOptions options, Map<Node, Tag> textKeys) {
    return new TextKeyComposer(
        new ParserImpl(new StreamReader(new StringReader(text)), options), options, textKeys);
  }

  /**
   * Composes plain mapping keys such as {@code on}, {@code no} or {@code 1} as strings. YAML would
   * type them as booleans or numbers, but a configuration key is always a name.
   */
  private static final class TextKeyComposer extends Composer {
    private final Map<Node, Tag> textKeys;

    TextKeyComposer(ParserImpl parser, LoaderOptions options, Map<Node, Tag> textKeys) {
      super(parser, new Resolver(), options);
      this.textKeys = textKeys;
    }

    @Override
    protected Node composeKeyNode(MappingNode node) {
      Event event = parser.peekEvent();
      Node key = super.composeKeyNode(node);
      if (event instanceof ScalarEvent scalar
          && scalar.isPlain()
          && scalar.getImplicit().canOmitTagInPlainScalar()
          && key instanceof ScalarNode
          && TEXT_KEY_TAGS.contains(key.getTag())) {
        if (textKeys != null) textKeys.put(key, key.getTag());
        key.setTag(Tag.STR);
      }
      return key;
    }
  }

  /**
   * Describes a YAML syntax error on one line, with its location and reason, because operator
   * feedback shows only this message and not the exception's cause.
   */
  private String parseFailure(MarkedYAMLException e) {
    var message = new StringBuilder("Failed to parse configuration file ");
    message.append(file.getAbsolutePath());
    Mark problemMark = e.getProblemMark() != null ? e.getProblemMark() : e.getContextMark();
    if (problemMark != null) message.append(" at ").append(position(problemMark));
    message.append(": ");
    if (e.getContext() != null) {
      message.append(e.getContext());
      Mark contextMark = e.getContextMark();
      if (contextMark != null && contextMark != problemMark) {
        message.append(" (from ").append(position(contextMark)).append(')');
      }
      message.append(", ");
    }
    message.append(e.getProblem() != null ? e.getProblem().trim() : String.valueOf(e.getMessage()));
    return message.toString();
  }

  private static String position(Mark mark) {
    return "line " + (mark.getLine() + 1) + ", column " + (mark.getColumn() + 1);
  }

  @Override
  public Object get(String nodeName) {
    return getNested(nodeName);
  }

  @Override
  public String getString(String nodeName) {
    Object val = get(nodeName);
    if (val == null) return null;
    if (val instanceof CharSequence) return val.toString();
    if (val instanceof Number || val instanceof Boolean) {
      // SnakeYAML types plain scalars before the setting's type is known. A text setting reads
      // what the admin wrote, so `yes` stays "yes" and `007` stays "007".
      String text = sourceText(sourceNode(nodeName), val);
      return text != null ? text : String.valueOf(val);
    }
    throw valueError(nodeName, "a scalar string-compatible value", val);
  }

  @Override
  public int getInt(String nodeName) {
    Object val = get(nodeName);
    if (val == null) return 0;

    BigDecimal decimal;
    if (val instanceof String string) {
      try {
        // Integer configuration values use an integer spelling. In particular, do not silently
        // accept a fractional string and narrow it to an int.
        return Integer.parseInt(string);
      } catch (NumberFormatException e) {
        throw valueError(nodeName, "an integer", val, e);
      }
    } else if (val instanceof BigDecimal bigDecimal) {
      decimal = bigDecimal;
    } else if (val instanceof BigInteger bigInteger) {
      decimal = new BigDecimal(bigInteger);
    } else if (val instanceof Double || val instanceof Float) {
      double number = ((Number) val).doubleValue();
      if (!Double.isFinite(number)) {
        throw valueError(nodeName, "a finite integer", val);
      }
      decimal = sourceDecimal(nodeName, number);
    } else if (val instanceof Number number) {
      try {
        decimal = new BigDecimal(number.toString());
      } catch (NumberFormatException e) {
        throw valueError(nodeName, "an integer", val, e);
      }
    } else {
      throw valueError(nodeName, "an integer", val);
    }

    if (decimal.stripTrailingZeros().scale() > 0
        || decimal.compareTo(BigDecimal.valueOf(Integer.MIN_VALUE)) < 0
        || decimal.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) {
      throw valueError(nodeName, "a finite 32-bit integer", val);
    }
    return decimal.intValueExact();
  }

  @Override
  public double getDouble(String nodeName) {
    Object val = get(nodeName);
    if (val == null) return 0.0;

    final double result;
    if (val instanceof Number number) {
      result = number.doubleValue();
    } else if (val instanceof String string) {
      try {
        result = Double.parseDouble(string);
      } catch (NumberFormatException e) {
        throw valueError(nodeName, "a number", val, e);
      }
    } else {
      throw valueError(nodeName, "a number", val);
    }
    if (!Double.isFinite(result)) {
      throw valueError(nodeName, "a finite number", val);
    }
    return result;
  }

  @Override
  public boolean getBoolean(String nodeName) {
    Object val = get(nodeName);
    if (val instanceof Boolean) return (Boolean) val;
    if (val == null) return false;
    if (val instanceof String string
        && (string.equalsIgnoreCase("true") || string.equalsIgnoreCase("false"))) {
      return Boolean.parseBoolean(string);
    }
    throw valueError(nodeName, "the boolean literal true or false", val);
  }

  @Override
  public List<?> getList(String nodeName) {
    Object val = get(nodeName);
    if (val == null) return List.of();
    if (val instanceof List<?> list) {
      for (Object element : list) {
        if (element == null) {
          throw valueError(nodeName, "a list without null elements", list);
        }
      }
      return List.copyOf(list);
    }
    throw valueError(nodeName, "a YAML list", val);
  }

  @Override
  public List<?> getList(String nodeName, Class<?> elementType) {
    List<?> list = getList(nodeName);
    if (elementType != String.class) return list;
    List<Node> items =
        sourceNode(nodeName) instanceof SequenceNode sequence
                && sequence.getValue().size() == list.size()
            ? sequence.getValue()
            : null;
    if (items == null) return list;
    var elements = new java.util.ArrayList<Object>(list.size());
    for (int i = 0; i < list.size(); i++) {
      Object element = list.get(i);
      String text = sourceText(items.get(i), element);
      elements.add(text != null ? text : element);
    }
    return List.copyOf(elements);
  }

  @Override
  public Set<String> getKeys(String nodeName) {
    Object val = get(nodeName);
    if (val instanceof Map<?, ?> map) {
      var keys = new LinkedHashSet<String>();
      for (Object key : map.keySet()) {
        if (!(key instanceof String stringKey)) {
          throw valueError(nodeName, "a mapping with string keys", key);
        }
        keys.add(stringKey);
      }
      return java.util.Collections.unmodifiableSet(keys);
    }
    // An absent section has no keys, but a list or scalar where a mapping belongs is a mistake
    // that would otherwise read exactly like an empty section.
    if (val == null) return Set.of();
    throw valueError(nodeName, "a YAML mapping", val);
  }

  @Override
  public void set(String nodeName, Object value, String[] comments) {
    setComments(nodeName, comments);

    String[] parts = splitPath(nodeName);
    // Writing back the value already there, as the loader does to attach comments, is no change.
    if (value != null && value.equals(peek(parts))) return;
    Map<String, Object> current = data;
    for (int i = 0; i < parts.length - 1; i++) {
      Object next = current.get(parts[i]);
      if (next == null) {
        var child = new LinkedHashMap<String, Object>();
        current.put(parts[i], child);
        current = child;
      } else if (next instanceof Map<?, ?> map) {
        current = ownMap(current, parts[i], map);
      } else {
        String parentPath = String.join(".", java.util.Arrays.copyOf(parts, i + 1));
        throw new ConfigurationException(
            "Cannot set configuration path '"
                + nodeName
                + "' in "
                + file.getAbsolutePath()
                + ": parent path '"
                + parentPath
                + "' contains "
                + typeName(next)
                + " instead of a mapping");
      }
    }
    current.put(parts[parts.length - 1], value);
    changedPaths.add(List.of(parts));
  }

  private Object peek(String[] parts) {
    Object current = data;
    for (String part : parts) {
      if (!(current instanceof Map<?, ?> map)) return null;
      current = map.get(part);
    }
    return current;
  }

  /**
   * Returns the child map at {@code key}, first replacing it with a copy if other paths share it
   * through a YAML alias, so that writing into it changes only this path.
   */
  private Map<String, Object> ownMap(Map<String, Object> parent, String key, Map<?, ?> child) {
    @SuppressWarnings("unchecked")
    Map<String, Object> map = (Map<String, Object>) child;
    if (references.getOrDefault(map, 1) <= 1) return map;
    var copy = new LinkedHashMap<String, Object>(map);
    references.put(map, references.get(map) - 1);
    references.put(copy, 1);
    for (Object value : copy.values()) {
      if (value instanceof Map<?, ?> || value instanceof List<?>) {
        references.put(value, references.getOrDefault(value, 1) + 1);
      }
    }
    parent.put(key, copy);
    return copy;
  }

  @Override
  public void setComments(String nodeName, String[] comments) {
    if (comments != null && comments.length > 0) {
      commentsMap.put(nodeName, comments);
    }
  }

  /**
   * Returns the source node at a path, or null when the value was changed by {@link #set} or is not
   * written directly in the file (for example when it only comes from a merge key).
   */
  private Node sourceNode(String nodeName) {
    if (source == null) return null;
    List<String> path = List.of(splitPath(nodeName));
    for (List<String> changed : changedPaths) {
      if (changed.size() <= path.size() && path.subList(0, changed.size()).equals(changed)) {
        return null;
      }
    }
    Node current = source;
    for (String part : path) {
      if (!(current instanceof MappingNode mapping)) return null;
      NodeTuple tuple = sourceTuple(mapping, part);
      if (tuple == null) return null;
      current = tuple.getValueNode();
    }
    return current;
  }

  private static NodeTuple sourceTuple(MappingNode mapping, String key) {
    for (NodeTuple tuple : mapping.getValue()) {
      if (tuple.getKeyNode() instanceof ScalarNode scalar
          && Tag.STR.equals(scalar.getTag())
          && key.equals(scalar.getValue())) {
        return tuple;
      }
    }
    return null;
  }

  /** The spelling of a typed plain scalar in the file, if {@code node} is the source of value. */
  private static String sourceText(Node node, Object value) {
    if (!(node instanceof ScalarNode scalar) || !TYPED_SCALAR_TAGS.contains(scalar.getTag())) {
      return null;
    }
    boolean matches =
        Tag.BOOL.equals(scalar.getTag()) ? value instanceof Boolean : value instanceof Number;
    return matches ? scalar.getValue() : null;
  }

  /**
   * Returns the decimal the file spelled, so a fraction that rounds to a whole double, such as
   * {@code 45.000000000000001}, is still seen as a fraction.
   */
  private BigDecimal sourceDecimal(String nodeName, double number) {
    String text = sourceText(sourceNode(nodeName), number);
    if (text != null) {
      try {
        var exact = new BigDecimal(text.replace("_", ""));
        if (exact.doubleValue() == number) return exact;
      } catch (NumberFormatException ignored) {
        // A spelling BigDecimal cannot read, such as sexagesimal: use the double.
      }
    }
    return BigDecimal.valueOf(number);
  }

  private Object getNested(String nodeName) {
    String[] parts = splitPath(nodeName);
    Map<String, Object> current = data;
    for (int i = 0; i < parts.length - 1; i++) {
      Object next = current.get(parts[i]);
      if (next == null) return null;
      if (!(next instanceof Map<?, ?> map)) {
        String parentPath = String.join(".", java.util.Arrays.copyOf(parts, i + 1));
        throw new ConfigurationException(
            "Cannot read configuration path '"
                + nodeName
                + "' in "
                + file.getAbsolutePath()
                + ": parent path '"
                + parentPath
                + "' contains "
                + typeName(next)
                + " instead of a mapping");
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> child = (Map<String, Object>) map;
      current = child;
    }
    return current.get(parts[parts.length - 1]);
  }

  /**
   * Writes the document if it changed. The file is rewritten from the admin's own text, comments
   * included, with only the changed values written in; when that cannot be done safely, it is
   * generated from the data with the given header and the annotation comments.
   */
  public void save(String[] header) {
    // Rewriting a file that needs no change could only lose the admin's comments and formatting.
    if (existed && changedPaths.isEmpty()) return;
    String patched = patchedSource();
    write(patched != null ? patched : generated(header));
  }

  private String generated(String[] header) {
    String rawDump = yaml.dump(data);
    // Space out top-level sections
    rawDump = rawDump.replaceAll("(?m)^([a-zA-Z0-9_-]+:)", "\n$1");
    // Remove leading newlines
    rawDump = rawDump.replaceFirst("^\\n+", "");

    for (Map.Entry<String, String[]> entry : commentsMap.entrySet()) {
      String fullKey = entry.getKey();
      String[] parts = fullKey.split("\\.");
      int searchIndex = 0;
      int matchStart = -1;
      String indent = "";

      boolean found = true;
      for (int i = 0; i < parts.length; i++) {
        // Default indentation is 2 spaces
        String expectedIndent = " ".repeat(i * 2);
        java.util.regex.Pattern p =
            java.util.regex.Pattern.compile(
                "(?m)^(" + expectedIndent + ")" + java.util.regex.Pattern.quote(parts[i]) + ":");
        java.util.regex.Matcher m = p.matcher(rawDump);

        if (m.find(searchIndex)) {
          searchIndex = m.start() + 1;
          if (i == parts.length - 1) {
            matchStart = m.start();
            indent = m.group(1);
          }
        } else {
          found = false;
          break;
        }
      }

      if (found && matchStart != -1) {
        StringBuilder commentsStr = new StringBuilder();
        for (String c : entry.getValue()) {
          if (c != null && !c.isEmpty()) {
            commentsStr.append(indent).append("# ").append(c).append("\n");
          }
        }
        rawDump = rawDump.substring(0, matchStart) + commentsStr + rawDump.substring(matchStart);
      }
    }

    StringBuilder output = new StringBuilder();
    if (header != null) {
      for (String line : header) {
        output.append("# ").append(line).append('\n');
      }
      if (header.length > 0) output.append('\n');
    }
    output.append(rawDump);
    return output.toString();
  }

  /**
   * Returns the source with the changed paths written in, or null when it is unavailable or the
   * result would not read back as exactly {@link #data}.
   */
  private String patchedSource() {
    if (!(source instanceof MappingNode root) || !sourceHasComments || recursive) return null;
    try {
      Node patched = patch(root, List.of(), false, sharedNodes(root), false);
      DumperOptions options = new DumperOptions();
      options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
      options.setIndent(2);
      options.setProcessComments(true);
      options.setSplitLines(false);
      options.setAnchorGenerator(new SourceAnchorGenerator());
      var writer = new StringWriter();
      new Yaml(new Representer(options), options).serialize(patched, writer);
      String text = writer.toString();
      return sameData(data, loadData(text)) ? text : null;
    } catch (RuntimeException e) {
      return null;
    }
  }

  /**
   * Whether text read back holds the same data. Numbers compare by spelling, since a {@code float}
   * default is written as {@code 1.5} and reads back as a {@code Double}.
   */
  private static boolean sameData(Object expected, Object actual) {
    if (expected instanceof Map<?, ?> map) {
      if (!(actual instanceof Map<?, ?> other) || !map.keySet().equals(other.keySet())) {
        return false;
      }
      for (var entry : map.entrySet()) {
        if (!sameData(entry.getValue(), other.get(entry.getKey()))) return false;
      }
      return true;
    }
    if (expected instanceof List<?> list) {
      if (!(actual instanceof List<?> other) || list.size() != other.size()) return false;
      for (int i = 0; i < list.size(); i++) {
        if (!sameData(list.get(i), other.get(i))) return false;
      }
      return true;
    }
    if (expected instanceof Number && actual instanceof Number) {
      return expected.equals(actual) || expected.toString().equals(actual.toString());
    }
    return java.util.Objects.equals(expected, actual);
  }

  /**
   * Rebuilds a source mapping with the changed paths below {@code path} written in. Untouched
   * entries keep their nodes, and so their comments, styles and aliases. New keys are appended with
   * their annotation comments. A mapping reached through an alias is materialized as a copy at this
   * path; the copy takes no comments, which stay with the anchor.
   */
  private MappingNode patch(
      MappingNode node, List<String> path, boolean flow, Set<Node> shared, boolean copy) {
    flow = flow || node.getFlowStyle() == DumperOptions.FlowStyle.FLOW;
    copy = copy || shared.contains(node);
    var pending = new LinkedHashSet<String>();
    for (List<String> changed : changedPaths) {
      if (changed.size() > path.size() && changed.subList(0, path.size()).equals(path)) {
        pending.add(changed.get(path.size()));
      }
    }
    var tuples = new ArrayList<NodeTuple>();
    for (NodeTuple tuple : node.getValue()) {
      Node key = tuple.getKeyNode();
      Node value = tuple.getValueNode();
      String name =
          key instanceof ScalarNode scalar && Tag.STR.equals(scalar.getTag())
              ? scalar.getValue()
              : null;
      if (name == null || !pending.remove(name)) {
        tuples.add(new NodeTuple(sourceKey(key, copy), copy ? copyScalar(value) : value));
        continue;
      }
      List<String> childPath = append(path, name);
      Node replacement;
      if (!changedPaths.contains(childPath) && value instanceof MappingNode child) {
        replacement = patch(child, childPath, flow, shared, copy);
      } else {
        replacement = represent(childPath, flow);
        if (!copy && replacement instanceof ScalarNode) {
          replacement.setInLineComments(value.getInLineComments());
        }
      }
      tuples.add(new NodeTuple(sourceKey(key, copy), replacement));
    }
    // Keys missing from the source, or only present through a merge key.
    for (String name : pending) {
      List<String> childPath = append(path, name);
      Node key = yaml.represent(name);
      if (!flow) key.setBlockComments(generatedComments(childPath));
      tuples.add(new NodeTuple(key, represent(childPath, flow)));
    }
    var patched = new MappingNode(node.getTag(), tuples, node.getFlowStyle());
    if (!copy) {
      patched.setBlockComments(node.getBlockComments());
      patched.setInLineComments(node.getInLineComments());
      patched.setEndComments(node.getEndComments());
    }
    return patched;
  }

  private Node represent(List<String> path, boolean flow) {
    Object value = data;
    for (String part : path) value = ((Map<?, ?>) value).get(part);
    Node node = yaml.represent(value);
    if (!flow) addGeneratedComments(node, path);
    return node;
  }

  private void addGeneratedComments(Node node, List<String> path) {
    if (!(node instanceof MappingNode mapping)) return;
    for (NodeTuple tuple : mapping.getValue()) {
      if (!(tuple.getKeyNode() instanceof ScalarNode key)) continue;
      List<String> childPath = append(path, key.getValue());
      key.setBlockComments(generatedComments(childPath));
      addGeneratedComments(tuple.getValueNode(), childPath);
    }
  }

  /** Annotation comments for a new key, after a blank line if it starts a top-level section. */
  private List<CommentLine> generatedComments(List<String> path) {
    var lines = new ArrayList<CommentLine>();
    if (path.size() == 1) lines.add(new CommentLine(null, null, "", CommentType.BLANK_LINE));
    String[] comments = commentsMap.get(String.join(".", path));
    if (comments != null) {
      for (String comment : comments) {
        if (comment != null && !comment.isEmpty()) {
          lines.add(new CommentLine(null, null, " " + comment, CommentType.BLOCK));
        }
      }
    }
    return lines;
  }

  private static List<String> append(List<String> path, String name) {
    var out = new ArrayList<String>(path);
    out.add(name);
    return List.copyOf(out);
  }

  /**
   * Returns a source key for output. A key composed as text is written with its original tag, so a
   * plain {@code on} key stays unquoted.
   */
  private Node sourceKey(Node key, boolean copy) {
    if (copy) return copyScalar(key);
    if (!textKeys.containsKey(key)) return key;
    Node restored = copyScalar(key);
    restored.setBlockComments(key.getBlockComments());
    restored.setInLineComments(key.getInLineComments());
    restored.setEndComments(key.getEndComments());
    return restored;
  }

  /** Copies a scalar without its comments or anchor; other nodes are returned unchanged. */
  private Node copyScalar(Node node) {
    if (!(node instanceof ScalarNode scalar)) return node;
    return new ScalarNode(
        textKeys.getOrDefault(scalar, scalar.getTag()),
        scalar.getValue(),
        scalar.getStartMark(),
        scalar.getEndMark(),
        scalar.getScalarStyle());
  }

  /** Source nodes reached from more than one place, that is, through an alias. */
  private static Set<Node> sharedNodes(Node root) {
    var counts = new IdentityHashMap<Node, Integer>();
    var pending = new java.util.ArrayDeque<Node>();
    pending.push(root);
    while (!pending.isEmpty()) {
      Node node = pending.pop();
      if (counts.merge(node, 1, Integer::sum) > 1) continue;
      if (node instanceof MappingNode mapping) {
        for (NodeTuple tuple : mapping.getValue()) {
          pending.push(tuple.getKeyNode());
          pending.push(tuple.getValueNode());
        }
      } else if (node instanceof SequenceNode sequence) {
        sequence.getValue().forEach(pending::push);
      }
    }
    Set<Node> shared = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    counts.forEach(
        (node, count) -> {
          if (count > 1) shared.add(node);
        });
    return shared;
  }

  /** Keeps the admin's anchor names, renaming only to keep them unique. */
  private static final class SourceAnchorGenerator implements AnchorGenerator {
    private final Set<String> used = new HashSet<>();
    private int next;

    @Override
    public String nextAnchor(Node node) {
      String anchor = node.getAnchor();
      if (anchor != null && used.add(anchor)) return anchor;
      do {
        anchor = String.format(java.util.Locale.ROOT, "id%03d", ++next);
      } while (!used.add(anchor));
      return anchor;
    }
  }

  private void write(String output) {
    Path temporary = null;
    ConfigurationException saveFailure = null;
    try {
      Path target = resolveTarget(file.toPath().toAbsolutePath());
      Path parent = target.getParent();
      if (parent == null) {
        throw new IOException("Configuration file has no parent directory: " + target);
      }
      Files.createDirectories(parent);
      temporary = Files.createTempFile(parent, file.getName() + ".", ".tmp");
      try (var writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
        writer.write(output);
        writer.flush();
      }
      copyPosixAccess(target, temporary);

      try {
        Files.move(
            temporary,
            target,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException | UnsupportedOperationException e) {
        Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      }
      temporary = null;
    } catch (IOException e) {
      saveFailure =
          new ConfigurationException(
              "Failed to atomically save configuration file " + file.getAbsolutePath(), e);
      throw saveFailure;
    } finally {
      if (temporary != null) {
        try {
          Files.deleteIfExists(temporary);
        } catch (IOException cleanupFailure) {
          if (saveFailure != null) {
            saveFailure.addSuppressed(cleanupFailure);
          } else {
            throw new ConfigurationException(
                "Failed to remove temporary configuration file " + temporary, cleanupFailure);
          }
        }
      }
    }
  }

  /**
   * Returns the file to replace. A symlinked config is updated at the file it points to, so the
   * link itself, and the shared file behind it, stay in place.
   */
  private Path resolveTarget(Path target) throws IOException {
    if (!Files.isSymbolicLink(target)) return target;
    try {
      return target.toRealPath();
    } catch (NoSuchFileException e) {
      throw new ConfigurationException(
          "Configuration file "
              + target
              + " is a symbolic link to a missing file ("
              + Files.readSymbolicLink(target)
              + "); refusing to replace the link",
          e);
    }
  }

  /**
   * Gives the replacement file the group and permissions of the file it replaces, so an atomic save
   * does not revoke access an admin set up. Group bits are only copied when the group could be
   * kept, so no other group gains access. Best effort: unsupported file systems are skipped.
   */
  private static void copyPosixAccess(Path existing, Path replacement) {
    final PosixFileAttributes original;
    try {
      original = Files.readAttributes(existing, PosixFileAttributes.class);
    } catch (IOException | UnsupportedOperationException e) {
      return;
    }
    var view = Files.getFileAttributeView(replacement, PosixFileAttributeView.class);
    if (view == null) return;
    try {
      view.setGroup(original.group());
    } catch (IOException | UnsupportedOperationException ignored) {
      // Not a member of the original group; the group bits are dropped below.
    }
    try {
      var permissions = new HashSet<>(original.permissions());
      if (!original.group().equals(view.readAttributes().group())) {
        permissions.removeAll(
            Set.of(
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.GROUP_WRITE,
                PosixFilePermission.GROUP_EXECUTE));
      }
      view.setPermissions(permissions);
    } catch (IOException | UnsupportedOperationException ignored) {
      // Keep the temporary file's owner-only permissions.
    }
  }

  private static String[] splitPath(String nodeName) {
    if (nodeName == null || nodeName.isBlank()) {
      throw new IllegalArgumentException("Configuration path must not be blank");
    }
    // A dot separates keys; a backslash escapes the next character (see YamlDocument.path).
    var segments = new java.util.ArrayList<String>();
    var segment = new StringBuilder();
    for (int i = 0; i < nodeName.length(); i++) {
      char c = nodeName.charAt(i);
      if (c == '\\' && i + 1 < nodeName.length()) {
        segment.append(nodeName.charAt(++i));
      } else if (c == '.') {
        segments.add(segment.toString());
        segment.setLength(0);
      } else {
        segment.append(c);
      }
    }
    segments.add(segment.toString());
    String[] parts = segments.toArray(String[]::new);
    for (String part : parts) {
      if (part.isEmpty()) {
        throw new IllegalArgumentException(
            "Configuration path contains an empty segment: " + nodeName);
      }
    }
    return parts;
  }

  private ConfigurationException valueError(String nodeName, String expected, Object actual) {
    return valueError(nodeName, expected, actual, null);
  }

  private ConfigurationException valueError(
      String nodeName, String expected, Object actual, Throwable cause) {
    String message =
        "Invalid value for configuration path '"
            + nodeName
            + "' in "
            + file.getAbsolutePath()
            + ": expected "
            + expected
            + ", got "
            + typeName(actual)
            + " ("
            + (recursive ? "in a file with an alias that contains itself" : String.valueOf(actual))
            + ")";
    return cause == null
        ? new ConfigurationException(message)
        : new ConfigurationException(message, cause);
  }

  private static String typeName(Object value) {
    return value == null ? "null" : value.getClass().getName();
  }
}

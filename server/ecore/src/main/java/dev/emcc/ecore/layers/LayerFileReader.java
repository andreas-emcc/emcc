package dev.emcc.ecore.layers;

import dev.emcc.ecore.json.InvalidDocumentException;
import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.json.ModelSchemas.Document;
import dev.emcc.ecore.json.Problem;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads a layer file and checks it whole before anything is applied (ADR-0074 points 1, 3 and 9):
 * JSON nested at most {@code maxDepth} deep, the format {@code emcc-layer} of a version this emcc
 * reads, at most {@code maxObjects} objects, the schema {@code layer-file.schema.json}, and model rule
 * 26 (each object's {@code layerId} is the layer's, no id twice, a policy and a plugin once). A file
 * that fails any of them is refused whole, with at most {@value #MAX_PROBLEMS} problems. SEC-062: the lists other than
 * {@code objects} are refused by their size before the schema runs, the objects are checked one at a time, and the
 * check stops at {@value #MAX_PROBLEMS} problems, so a check never holds more ({@link Refused#more}). Before all that, a
 * file of more JSON values than {@code maxValues} is refused by a count that builds no tree, so that the memory a read
 * takes follows the limit, not the file (SEC-062). Stateless and thread-safe.
 */
public final class LayerFileReader {

  /** The most problems a refusal lists (ADR-0074 point 3). */
  public static final int MAX_PROBLEMS = 100;

  /** SEC-062: the most items the file's {@code plugins} and {@code highestClassification} may list. */
  public static final int MAX_LIST = 1024;

  /** The problems found so far; full at {@value #MAX_PROBLEMS} (SEC-062: no check holds more). */
  private static final class Found {
    final List<Problem> problems = new ArrayList<>();

    void add(List<Problem> more) {
      problems.addAll(more.subList(0, Math.max(0, Math.min(more.size(), MAX_PROBLEMS - problems.size()))));
    }

    void add(Problem problem) {
      if (!full()) {
        problems.add(problem);
      }
    }

    boolean full() {
      return problems.size() >= MAX_PROBLEMS;
    }
  }

  /** A file refused whole: its problems, the first {@value #MAX_PROBLEMS}, and how many there were. */
  public static final class Refused extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient List<Problem> problems;
    private final int count;
    private final boolean more;

    Refused(String message, List<Problem> problems) {
      this(message, problems, false);
    }

    Refused(String message, List<Problem> problems, boolean more) {
      super(message);
      this.count = problems.size();
      this.more = more;
      this.problems = List.copyOf(problems.subList(0, Math.min(MAX_PROBLEMS, problems.size())));
    }

    /** The first {@value #MAX_PROBLEMS} problems. */
    public List<Problem> problems() {
      return problems;
    }

    /** How many problems were found, also past the ones listed. */
    public int count() {
      return count;
    }

    /** SEC-062: whether the check stopped at {@value #MAX_PROBLEMS} problems, so that there may be more than {@link #count}. */
    public boolean more() {
      return more;
    }
  }

  private final ModelJson json;
  private final int maxObjects;
  private final int maxDepth;
  private final long maxValues;

  /** With {@link LayerFileLimits#DEFAULT}'s {@code maxValues}. */
  public LayerFileReader(ModelJson json, int maxObjects, int maxDepth) {
    this(json, maxObjects, maxDepth, LayerFileLimits.DEFAULT.maxValues());
  }

  /** SEC-062: a file of more than {@code maxValues} JSON values (values, names and brackets) is refused before it is parsed. */
  public LayerFileReader(ModelJson json, int maxObjects, int maxDepth, long maxValues) {
    this.json = json;
    this.maxObjects = maxObjects;
    this.maxDepth = maxDepth;
    this.maxValues = maxValues;
  }

  /** The file, checked whole; throws {@link Refused}. */
  public LayerFile read(String text) {
    if (values(text) > maxValues) {
      throw refused("", "the file holds more than " + maxValues + " JSON values; at most " + maxValues + " are read");
    }
    JsonNode root;
    try {
      root = json.parse(text, maxDepth);
    } catch (InvalidDocumentException e) {
      throw refused("", "not a layer file: not JSON, or nested more than " + maxDepth + " deep");
    }
    JsonNode format = root.get("format");
    if (!root.isObject() || format == null || !format.isString() || !LayerFile.FORMAT.equals(format.stringValue())) {
      throw refused("/format", "not a layer file: its format is not " + LayerFile.FORMAT);
    }
    JsonNode version = root.get("formatVersion");
    if (version != null && version.isNumber() && version.doubleValue() > LayerFile.FORMAT_VERSION) {
      throw refused("/formatVersion", "the file's format version " + version + " is newer than this emcc reads ("
          + LayerFile.FORMAT_VERSION + ")");
    }
    JsonNode objects = root.get("objects");
    if (objects != null && objects.isArray() && objects.size() > maxObjects) {
      throw refused("/objects", "the file has " + objects.size() + " objects; at most " + maxObjects + " are imported");
    }
    for (String list : List.of("plugins", "highestClassification")) { // SEC-062: refused by their size, before the schema
      JsonNode items = root.get(list);
      if (items != null && items.isArray() && items.size() > MAX_LIST) {
        throw refused("/" + list, "the file lists " + items.size() + " items in " + list + "; at most " + MAX_LIST + " are read");
      }
    }
    Found found = new Found();
    // SEC-062: the file without its objects first, then each object alone, stopping at MAX_PROBLEMS problems
    ObjectNode envelope = JsonNodeFactory.instance.objectNode();
    root.properties().forEach(p -> envelope.set(p.getKey(), p.getValue()));
    boolean objectList = objects != null && objects.isArray();
    if (objectList) {
      envelope.set("objects", JsonNodeFactory.instance.arrayNode());
    }
    found.add(json.validate(Document.LAYER_FILE, envelope, MAX_PROBLEMS));
    if (objectList && found.problems.isEmpty()) {
      for (int i = 0; i < objects.size() && !found.full(); i++) {
        found.add(json.validateLayerFileObject(i, objects.get(i), MAX_PROBLEMS - found.problems.size()));
      }
    }
    if (found.problems.isEmpty()) {
      rule26(root, found);
    }
    if (!found.problems.isEmpty()) {
      throw new Refused("the file is not a valid layer file", found.problems, found.full());
    }
    try {
      return map(root);
    } catch (InvalidDocumentException e) {
      throw new Refused("the file is not a valid layer file", e.problems());
    }
  }

  /** SEC-062: a streaming parser that builds nothing; how deep the file may nest is checked by the parse after it. */
  private static final JsonFactory COUNTER = JsonFactory.builder()
      .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(500).build()).build();

  /**
   * SEC-062: the file's JSON values, its names and brackets counted too, up to one past {@link #maxValues}; it holds no
   * more than the parser's buffer, so a file past the limit is refused before a tree is built. Text that is no JSON
   * gives 0, for the parse after it to refuse.
   */
  private long values(String text) {
    long n = 0;
    try (JsonParser parser = COUNTER.createParser(text)) {
      while (n <= maxValues && parser.nextToken() != null) {
        n++;
      }
    } catch (JacksonException e) {
      return 0;
    }
    return n;
  }

  /** Model rule 26: what the schema cannot say. */
  private static void rule26(JsonNode root, Found problems) {
    String layerId = root.get("layer").get("id").stringValue();
    Set<String> ids = new HashSet<>();
    ids.add(layerId);
    JsonNode objects = root.get("objects");
    for (int i = 0; i < objects.size() && !problems.full(); i++) {
      JsonNode object = objects.get(i);
      if (!ids.add(object.get("id").stringValue())) {
        problems.add(new Problem("/objects/" + i + "/id", "the id is in the file twice (model rule 26)"));
      }
      if (!layerId.equals(object.get("content").get("layerId").stringValue())) {
        problems.add(new Problem("/objects/" + i + "/content/layerId", "not the layer's id (model rule 26)"));
      }
    }
    once(root.get("plugins"), "id", "/plugins/", "the plugin is listed twice (model rule 26)", problems);
    once(root.get("highestClassification"), "policy", "/highestClassification/", "the policy is listed twice (model rule 26)",
        problems);
  }

  private static void once(JsonNode array, String member, String path, String problem, Found problems) {
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < array.size(); i++) {
      if (!seen.add(array.get(i).get(member).stringValue().toLowerCase(Locale.ROOT))) {
        problems.add(new Problem(path + i + "/" + member, problem));
      }
    }
  }

  private LayerFile map(JsonNode root) {
    List<LayerFile.Plugin> plugins = new ArrayList<>();
    for (JsonNode p : root.get("plugins")) {
      JsonNode v = p.get("version");
      plugins.add(new LayerFile.Plugin(p.get("id").stringValue(), v == null ? null : v.stringValue()));
    }
    List<LayerFile.Classification> highest = new ArrayList<>();
    for (JsonNode c : root.get("highestClassification")) {
      highest.add(new LayerFile.Classification(c.get("policy").stringValue(), c.get("classification").stringValue()));
    }
    List<LayerFile.Entry> entries = new ArrayList<>();
    for (JsonNode o : root.get("objects")) {
      JsonNode annotations = o.get("annotations");
      entries.add(new LayerFile.Entry(UUID.fromString(o.get("id").stringValue()), json.metaOf(o.get("meta")),
          json.objectContentOf(o.get("content")), annotations == null ? 0 : annotations.size()));
    }
    JsonNode layer = root.get("layer");
    return new LayerFile(root.get("dataModel").stringValue(), Instant.parse(root.get("exportedAt").stringValue()), plugins, highest,
        UUID.fromString(layer.get("id").stringValue()), json.layerContentOf(layer.get("content")), entries);
  }

  private static Refused refused(String path, String problem) {
    return new Refused(problem, List.of(new Problem(path, problem)));
  }
}

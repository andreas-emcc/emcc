package dev.emcc.ecore.json;

import com.networknt.schema.Error;
import com.networknt.schema.ExecutionContext;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.NodePath;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;

/**
 * The normative JSON Schemas of the data model (owned by the PDA, in {@code model/schemas}),
 * packaged into ECore at build time. Schemas refer to each other by URN ({@code
 * urn:emc2:schema:<name>}), so nothing is ever downloaded. Format keywords ({@code uuid}, {@code
 * date-time}) are asserted, as in the model's own tests.
 *
 * <p>Thread-safe: the compiled schemas are immutable and can be used from any worker.
 */
public final class ModelSchemas {

  /** The documents ECore validates, with their schema names. */
  public enum Document {
    MAP_OBJECT("map-object"),
    LAYER("layer"),
    CHANGE_REQUEST("change-request"),
    CHANGE_EVENT("change-event"),
    CHANGE_REJECTION("change-rejection"),
    PLUGIN_MANIFEST("plugin-manifest"),
    /** CR-0063: an admin's models.json (data model 1.13.0). */
    MODEL_TABLE("model-table"),
    /** CR-0068 part 2, ADR-0074: a layer file, emcc-layer format 1 (data model 1.14.0). */
    LAYER_FILE("layer-file");

    private final String schemaName;

    Document(String schemaName) {
      this.schemaName = schemaName;
    }

    public String schemaId() {
      return "urn:emc2:schema:" + schemaName;
    }
  }

  private static final List<String> ALL = List.of(
      "common", "geometry", "security-label", "map-object", "layer", "change-request", "change-event",
      "change-rejection", "plugin-manifest", "model-table", "layer-file");
  private static final String RESOURCES = "/dev/emcc/ecore/json/schemas/";

  private final Map<Document, Schema> schemas = new EnumMap<>(Document.class);
  /** SEC-062: the part of the layer file's schema for one of its objects, so that a file's objects are checked one at a time. */
  private final Schema layerFileObject;
  /** SEC-062: the geometry schema's branches by type, so that a geometry is checked against its own branch alone. */
  private final Map<String, Branch> geometryBranches;
  /** A stand-in geometry for an object whose geometry has no known type (SEC-062). */
  private final @Nullable JsonNode anyStand;

  /** Loads and compiles every schema; fails at once if one is missing or broken. */
  public ModelSchemas() {
    Map<String, String> byId = new LinkedHashMap<>();
    for (String name : ALL) {
      byId.put("urn:emc2:schema:" + name, resource(name + ".schema.json"));
    }
    SchemaRegistry registry = SchemaRegistry.withDefaultDialect(
        SpecificationVersion.DRAFT_2020_12, builder -> builder.schemas(byId));
    for (Document document : Document.values()) {
      schemas.put(document, registry.getSchema(SchemaLocation.of(document.schemaId())));
    }
    layerFileObject = registry.getSchema(SchemaLocation.of(Document.LAYER_FILE.schemaId() + "#/properties/objects/items"));
    geometryBranches = geometryBranches(registry, byId.get(GEOMETRY));
    anyStand = geometryBranches.values().stream().map(Branch::stand).filter(java.util.Objects::nonNull).findFirst().orElse(null);
  }

  /**
   * SEC-062: the problems of one object of a layer file ({@code objects} item {@code index}) against its part of the
   * layer file's schema, at most {@code max}, with pointers from the file's root; empty if it is valid. The schema's
   * geometry {@code oneOf} would check a geometry's every position against every branch, holding an error for each; so
   * the geometry is checked against the one branch its {@code type} names, and the rest of the object with a small valid
   * geometry of that type in its place, each with a capped list of errors. Valid or not, the verdict is the whole
   * schema's; a geometry without a known type gets one problem for it.
   */
  public List<Problem> validateLayerFileObject(int index, JsonNode object, int max) {
    String at = "/objects/" + index;
    List<Problem> problems = new ArrayList<>();
    JsonNode geometry = object.path("content").path("geometry");
    if (!geometry.isObject()) { // no branch takes what is not an object, and none looks further: cheap as it is
      return bounded(layerFileObject, object, at, max, null, problems);
    }
    JsonNode type = geometry.get("type");
    Branch branch = type != null && type.isString() ? geometryBranches.get(type.stringValue()) : null;
    if (branch != null && branch.stand() == null) { // a type without a stand-in: the whole schema, as before SEC-062
      return bounded(layerFileObject, object, at, max, null, problems);
    }
    String skipped = null;
    JsonNode stand;
    if (branch == null) {
      problems.add(new Problem(at + "/content/geometry/type", "must be one of " + String.join(", ", geometryBranches.keySet())));
      skipped = at + "/content/geometry"; // the stand-in's type is not the object's: what the schema says of it is not
      stand = anyStand;
    } else {
      bounded(branch.schema(), geometry, at + "/content/geometry", max, null, problems);
      stand = branch.stand();
    }
    if (problems.size() >= max || stand == null) {
      return problems;
    }
    ObjectNode content = JsonNodeFactory.instance.objectNode();
    object.get("content").properties().forEach(p -> content.set(p.getKey(), p.getValue()));
    content.set("geometry", stand);
    ObjectNode rest = JsonNodeFactory.instance.objectNode();
    object.properties().forEach(p -> rest.set(p.getKey(), p.getValue()));
    rest.set("content", content);
    return bounded(layerFileObject, rest, at, max, skipped, problems);
  }

  /**
   * Adds the problems of {@code json} against {@code schema} to {@code problems}, at most {@code max} in all: the schema
   * runs with a list that takes no more (SEC-062). Problems at or under the path {@code skipped} are left out.
   */
  private static List<Problem> bounded(Schema schema, JsonNode json, String prefix, int max, @Nullable String skipped,
      List<Problem> problems) {
    Capped capped = new Capped(Math.max(0, max - problems.size()) + (skipped == null ? 0 : CAP_SLACK));
    List<Error> errors = schema.validate(json, (ExecutionContext context) -> { // after the validator's own set-up
      context.executionConfig(config -> config.formatAssertionsEnabled(true));
      context.setErrors(capped);
    });
    for (Error error : errors) {
      if (problems.size() >= max) {
        break;
      }
      String path = prefix + pointer(error.getInstanceLocation());
      if (skipped == null || !(path.equals(skipped) || path.startsWith(skipped + "/"))) {
        problems.add(new Problem(path, error.getMessage()));
      }
    }
    return problems;
  }

  /** Room for the problems that are left out (those of a stand-in geometry of another type: a few). */
  private static final int CAP_SLACK = 16;

  /** A list of errors that takes at most {@code cap}, and drops the rest (SEC-062). */
  private static final class Capped extends ArrayList<Error> {
    private static final long serialVersionUID = 1L;
    private final int cap;

    Capped(int cap) {
      this.cap = cap;
    }

    @Override
    public boolean add(Error error) {
      return size() < cap && super.add(error);
    }

    @Override
    public boolean addAll(java.util.Collection<? extends Error> errors) {
      boolean changed = false;
      for (Error e : errors) {
        changed |= add(e);
      }
      return changed;
    }
  }

  /** The geometry schema's id. */
  private static final String GEOMETRY = "urn:emc2:schema:geometry";

  /**
   * A small valid geometry of each type, in place of an object's own while the rest of the object is checked (SEC-062).
   * Each is checked against its branch at the start; a type without a valid one is checked with the whole schema.
   */
  private static final Map<String, String> STANDS = Map.of(
      "Point", "{\"type\":\"Point\",\"coordinates\":[0,0]}",
      "MultiPoint", "{\"type\":\"MultiPoint\",\"coordinates\":[[0,0]]}",
      "LineString", "{\"type\":\"LineString\",\"coordinates\":[[0,0],[1,1]]}",
      "Polygon", "{\"type\":\"Polygon\",\"coordinates\":[[[0,0],[1,0],[1,1],[0,0]]]}",
      "Circle", "{\"type\":\"Circle\",\"center\":[0,0],\"radius\":1}",
      "Ellipse", "{\"type\":\"Ellipse\",\"center\":[0,0],\"semiMajorAxis\":2,\"semiMinorAxis\":1,\"rotation\":0}",
      "Corridor", "{\"type\":\"Corridor\",\"coordinates\":[[0,0],[1,1]],\"width\":1}",
      "ArcBand", "{\"type\":\"ArcBand\",\"center\":[0,0],\"innerRadius\":0,\"outerRadius\":1,\"startBearing\":0,\"endBearing\":90}");

  /** A branch of the geometry schema, and its stand-in, or null if there is no valid one. */
  private record Branch(Schema schema, @Nullable JsonNode stand) {}

  /** Each branch of the geometry schema's {@code oneOf}, by the {@code const} of its {@code type}, in its order. */
  private static Map<String, Branch> geometryBranches(SchemaRegistry registry, String geometrySchema) {
    JsonMapper mapper = JsonMapper.builder().build();
    JsonNode root = mapper.readTree(geometrySchema);
    Map<String, Branch> branches = new LinkedHashMap<>();
    for (JsonNode ref : root.path("oneOf")) {
      String pointer = ref.path("$ref").stringValue();
      JsonNode type = pointer.startsWith("#/") ? root.at(pointer.substring(1)).path("properties").path("type").path("const")
          : JsonNodeFactory.instance.nullNode();
      if (!type.isString()) {
        throw new IllegalStateException("the geometry schema's branch " + pointer + " has no const type");
      }
      Schema schema = registry.getSchema(SchemaLocation.of(GEOMETRY + pointer));
      String text = STANDS.get(type.stringValue());
      JsonNode stand = text == null ? null : mapper.readTree(text);
      branches.put(type.stringValue(), new Branch(schema, stand != null && schema.validate(stand).isEmpty() ? stand : null));
    }
    return java.util.Collections.unmodifiableMap(branches);
  }

  /** The problems of {@code json} against the schema of {@code document}; empty if it is valid. */
  public List<Problem> validate(Document document, JsonNode json) {
    return problems(schemas.get(document), json, "");
  }

  /** SEC-062: as {@link #validate(Document, JsonNode)}, with at most {@code max} problems: the schema runs with a capped list. */
  public List<Problem> validate(Document document, JsonNode json, int max) {
    return bounded(schemas.get(document), json, "", max, null, new ArrayList<>());
  }

  private static List<Problem> problems(Schema schema, JsonNode json, String prefix) {
    List<Error> errors = schema.validate(
        json, context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
    List<Problem> problems = new ArrayList<>(errors.size());
    for (Error error : errors) {
      problems.add(new Problem(prefix + pointer(error.getInstanceLocation()), error.getMessage()));
    }
    return problems;
  }

  /** The instance location as a JSON Pointer (RFC 6901). */
  private static String pointer(NodePath path) {
    StringBuilder pointer = new StringBuilder();
    for (int i = 0; i < path.getNameCount(); i++) {
      pointer.append('/').append(path.getName(i).replace("~", "~0").replace("/", "~1"));
    }
    return pointer.toString();
  }

  private static String resource(String file) {
    try (InputStream in = ModelSchemas.class.getResourceAsStream(RESOURCES + file)) {
      if (in == null) {
        throw new IllegalStateException("schema " + file + " is not packaged into ECore");
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

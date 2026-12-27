package dev.emcc.ecore.layers;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.store.LayerContents;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.SecurityLabel;
import java.io.OutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import tools.jackson.core.JsonGenerator;

/**
 * Writes a layer file ({@code emcc-layer} format 1, ADR-0074 points 1 and 2) from the store's state at
 * one moment, object by object, so that a large layer is streamed and never held as one text. No
 * versions; every namespace kept; {@code annotations} empty. Stateless and thread-safe.
 */
public final class LayerFileWriter {

  private final ModelJson json;
  private final Classifications classifications;

  public LayerFileWriter(ModelJson json, Classifications classifications) {
    this.json = json;
    this.classifications = classifications;
  }

  /** The highest classification over the layer and its objects, per policy. */
  public List<LayerFile.Classification> highest(Layer layer, List<MapObject> objects) {
    List<SecurityLabel> labels = new ArrayList<>(objects.size() + 1);
    labels.add(layer.content().label());
    objects.forEach(o -> labels.add(o.content().label()));
    return classifications.highest(labels);
  }

  /**
   * Writes the file of {@code contents}, whose layer must be present.
   *
   * @param versions each installed plugin's version, by id; a namespace without one is listed without a version
   */
  public void write(LayerContents contents, Map<String, String> versions, Instant now, OutputStream out) {
    Layer layer = Objects.requireNonNull(contents.layer(), "the layer");
    TreeSet<String> namespaces = new TreeSet<>(layer.content().extensions().namespaces().keySet());
    contents.objects().forEach(o -> namespaces.addAll(o.content().extensions().namespaces().keySet()));
    JsonGenerator g = json.generator(out);
    g.writeStartObject();
    g.writeStringProperty("format", LayerFile.FORMAT);
    g.writeNumberProperty("formatVersion", LayerFile.FORMAT_VERSION);
    g.writeStringProperty("dataModel", ModelJson.DATA_MODEL);
    g.writeStringProperty("exportedAt", now.toString());
    g.writeName("plugins");
    g.writeStartArray();
    for (String id : namespaces) {
      g.writeStartObject();
      g.writeStringProperty("id", id);
      String version = versions.get(id);
      if (version != null) {
        g.writeStringProperty("version", version);
      }
      g.writeEndObject();
    }
    g.writeEndArray();
    g.writeName("highestClassification");
    g.writeStartArray();
    for (LayerFile.Classification c : highest(layer, contents.objects())) {
      g.writeStartObject();
      g.writeStringProperty("policy", c.policy());
      g.writeStringProperty("classification", c.classification());
      g.writeEndObject();
    }
    g.writeEndArray();
    g.writeName("layer");
    g.writeStartObject();
    g.writeStringProperty("id", layer.id().toString());
    g.writeName("content");
    g.writeTree(json.contentNode(layer.content()));
    g.writeEndObject();
    g.writeName("objects");
    g.writeStartArray();
    for (MapObject o : contents.objects()) {
      g.writeStartObject();
      g.writeStringProperty("id", o.id().toString());
      g.writeName("meta");
      g.writeTree(json.metaNodeOf(o.meta()));
      g.writeName("content");
      g.writeTree(json.contentNode(o.content()));
      g.writeName("annotations");
      g.writeStartArray();
      g.writeEndArray();
      g.writeEndObject();
    }
    g.writeEndArray();
    g.writeEndObject();
    g.flush();
    g.close();
  }
}

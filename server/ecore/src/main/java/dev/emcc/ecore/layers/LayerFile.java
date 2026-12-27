package dev.emcc.ecore.layers;

import dev.emcc.sdk.model.LayerContent;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Meta;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A layer file as read and checked whole ({@code emcc-layer} format 1, ADR-0074 point 1). Immutable.
 *
 * @param dataModel the data model the exporter wrote it with
 * @param plugins the exporter's plugins, each once
 * @param highestClassification what the file says, per policy, each once; the import computes it again
 * @param layerId the layer's id in the file
 * @param layer the layer's content, with its extensions
 * @param objects the objects in the file's order
 */
public record LayerFile(String dataModel, Instant exportedAt, List<Plugin> plugins, List<Classification> highestClassification,
    UUID layerId, LayerContent layer, List<Entry> objects) {

  /** The file's current format version: a newer one is refused whole. */
  public static final int FORMAT_VERSION = 1;
  /** The file's {@code format}. */
  public static final String FORMAT = "emcc-layer";

  /** A plugin of the exporter: its id, and its version where the exporter had it. */
  public record Plugin(String id, @Nullable String version) {}

  /** The highest classification of one labelling policy. */
  public record Classification(String policy, String classification) {}

  /** An object of the file: its id, its meta, its whole content and how many annotations it carried. */
  public record Entry(UUID id, Meta meta, MapObjectContent content, int annotations) {}

  public LayerFile {
    plugins = List.copyOf(plugins);
    highestClassification = List.copyOf(highestClassification);
    objects = List.copyOf(objects);
  }
}

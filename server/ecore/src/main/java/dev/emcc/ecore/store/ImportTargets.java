package dev.emcc.ecore.store;

import dev.emcc.sdk.model.ExternalRef;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The answer to {@link StoreMsg.CheckImport} (ADR-0074 points 3 and 5, M12 C4): what an import with the
 * ids kept would meet, read at one moment. Immutable.
 *
 * @param layer the stored layer with the file's layer id, or {@code null}
 * @param layerObjects that layer's objects, in id order (none without the layer)
 * @param unchanged the ids of that layer's objects whose stored content the file's equals
 * @param elsewhere each of the file's object ids that is an object of another layer, with that layer
 * @param refsHeldElsewhere the file's external identities that an object outside the file holds
 */
public record ImportTargets(@Nullable Layer layer, List<MapObject> layerObjects, Set<UUID> unchanged,
    Map<UUID, Holder> elsewhere, Set<ExternalRef> refsHeldElsewhere) {

  /** Where an object of another layer is: its layer and that layer's workspace. */
  public record Holder(UUID layerId, String workspace) {}

  public ImportTargets {
    layerObjects = List.copyOf(layerObjects);
    unchanged = Set.copyOf(unchanged);
    elsewhere = Map.copyOf(elsewhere);
    refsHeldElsewhere = Set.copyOf(refsHeldElsewhere);
  }
}

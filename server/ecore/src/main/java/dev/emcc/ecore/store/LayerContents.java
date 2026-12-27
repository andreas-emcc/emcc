package dev.emcc.ecore.store;

import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The answer to {@link StoreMsg.GetLayerContents} (ADR-0074 point 2, M12 C4): a layer and every one
 * of its objects in id order, consistent with one sequence number; {@code layer} is {@code null} for a
 * layer that does not exist or is outside the workspaces asked for (hidden is not found). Immutable.
 */
public record LayerContents(long sequenceNo, @Nullable Layer layer, List<MapObject> objects) {
  public LayerContents {
    objects = List.copyOf(objects);
  }
}

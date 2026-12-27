package dev.emcc.ecore.layers;

import dev.emcc.ecore.store.ImportTargets;
import dev.emcc.ecore.store.Workspaces;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.ChangeRequest;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.ExternalRef;
import dev.emcc.sdk.model.LayerContent;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Operation;
import dev.emcc.sdk.model.Relation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * The change requests that apply a layer file (ADR-0074 points 4 to 7), in order: the layer, unlocked;
 * its objects; with the ids kept, the deletes of the layer's objects the file lacks; and the lock, if
 * the file's layer is locked. Every request is the importing user's, from {@code core}. Pure.
 */
public final class LayerImportPlan {

  /** How the file is applied (owner AQT C: the user chooses each time). */
  public enum Mode {
    /** New ids for the layer and every object, the relations inside the file remapped, externalRef dropped. */
    COPY,
    /** The file's ids: importing again updates the layer, and its objects the file lacks are deleted. */
    KEEP_IDS;

    /** {@code copy} or {@code keep-ids}. */
    public String json() {
      return this == COPY ? "copy" : "keep-ids";
    }

    /** The mode of {@code copy} or {@code keep-ids}, or null. */
    public static @Nullable Mode fromJson(@Nullable String text) {
      return "copy".equals(text) ? COPY : "keep-ids".equals(text) ? KEEP_IDS : null;
    }
  }

  /** The requests, and the layer they make or update. */
  public record Plan(UUID layerId, List<ChangeRequest> requests, int created, int updated, int deleted) {
    public Plan {
      requests = List.copyOf(requests);
    }
  }

  private LayerImportPlan() {}

  /**
   * The plan for {@code file}.
   *
   * @param targets the store's answer for the file's ids; only read with {@link Mode#KEEP_IDS}
   * @param workspace where the import goes, whatever the file's layer says (point 7)
   * @param newIds where a copy's ids come from
   */
  public static Plan of(LayerFile file, Mode mode, ImportTargets targets, String workspace, Actor source, Supplier<UUID> newIds) {
    List<ChangeRequest> requests = new ArrayList<>();
    LayerContent fileLayer = file.layer();
    LayerContent layer = fileLayer.inWorkspace(Workspaces.VIEW.equals(workspace) ? null : workspace).withLocked(null);
    boolean keep = mode == Mode.KEEP_IDS;
    UUID layerId = keep ? file.layerId() : newIds.get();
    Map<UUID, UUID> ids = new HashMap<>();
    ids.put(file.layerId(), layerId);
    for (LayerFile.Entry e : file.objects()) {
      ids.put(e.id(), keep ? e.id() : newIds.get());
    }
    if (keep && targets.layer() != null) {
      requests.add(new ChangeRequest(UUID.randomUUID(), EntityType.LAYER, Operation.UPDATE, layerId, targets.layer().version(),
          layer, null, source));
    } else {
      requests.add(ChangeRequest.create(UUID.randomUUID(), layerId, layer, source));
    }
    Map<UUID, MapObject> stored = new HashMap<>();
    if (keep) {
      targets.layerObjects().forEach(o -> stored.put(o.id(), o));
    }
    int created = 0;
    int updated = 0;
    for (LayerFile.Entry e : file.objects()) {
      UUID id = ids.get(e.id());
      MapObjectContent content = keep ? e.content() : remapped(e.content(), layerId, ids);
      MapObject existing = stored.get(id);
      if (existing != null) {
        if (!targets.unchanged().contains(id)) {
          requests.add(ChangeRequest.update(UUID.randomUUID(), id, existing.version(), content, source));
          updated++;
        }
        continue;
      }
      ExternalRef ref = keep ? e.meta().externalRef() : null;
      requests.add(ref == null || targets.refsHeldElsewhere().contains(ref)
          ? ChangeRequest.create(UUID.randomUUID(), id, content, source)
          : ChangeRequest.create(UUID.randomUUID(), id, content, ref, source));
      created++;
    }
    int deleted = 0;
    if (keep) {
      Set<UUID> inFile = new HashSet<>(ids.values());
      for (MapObject o : targets.layerObjects()) {
        if (!inFile.contains(o.id())) {
          requests.add(ChangeRequest.delete(UUID.randomUUID(), EntityType.OBJECT, o.id(), o.version(), source));
          deleted++;
        }
      }
    }
    if (fileLayer.isLocked()) { // locked after its objects (point 6)
      requests.add(new ChangeRequest(UUID.randomUUID(), EntityType.LAYER, Operation.UPDATE, layerId, null,
          layer.withLocked(Boolean.TRUE), null, source));
    }
    return new Plan(layerId, requests, created, updated, deleted);
  }

  /** A copy's content: in the new layer, with the relations to objects of the file pointing at their copies. */
  static MapObjectContent remapped(MapObjectContent c, UUID layerId, Map<UUID, UUID> ids) {
    List<Relation> relations = c.relations().stream().map(r -> new Relation(r.kind(), ids.getOrDefault(r.objectId(), r.objectId())))
        .toList();
    return new MapObjectContent(c.type(), c.dataType(), c.dataSource(), c.time(), layerId, c.geometry(), c.symbol(), c.style(),
        c.properties(), c.label(), c.extensions(), c.fieldSets(), relations, c.text(), c.displayClass());
  }
}

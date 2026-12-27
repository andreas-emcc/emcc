package dev.emcc.ecore.layers;

import dev.emcc.ecore.store.ImportTargets;
import dev.emcc.ecore.store.Requester;
import dev.emcc.ecore.store.Workspaces;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.ExternalRef;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Relation;
import dev.emcc.sdk.model.SecurityLabel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * What the import dialog shows before anything is applied (ADR-0074 point 3): the counts, the highest
 * classification, the warnings, and for each mode whether it can go on. Immutable.
 *
 * @param layerName the file's layer's name
 * @param objects how many objects the file holds
 * @param highestClassification per policy, the higher of the file's own and what its labels give
 * @param warnings what is imported with a warning: plugins not installed or of other versions,
 *     undeclared data types, relation kinds and field sets, annotations
 * @param copy the copy's outcome
 * @param keepIds the outcome with the ids kept
 */
public record ImportPreview(String layerName, int objects, List<LayerFile.Classification> highestClassification,
    List<String> warnings, Copy copy, KeepIds keepIds) {

  /** The most names a warning lists before "and n more". */
  static final int MAX_NAMES = 10;

  /** A copy: its refusal or null, and how many external identities it drops (they must be unique). */
  public record Copy(@Nullable String refusal, int externalRefsDropped) {}

  /**
   * The ids kept: its refusal or null; the ids of other layers' objects that refuse it, listed where the
   * user may see their layers, else only counted in {@code hiddenIds}; whether the layer exists; what
   * would be new, changed, unchanged and removed; the external identities dropped since other objects hold them.
   */
  public record KeepIds(@Nullable String refusal, List<UUID> otherLayersIds, int hiddenIds, boolean layerExists, int created,
      int changed, int unchanged, int removed, int externalRefsDropped) {
    public KeepIds {
      otherLayersIds = List.copyOf(otherLayersIds);
    }
  }

  /** What the installed emcc knows, for the warnings. */
  public record Known(Map<String, String> pluginVersions, Predicate<String> dataType, Predicate<String> relationKind,
      Predicate<String> fieldSet) {}

  public ImportPreview {
    highestClassification = List.copyOf(highestClassification);
    warnings = List.copyOf(warnings);
  }

  /**
   * The preview of {@code file} for {@code user}, importing into {@code workspace}.
   *
   * @param targets the store's answer for the file's ids (ADR-0074 point 5)
   */
  public static ImportPreview of(LayerFile file, ImportTargets targets, Requester.User user, String workspace, Workspaces workspaces,
      Known known, Classifications classifications) {
    List<SecurityLabel> labels = new ArrayList<>();
    labels.add(file.layer().label());
    file.objects().forEach(e -> labels.add(e.content().label()));
    List<LayerFile.Classification> highest = classifications.higher(file.highestClassification(), classifications.highest(labels));
    String rights = rightsRefusal(user, workspace, workspaces);
    int refs = (int) file.objects().stream().filter(e -> e.meta().externalRef() != null).count();
    Copy copy = new Copy(rights, refs);
    return new ImportPreview(file.layer().name(), file.objects().size(), highest, warnings(file, known),
        copy, keepIds(file, targets, user, workspace, workspaces, rights));
  }

  /** Why {@code user} may not import into {@code workspace} at all, or null: it must see it and may edit layers and objects there. */
  public static @Nullable String rightsRefusal(Requester.User user, String workspace, Workspaces workspaces) {
    if (!workspaces.isKnown(workspace) || !workspaces.maySee(user, workspace)) {
      return "there is no workspace " + workspace;
    }
    String layers = workspaces.refusal(user, EntityType.LAYER, workspace);
    return layers != null ? layers : workspaces.refusal(user, EntityType.OBJECT, workspace);
  }

  private static KeepIds keepIds(LayerFile file, ImportTargets targets, Requester.User user, String workspace,
      Workspaces workspaces, @Nullable String rights) {
    List<UUID> listed = new ArrayList<>();
    int hidden = 0;
    for (LayerFile.Entry e : file.objects()) {
      ImportTargets.Holder holder = targets.elsewhere().get(e.id());
      if (holder != null) {
        if (workspaces.maySee(user, holder.workspace())) {
          listed.add(e.id());
        } else {
          hidden++;
        }
      }
    }
    var layer = targets.layer();
    String refusal = rights;
    if (refusal == null && layer != null) {
      String in = Workspaces.ofLayer(layer.content().workspace());
      if (!in.equals(workspace)) {
        refusal = workspaces.maySee(user, in) ? "the layer " + layer.content().name() + " with the file's id is in the workspace " + in
            : "the file's layer id is taken by a layer in another workspace";
      } else if (layer.content().isLocked()) {
        refusal = "the layer " + layer.content().name() + " is locked; unlock it first";
      }
    }
    int others = listed.size() + hidden;
    if (refusal == null && others > 0) {
      refusal = others + (others == 1 ? " object of the file is an object of another layer" : " objects of the file are objects of other layers")
          + (hidden > 0 ? " (" + hidden + " in layers you cannot see)" : "");
    }
    TreeSet<UUID> inFile = new TreeSet<>();
    file.objects().forEach(e -> inFile.add(e.id()));
    int existing = 0;
    int removed = 0;
    for (var o : targets.layerObjects()) {
      if (inFile.contains(o.id())) {
        existing++;
      } else {
        removed++;
      }
    }
    int unchanged = targets.unchanged().size();
    int dropped = (int) file.objects().stream().map(e -> e.meta().externalRef()).filter(Objects::nonNull)
        .filter(r -> targets.refsHeldElsewhere().contains(r)).count();
    return new KeepIds(refusal, listed.subList(0, Math.min(LayerFileReader.MAX_PROBLEMS, listed.size())), hidden, layer != null,
        file.objects().size() - existing - others, existing - unchanged, unchanged, removed, dropped);
  }

  private static List<String> warnings(LayerFile file, Known known) {
    List<String> warnings = new ArrayList<>();
    TreeSet<String> namespaces = new TreeSet<>(file.layer().extensions().namespaces().keySet());
    TreeSet<String> dataTypes = new TreeSet<>();
    TreeSet<String> kinds = new TreeSet<>();
    TreeSet<String> sets = new TreeSet<>();
    int annotations = 0;
    for (LayerFile.Entry e : file.objects()) {
      MapObjectContent c = e.content();
      namespaces.addAll(c.extensions().namespaces().keySet());
      if (!known.dataType().test(c.dataType())) {
        dataTypes.add(c.dataType());
      }
      for (Relation r : c.relations()) {
        if (!known.relationKind().test(r.kind())) {
          kinds.add(r.kind());
        }
      }
      c.fieldSets().stream().filter(s -> !known.fieldSet().test(s)).forEach(sets::add);
      annotations += e.annotations();
    }
    TreeSet<String> missing = new TreeSet<>(namespaces);
    file.plugins().forEach(p -> missing.add(p.id()));
    missing.removeIf(known.pluginVersions()::containsKey);
    if (!missing.isEmpty()) {
      warnings.add("Plugins not installed here: " + names(missing) + ". Their data is kept untouched.");
    }
    List<String> versions = new ArrayList<>();
    for (LayerFile.Plugin p : file.plugins()) {
      String here = known.pluginVersions().get(p.id());
      if (here != null && p.version() != null && !here.equals(p.version())) {
        versions.add(p.id() + " " + p.version() + " (here " + here + ")");
      }
    }
    if (!versions.isEmpty()) {
      warnings.add("Written with other plugin versions: " + names(versions) + ".");
    }
    if (!dataTypes.isEmpty()) {
      warnings.add("Data types no plugin here declares: " + names(dataTypes) + ". They get the default behaviour.");
    }
    if (!kinds.isEmpty()) {
      warnings.add("Relation kinds no plugin here declares: " + names(kinds) + ".");
    }
    if (!sets.isEmpty()) {
      warnings.add("Field sets no plugin here declares: " + names(sets) + ".");
    }
    if (annotations > 0) {
      warnings.add(annotations + (annotations == 1 ? " annotation" : " annotations") + " in the file: this version keeps none.");
    }
    return warnings;
  }

  private static String names(java.util.Collection<String> names) {
    List<String> list = new ArrayList<>(names);
    return list.size() <= MAX_NAMES ? String.join(", ", list)
        : String.join(", ", list.subList(0, MAX_NAMES)) + " and " + (list.size() - MAX_NAMES) + " more";
  }

  /** The external identities of the file's objects, for the store's check. */
  public static java.util.Set<ExternalRef> externalRefs(LayerFile file) {
    java.util.Set<ExternalRef> refs = new java.util.HashSet<>();
    file.objects().forEach(e -> {
      if (e.meta().externalRef() != null) {
        refs.add(e.meta().externalRef());
      }
    });
    return refs;
  }
}

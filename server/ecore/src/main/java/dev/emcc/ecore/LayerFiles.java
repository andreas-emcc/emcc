package dev.emcc.ecore;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.layers.Classifications;
import dev.emcc.ecore.layers.ImportGate;
import dev.emcc.ecore.layers.ImportPreview;
import dev.emcc.ecore.layers.LayerFile;
import dev.emcc.ecore.layers.LayerFileLimits;
import dev.emcc.ecore.layers.LayerFileReader;
import dev.emcc.ecore.layers.LayerFileWriter;
import dev.emcc.ecore.layers.LayerImportPlan;
import dev.emcc.ecore.layers.LayerImports;
import dev.emcc.ecore.plugin.PluginHost;
import dev.emcc.ecore.runtime.WorkerHandle;
import dev.emcc.ecore.store.DataTypes;
import dev.emcc.ecore.store.DeclaredFields;
import dev.emcc.ecore.store.ImportTargets;
import dev.emcc.ecore.store.LayerContents;
import dev.emcc.ecore.store.Requester;
import dev.emcc.ecore.store.StoreMsg;
import dev.emcc.ecore.store.Workspaces;
import dev.emcc.sdk.model.Ids;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.MapObjectContent;
import java.io.OutputStream;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Layer files (ADR-0074, M12 C4), for the edge: a layer's export and the two-step import of a file,
 * checked whole first and then applied as a job ({@link LayerImports}) through ECore's import path in
 * the object store. Every call is a user's: what is in a workspace the user may not see does not
 * exist. The calls wait for the store (at most {@link #STORE_TIMEOUT}); they run on the edge's threads.
 */
public final class LayerFiles {

  /** How long a call waits for the object store or the jobs. */
  static final Duration STORE_TIMEOUT = Duration.ofSeconds(30);
  /** Who an import's changes come from, with the importing user. */
  static final String SOURCE = "core";

  private static final Logger LOG = LoggerFactory.getLogger(LayerFiles.class);

  /** What the export dialog shows before saving: the layer's name, its object count and the highest classification. */
  public record Summary(String name, int objects, List<LayerFile.Classification> highestClassification) {}

  /** Why a call is refused. */
  public enum Why {
    /** The chosen mode cannot be applied (the rights, the layer, other layers' ids). */
    REFUSED,
    /** The limit of imports at once: try again when one ends. */
    BUSY,
    /** The object store or the imports did not answer in time: try again. */
    UNAVAILABLE
  }

  /** A refusal the user can act on. */
  public static final class Refused extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final Why why;

    Refused(String message, Why why) {
      super(message);
      this.why = why;
    }

    public Why why() {
      return why;
    }
  }

  /** A job started: its id, and the plan's counts. */
  public record Started(String jobId, UUID layerId, int changes) {}

  private final ModelJson json;
  private final WorkerHandle<StoreMsg> store;
  private final WorkerHandle<LayerImports.Msg> imports;
  private final Workspaces workspaces;
  private final PluginHost plugins;
  private final DataTypes dataTypes;
  private final DeclaredFields declaredFields;
  private final Classifications classifications;
  private final LayerFileLimits limits;
  /** SEC-062: the most JSON values one file may hold, from {@code limits} and the heap. */
  private final long maxValues;
  /** SEC-062: the checks and imports that run, each counted from before its file is read. */
  private final ImportGate gate;
  private final Clock clock;

  LayerFiles(ModelJson json, WorkerHandle<StoreMsg> store, WorkerHandle<LayerImports.Msg> imports, Workspaces workspaces,
      PluginHost plugins, DataTypes dataTypes, DeclaredFields declaredFields, Map<String, List<String>> classificationOrders,
      LayerFileLimits limits, Clock clock) {
    this.json = json;
    this.store = store;
    this.imports = imports;
    this.workspaces = workspaces;
    this.plugins = plugins;
    this.dataTypes = dataTypes;
    this.declaredFields = declaredFields;
    this.classifications = new Classifications(classificationOrders);
    this.limits = limits;
    this.maxValues = limits.valuesOnHeap(Runtime.getRuntime().maxMemory());
    LOG.info("Layer files: at most {} JSON values a file (emc2.layer-files.max-values {}, heap {} MB, {} imports at once)", maxValues,
        limits.maxValues(), Runtime.getRuntime().maxMemory() >> 20, limits.onServer());
    this.gate = new ImportGate(limits.perUser(), limits.onServer());
    this.clock = clock;
  }

  /**
   * SEC-062: why {@code user} may not import into {@code workspace} at all, or null; the edge asks before it reads a
   * file, so that a user who may not edit layers and objects there is refused at once.
   */
  public @Nullable String importRefusal(Requester.User user, String workspace) {
    return ImportPreview.rightsRefusal(user, workspace, workspaces);
  }

  /**
   * SEC-062: a place for a check or an import of {@code user}'s, taken before the edge reads the file: at most {@code
   * imports-per-user} for a user and {@code imports-on-server} in all, checks and running imports together. The caller
   * releases it when a check ends or a start fails; a started import's job releases it when it ends.
   *
   * @throws Refused ({@link Why#BUSY}) if there is none
   */
  public ImportGate.Pass enter(Requester.User user) {
    ImportGate.Entry entry = gate.enter(user.id());
    if (entry.pass() != null) {
      return entry.pass();
    }
    throw entry.busy() == ImportGate.Busy.USER
        ? new Refused("a check or an import of yours is running; try again when it ends", Why.BUSY)
        : new Refused("the server runs as many layer checks and imports as it allows; try again when one ends", Why.BUSY);
  }

  /** The limits, for the edge's size check before it reads a file. */
  public LayerFileLimits limits() {
    return limits;
  }

  /** The layer {@code layerId} and its objects as {@code user} may see it, or {@code null} (not found). */
  public @Nullable LayerContents contents(UUID layerId, Requester.User user) {
    FutureReply<LayerContents> reply = new FutureReply<>();
    store.send(new StoreMsg.GetLayerContents(layerId, workspaces.visibleTo(user), reply));
    LayerContents contents = reply.await(STORE_TIMEOUT);
    if (contents == null) {
      throw new Refused("the object store did not answer; try again", Why.UNAVAILABLE);
    }
    return contents.layer() == null ? null : contents;
  }

  /** The export dialog's summary, or {@code null} (not found). */
  public @Nullable Summary summary(UUID layerId, Requester.User user) {
    LayerContents contents = contents(layerId, user);
    if (contents == null || contents.layer() == null) {
      return null;
    }
    return new Summary(contents.layer().content().name(), contents.objects().size(),
        writer().highest(contents.layer(), contents.objects()));
  }

  /** The file's name: {@code <layer name>.emcc-layer.json}, the name made safe for a file system. */
  public static String fileName(String layerName) {
    String safe = layerName.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip();
    if (safe.length() > 100) {
      safe = safe.substring(0, 100).strip();
    }
    return (safe.isEmpty() || safe.matches("\\.+") ? "layer" : safe) + ".emcc-layer.json";
  }

  /** Writes the file of {@code contents} to {@code out} and logs the export (ADR-0074 point 2). */
  public void export(LayerContents contents, Requester.User user, OutputStream out) {
    var layer = java.util.Objects.requireNonNull(contents.layer(), "the layer");
    LayerFileWriter writer = writer();
    LOG.info("Layer export by {}: the layer {} ({}), {} objects, highest classification {}", user.id(), layer.content().name(),
        layer.id(), contents.objects().size(), writer.highest(layer, contents.objects()).stream()
            .map(c -> c.policy() + " " + c.classification()).collect(java.util.stream.Collectors.joining(", ")));
    writer.write(contents, pluginVersions(), clock.instant(), out);
  }

  /** The preview of a file imported into {@code workspace} by {@code user}; throws {@link LayerFileReader.Refused}. */
  public ImportPreview check(String text, Requester.User user, String workspace) {
    LayerFile file = reader().read(text);
    return ImportPreview.of(file, targets(file), user, workspace, workspaces, known(), classifications);
  }

  /**
   * Checks the file again and starts its import into {@code workspace} as {@code mode}. On success the job holds {@code pass}
   * until it ends; otherwise the caller releases it. Throws {@link
   * LayerFileReader.Refused} for the file, {@link Refused} for the mode, the rights or the limits.
   */
  public Started start(String text, Requester.User user, String workspace, LayerImportPlan.Mode mode, ImportGate.Pass pass) {
    LayerFile file = reader().read(text);
    ImportTargets targets = targets(file);
    ImportPreview preview = ImportPreview.of(file, targets, user, workspace, workspaces, known(), classifications);
    String refusal = mode == LayerImportPlan.Mode.COPY ? preview.copy().refusal() : preview.keepIds().refusal();
    if (refusal != null) {
      throw new Refused(refusal, Why.REFUSED);
    }
    LayerImportPlan.Plan plan = LayerImportPlan.of(file, mode, targets, workspace, new Actor(SOURCE, user.id(), null), Ids::uuidV7);
    FutureReply<String> reply = new FutureReply<>();
    imports.send(new LayerImports.Start(user, file.layer().name(), mode, plan, reply, pass::release));
    String id = reply.await(STORE_TIMEOUT);
    if (id == null) {
      String why = reply.failure();
      if (LayerImports.BUSY_USER.equals(why)) {
        throw new Refused("an import of yours is running; try again when it ends", Why.BUSY);
      }
      if (LayerImports.BUSY_SERVER.equals(why)) {
        throw new Refused("the server runs as many imports as it allows; try again when one ends", Why.BUSY);
      }
      throw new Refused("the imports did not answer; try again", Why.UNAVAILABLE);
    }
    return new Started(id, plan.layerId(), plan.requests().size());
  }

  /** A job's status for its user, or {@code null}: no such job of the user's. */
  public LayerImports.@Nullable JobStatus status(String jobId, Requester.User user) {
    FutureReply<List<LayerImports.JobStatus>> reply = new FutureReply<>();
    imports.send(new LayerImports.Get(jobId, user.id(), reply));
    List<LayerImports.JobStatus> status = reply.await(STORE_TIMEOUT);
    if (status == null) {
      throw new Refused("the imports did not answer; try again", Why.UNAVAILABLE);
    }
    return status.isEmpty() ? null : status.getFirst();
  }

  private ImportTargets targets(LayerFile file) {
    Map<UUID, MapObjectContent> objects = new LinkedHashMap<>();
    file.objects().forEach(e -> objects.put(e.id(), e.content()));
    FutureReply<ImportTargets> reply = new FutureReply<>();
    store.send(new StoreMsg.CheckImport(file.layerId(), objects, ImportPreview.externalRefs(file), reply));
    ImportTargets targets = reply.await(STORE_TIMEOUT);
    if (targets == null) {
      throw new Refused("the object store did not answer; try again", Why.UNAVAILABLE);
    }
    return targets;
  }

  private ImportPreview.Known known() {
    return new ImportPreview.Known(pluginVersions(), dataTypes::isAvailable, declaredFields::isRelationKind, declaredFields::isFieldSet);
  }

  /** Each installed plugin's version, by id. */
  private Map<String, String> pluginVersions() {
    Map<String, String> versions = new LinkedHashMap<>();
    for (PluginHost.PluginInfo p : plugins.plugins()) {
      if (p.manifest() != null) {
        versions.put(p.id(), p.manifest().version());
      }
    }
    return versions;
  }

  private LayerFileReader reader() {
    return new LayerFileReader(json, limits.maxObjects(), limits.maxDepth(), maxValues);
  }

  private LayerFileWriter writer() {
    return new LayerFileWriter(json, classifications);
  }
}

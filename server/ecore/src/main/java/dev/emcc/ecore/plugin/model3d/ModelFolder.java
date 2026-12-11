package dev.emcc.ecore.plugin.model3d;

import dev.emcc.ecore.json.InvalidDocumentException;
import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.json.ModelSchemas.Document;
import dev.emcc.ecore.json.Problem;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model3d.Mesh;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelLibrary;
import dev.emcc.sdk.model3d.ModelTable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * An admin's 3D models folder (CR-0063 parts 1 and 4; ADR-0067): read once at ECore's start, before any plugin starts,
 * into a library over the shipped models. ADR-0049 point 4's folder rules, by analogy: the path only from the admin's
 * settings ({@code emc2.models.directory}), only read, nothing outside it opened, shown in the Monitor.
 *
 * <ul>
 *   <li><b>What is read:</b> the files directly in the folder, no subfolders: each {@code <id>.glb} (by {@link
 *       GlbReader}'s limits, at most {@link GlbReader#MAX_FILE_BYTES} read) and {@code models.json} (at most {@value
 *       #MAX_TABLE_BYTES} bytes, against {@code model-table.schema.json}). Other files are left alone. Every file's
 *       real path (symbolic links followed) must lie in the folder's real path, else it is refused unopened.
 *   <li><b>The library:</b> the shipped models, an admin's file with a shipped id replacing that model; the ids the
 *       shipped ones in their order, then the admin's new ones by name. {@code forSymbol} reads the admin's rules first,
 *       then the shipped table ({@link ModelTable#modelId(List, Symbol)}).
 *   <li><b>Refusals</b> never stop ECore: a refused file is left out (a shipped model of its id stays); a refused
 *       {@code models.json} leaves the shipped table only; a rule naming a model the library lacks is left out. Each is
 *       logged as a warning and listed in the Monitor's "3D models".
 * </ul>
 */
public final class ModelFolder {

  private static final Logger LOG = LoggerFactory.getLogger(ModelFolder.class);

  /** The mapping file's name. */
  public static final String TABLE = "models.json";
  /** The mapping file's limit (CR-0063 part 4, owner AQH A). */
  public static final int MAX_TABLE_BYTES = 256 * 1024;
  /** The mapping file's format version this ECore reads. */
  static final int TABLE_VERSION = 1;
  private static final int TABLE_DEPTH = 16;
  private static final String GLB = ".glb";

  /**
   * Where the admin's folder is.
   *
   * @param folder the folder, or null: none (the shipped models only; tests)
   * @param set whether the admin set it; a missing folder the admin did not set (the default) is no problem
   */
  public record Choice(@Nullable Path folder, boolean set) {
    /** No folder: the shipped models only. */
    public static final Choice NONE = new Choice(null, false);
  }

  /** The folder's state: {@code NONE} (no folder configured), {@code MISSING}, {@code UNREADABLE} or {@code READ}. */
  public static final String NONE = "NONE";
  public static final String MISSING = "MISSING";
  public static final String UNREADABLE = "UNREADABLE";
  public static final String READ = "READ";

  /**
   * What the Monitor's "3D models" line shows (CR-0063 part 4).
   *
   * @param folder the folder's path as set, or null
   * @param state {@link #NONE}, {@link #MISSING}, {@link #UNREADABLE} or {@link #READ}
   * @param readAtMillis when the folder was read
   * @param shipped the shipped models in the library that no admin's file replaced
   * @param admins the admin's models in the library, replacements included
   * @param rules the admin's rules in use
   * @param bytes the library's GLB files' bytes together
   * @param models each model of the library, in its order
   * @param refused each refused file, rule or folder, with its reason
   */
  public record Report(@Nullable String folder, String state, long readAtMillis, int shipped, int admins, int rules, long bytes,
      List<Model> models, List<Refusal> refused) {
    public Report {
      models = List.copyOf(models);
      refused = List.copyOf(refused);
    }
  }

  /** No library read yet (a Monitor without ECore's start, in tests). */
  public static final Report EMPTY = new Report(null, NONE, 0, 0, 0, 0, 0, List.of(), List.of());

  /** A model of the library:{@code source} {@code shipped} or {@code admin}; its size in metres; its file's bytes. */
  public record Model(String id, String source, double length, double width, double height, long bytes) {}

  /** A refused file ({@code tank.glb}), rule ({@code models.json/symbols/3}) or folder, and why, in English. */
  public record Refusal(String what, String reason) {}

  /** The library and its report. */
  public record Loaded(ModelLibrary library, Report report) {}

  private record Entry(Model3d model, Bytes glb, String source) {}

  private ModelFolder() {}

  /** Reads {@code choice}'s folder over {@code shipped}; never throws for the folder's content. */
  public static Loaded read(Choice choice, ModelLibrary shipped, ModelJson json, Clock clock) {
    Map<String, Entry> entries = new LinkedHashMap<>();
    for (String id : shipped.ids()) {
      Model3d m = shipped.model(id);
      Bytes glb = shipped.glb(id);
      if (m != null && glb != null) {
        entries.put(id, new Entry(m, glb, "shipped"));
      }
    }
    List<Refusal> refused = new ArrayList<>();
    List<ModelTable.Rule> rules = List.of();
    long at = clock.millis();
    Path folder = choice.folder();
    String state;
    if (folder == null) {
      state = NONE;
    } else {
      state = READ;
      Path real = null;
      try {
        real = folder.toRealPath();
        if (!Files.isDirectory(real)) {
          state = UNREADABLE;
          refuse(refused, folder.toString(), "it is not a folder");
          real = null;
        }
      } catch (NoSuchFileException e) {
        state = MISSING;
        if (choice.set()) {
          refuse(refused, folder.toString(), "the folder does not exist");
        } else {
          LOG.info("3D models: no folder {}; the shipped models only", folder);
        }
      } catch (IOException | SecurityException e) {
        state = UNREADABLE;
        refuse(refused, folder.toString(), "the folder cannot be read: " + e);
      }
      if (real != null) {
        try {
          rules = readFolder(real, entries, refused, json);
        } catch (IOException | SecurityException e) {
          state = UNREADABLE;
          refuse(refused, folder.toString(), "the folder cannot be listed: " + e);
        }
      }
    }
    Library library = new Library(entries, rules);
    List<Model> models = new ArrayList<>();
    long bytes = 0;
    int shippedCount = 0;
    for (String id : library.ids()) {
      Entry e = Objects.requireNonNull(entries.get(id));
      Mesh m = e.model().full();
      models.add(new Model(id, e.source(), m.maxY() - m.minY(), m.maxX() - m.minX(), m.maxZ() - m.minZ(), e.glb().size()));
      bytes += e.glb().size();
      if (e.source().equals("shipped")) {
        shippedCount++;
      }
    }
    Report report = new Report(folder == null ? null : folder.toString(), state, at, shippedCount, models.size() - shippedCount,
        rules.size(), bytes, models, refused);
    LOG.info("3D models: {} shipped, {} of the admin's, {} rules{}: {}", report.shipped(), report.admins(), report.rules(),
        folder == null ? "" : " (folder " + folder + ", " + state + ")", library.ids());
    return new Loaded(library, report);
  }

  /** The folder's files into {@code entries}; the admin's rules that name a model of the library. */
  private static List<ModelTable.Rule> readFolder(Path real, Map<String, Entry> entries, List<Refusal> refused, ModelJson json)
      throws IOException {
    List<Path> files;
    try (Stream<Path> list = Files.list(real)) {
      files = list.sorted().toList();
    }
    Map<String, Entry> admins = new TreeMap<>();
    byte @Nullable [] table = null;
    for (Path p : files) {
      String name = p.getFileName().toString();
      boolean glb = name.endsWith(GLB); // CR-0063: *.glb, as written
      if (!glb && !name.equals(TABLE)) {
        continue; // e.g. the release's readme
      }
      Path file;
      try {
        file = p.toRealPath();
      } catch (IOException | SecurityException e) {
        refuse(refused, name, "it cannot be read: " + e);
        continue;
      }
      if (!file.startsWith(real)) {
        refuse(refused, name, "it resolves outside the folder");
        continue;
      }
      if (!Files.isRegularFile(file)) {
        refuse(refused, name, "it is not a file");
        continue;
      }
      if (!glb) {
        table = readCapped(file, MAX_TABLE_BYTES, name, refused);
        continue;
      }
      String id = name.substring(0, name.length() - GLB.length());
      try {
        Model3d.checkId(id);
      } catch (IllegalArgumentException e) {
        refuse(refused, name, "its name is no model id (lower-case words joined by -, at most " + Model3d.MAX_ID_LENGTH
            + " characters, then .glb)");
        continue;
      }
      byte @Nullable [] data = readCapped(file, GlbReader.MAX_FILE_BYTES, name, refused);
      if (data == null) {
        continue;
      }
      try {
        admins.put(id, new Entry(ShippedModels.model(id, data), Bytes.of(data), "admin"));
      } catch (GlbReader.Refused | RuntimeException e) {
        refuse(refused, name, String.valueOf(e.getMessage()));
      }
    }
    entries.putAll(admins); // a shipped id keeps its place; new ids follow by name
    return table == null ? List.of() : rules(table, entries.keySet(), refused, json);
  }

  /** The file's bytes, or null (refused) when it is larger than {@code cap} or cannot be read. */
  private static byte @Nullable [] readCapped(Path file, int cap, String name, List<Refusal> refused) {
    try (InputStream in = Files.newInputStream(file)) {
      byte[] data = in.readNBytes(cap + 1);
      if (data.length > cap) {
        refuse(refused, name, "it is larger than " + cap + " bytes");
        return null;
      }
      return data;
    } catch (IOException | SecurityException e) {
      refuse(refused, name, "it cannot be read: " + e);
      return null;
    }
  }

  /** The table's rules, those naming a model of the library; the whole file refused if it is not a valid table. */
  static List<ModelTable.Rule> rules(byte[] table, Set<String> ids, List<Refusal> refused, ModelJson json) {
    JsonNode tree;
    try {
      tree = json.parse(new String(table, StandardCharsets.UTF_8), TABLE_DEPTH);
    } catch (InvalidDocumentException e) {
      refuse(refused, TABLE, "not JSON: " + problems(e.problems()) + "; the shipped table only");
      return List.of();
    }
    JsonNode version = tree.get("version");
    if (version != null && version.isIntegralNumber() && version.asLong() > TABLE_VERSION) {
      refuse(refused, TABLE, "its version " + version.asLong() + " is newer than this emcc reads (" + TABLE_VERSION
          + "); the shipped table only");
      return List.of();
    }
    List<Problem> problems = json.validate(Document.MODEL_TABLE, tree);
    if (!problems.isEmpty()) {
      refuse(refused, TABLE, "not a valid table: " + problems(problems) + "; the shipped table only");
      return List.of();
    }
    List<ModelTable.Rule> rules = new ArrayList<>();
    JsonNode symbols = tree.get("symbols");
    for (int i = 0; i < symbols.size(); i++) {
      JsonNode r = symbols.get(i);
      String model = r.get("model").asString();
      if (!ids.contains(model)) {
        refuse(refused, TABLE + "/symbols/" + i, "no model " + model + " in the library; the rule is left out");
        continue;
      }
      Set<Character> identities = new LinkedHashSet<>();
      JsonNode identity = r.get("identity");
      if (identity != null) {
        identity.forEach(d -> identities.add(d.asString().charAt(0)));
      }
      rules.add(new ModelTable.Rule(r.get("symbolSet").asString(), r.get("entity").asString(), identities, model));
    }
    return List.copyOf(rules);
  }

  /** At most three problems, for the log and the Monitor. */
  private static String problems(List<Problem> problems) {
    StringBuilder s = new StringBuilder();
    for (int i = 0; i < Math.min(3, problems.size()); i++) {
      Problem p = problems.get(i);
      s.append(i == 0 ? "" : "; ").append(p.path().isEmpty() ? "" : p.path() + ": ").append(p.problem());
    }
    if (problems.size() > 3) {
      s.append("; and ").append(problems.size() - 3).append(" more");
    }
    return s.toString();
  }

  private static void refuse(List<Refusal> refused, String what, String reason) {
    LOG.warn("3D models: {} is refused: {}", what, reason);
    refused.add(new Refusal(what, reason));
  }

  /** The library: immutable, a look-up in memory that never reads a file or blocks, usable from any worker. */
  private static final class Library implements ModelLibrary {
    private final Map<String, Entry> entries;
    private final List<String> ids;
    private final List<ModelTable.Rule> rules;

    Library(Map<String, Entry> entries, List<ModelTable.Rule> rules) {
      this.entries = Map.copyOf(entries);
      this.ids = List.copyOf(entries.keySet());
      this.rules = List.copyOf(rules);
    }

    @Override
    public @Nullable Model3d forSymbol(Symbol symbol) {
      String id = ModelTable.modelId(rules, Objects.requireNonNull(symbol, "symbol"));
      return id == null ? null : model(id);
    }

    @Override
    public @Nullable Model3d model(String id) {
      Entry e = entries.get(Objects.requireNonNull(id, "id"));
      return e == null ? null : e.model();
    }

    @Override
    public List<String> ids() {
      return ids;
    }

    @Override
    public @Nullable Bytes glb(String id) {
      Entry e = entries.get(Objects.requireNonNull(id, "id"));
      return e == null ? null : e.glb();
    }

    @Override
    public String toString() {
      return "ModelFolder.Library" + ids + " with " + rules.size() + " rules";
    }
  }
}

package dev.emcc.app;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.json.Problem;
import dev.emcc.ecore.persistence.ConfigStore;
import dev.emcc.ecore.persistence.DataFolderLock;
import dev.emcc.ecore.persistence.FileStore;
import dev.emcc.ecore.persistence.PictureStoreChoice;
import dev.emcc.ecore.persistence.PluginCacheStore;
import dev.emcc.ecore.persistence.PostgresPictureStore;
import dev.emcc.ecore.persistence.ReleaseMarker;
import dev.emcc.ecore.persistence.UserDocumentStore;
import dev.emcc.ecore.plugin.PluginHost;
import dev.emcc.ecore.plugin.PluginManifest;
import dev.emcc.ecore.plugin.PluginSettings;
import dev.emcc.ecore.plugin.SettingsHook;
import dev.emcc.ecore.store.PictureSnapshot;
import dev.emcc.sdk.json.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.apache.commons.logging.impl.NoOpLog;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * The upgrade tool (ADR-0076 point 2, {@code docs/architecture/upgrade.md} part B, M12 C7): run from a newly unpacked release,
 * it carries an installed emcc's state across from the old emcc folder, which it never changes, so the old folder stays the
 * way back. {@code java -jar app/emc2-app.jar upgrade [--check] [--backup-done] <old folder>}, in the new folder
 * ({@code upgrade.bat} and {@code upgrade.sh}, B2). No Spring context runs; only Spring's settings reader and ECore's own
 * readers.
 *
 * <ol>
 *   <li><b>Checks:</b> the old release is the previous one or one of its point releases; the new folder is freshly unpacked;
 *       the old emcc is stopped (its lock in {@code data/}, else its port; a service that runs from the old folder is stopped
 *       when the tool runs as administrator).
 *   <li><b>The dry run</b> ({@code --check} alone): the new release's code reads the old picture (the files, or the database
 *       read only), {@code ecore-config.json}, every plugin's stored settings against the new manifests, and the users'
 *       documents. Any finding stops the upgrade before anything is written.
 *   <li><b>The copies:</b> {@code data/} without {@code cache/}; {@code settings/credentials/} with the old folder's
 *       permissions; {@code settings/terrain/}, {@code imagery/} and {@code models/} as hard links on one drive; plugins the
 *       new release does not ship; {@code settings/emcc.properties} kept, with the new keys added as comments.
 *   <li><b>The service:</b> as administrator, the old folder's {@code service-uninstall.bat}, then the new folder's
 *       {@code service-install.bat}; otherwise the commands, printed.
 *   <li><b>The report</b> in the new folder's {@code logs/}.
 * </ol>
 */
final class Upgrade {

  static final String COMMAND = "upgrade";
  static final String CHECK = "--check";
  static final String BACKUP_DONE = "--backup-done";
  /** The folders an admin fills and emcc only reads (ADR-0049): linked, not copied, where possible. */
  static final List<String> DECLARED = List.of("terrain", "imagery", "models");
  static final String SHIPPED = "data-shipped";
  /** The UDA's and the ITA's finding (M12): written in the new folder before the first copy, so a second run is refused. */
  static final String UPGRADED = ".upgraded";

  /** Done, or nothing to do. */
  static final int OK = 0;
  /** A finding or a refusal: nothing was written, or a step after the copies failed (the report says which). */
  static final int STOPPED = 1;
  /** The command line is wrong. */
  static final int USAGE = 2;

  static final String USAGE_TEXT = "Usage: upgrade [--check] [--backup-done] <old emcc folder>\n"
      + "  Run it in the new emcc folder. --check only checks: nothing is written. --backup-done: the database's backup\n"
      + "  with pg_dump is made (asked only when the new release changes the database's tables).";

  /** What to do. */
  record Options(Path oldFolder, Path newFolder, boolean check, boolean backupDone) {}

  /** A release's name as {@code version.properties} gives it: {@code M11}, {@code M11.2}, {@code M12-RC1}. */
  record ReleaseName(String name, int milestone, int point) {
    private static final Pattern NAME = Pattern.compile("M(\\d{1,6})(?:\\.(\\d{1,6}))?(?![0-9.]).*");

    static @Nullable ReleaseName parse(@Nullable String name) {
      Matcher m = name == null ? null : NAME.matcher(name);
      if (m == null || !m.matches()) {
        return null;
      }
      return new ReleaseName(name, Integer.parseInt(m.group(1)), m.group(2) == null ? 0 : Integer.parseInt(m.group(2)));
    }

    /** ADR-0076 (ASY A): from the previous release and its point releases, or from an earlier point release of this one. */
    boolean upgradesFrom(ReleaseName old) {
      return old.milestone == milestone - 1 || old.milestone == milestone && old.point < point;
    }
  }

  private final UpgradeSystem system;
  private final Clock clock;
  private final Map<String, String> environment;
  private final PrintStream out;
  private final ModelJson json = new ModelJson();
  private final List<String> report = new ArrayList<>();
  private int findings;
  /** Whether this run stopped the old folder's service, so a stop or failure later starts it again. */
  private boolean stoppedService;

  Upgrade(UpgradeSystem system, Clock clock, Map<String, String> environment, PrintStream out) {
    this.system = system;
    this.clock = clock;
    this.environment = environment;
    this.out = out;
  }

  /** The command line, after {@code upgrade}; the new folder is the one the tool runs in. */
  static int main(String[] args, Path newFolder, UpgradeSystem system, PrintStream out) {
    boolean check = false;
    boolean backup = false;
    Path old = null;
    for (String a : args) {
      if (a.equals(CHECK)) {
        check = true;
      } else if (a.equals(BACKUP_DONE)) {
        backup = true;
      } else if (a.startsWith("-") || old != null) {
        out.println(USAGE_TEXT);
        return USAGE;
      } else {
        old = Path.of(a);
      }
    }
    if (old == null) {
      out.println(USAGE_TEXT);
      return USAGE;
    }
    return new Upgrade(system, Clock.systemDefaultZone(), System.getenv(), out)
        .run(new Options(old.toAbsolutePath().normalize(), newFolder.toAbsolutePath().normalize(), check, backup));
  }

  /** Runs the upgrade, or only its checks; returns the exit code. The report is written in any case. */
  int run(Options o) {
    line("emcc upgrade" + (o.check() ? " check" : "") + ", " + LocalDateTime.now(clock).withNano(0));
    line("  from " + o.oldFolder());
    line("  to   " + o.newFolder());
    int code;
    try {
      code = upgrade(o);
    } catch (IOException | RuntimeException e) {
      line("FAILED: " + e.getMessage());
      line("The old folder is unchanged: unpack the new release again and repeat the upgrade, or go on with the old one.");
      code = STOPPED;
    }
    if (code != OK) {
      startOldServiceAgain();
    }
    // R2: never a report in the old folder, nor in a folder that holds no release
    if (!o.newFolder().equals(o.oldFolder()) && !o.newFolder().startsWith(o.oldFolder()) && release(o.newFolder()) != null) {
      writeReport(o.newFolder());
    }
    return code;
  }

  private int upgrade(Options o) throws IOException {
    Path old = o.oldFolder();
    Path now = o.newFolder();
    // 1. The checks
    if (!Files.isDirectory(old)) {
      return stop("There is no folder " + old + ".");
    }
    if (old.equals(now) || old.startsWith(now) || now.startsWith(old)) {
      return stop("Unpack the new release into a folder of its own, next to the old one, and run its upgrade there.");
    }
    ReleaseName from = ReleaseName.parse(release(old));
    ReleaseName to = ReleaseName.parse(release(now));
    if (to == null) {
      return stop("This folder holds no emcc release (" + named(now) + "): run the upgrade in the unpacked new release.");
    }
    if (from == null) {
      return stop(old + " holds no emcc release (" + named(old) + ").");
    }
    if (!to.upgradesFrom(from)) {
      return stop(to.name() + " upgrades from M" + (to.milestone() - 1) + " and its point releases only, not from "
          + from.name() + ": upgrade one release at a time.");
    }
    line("Releases: " + from.name() + " to " + to.name() + ".");
    if (!o.check() && (Files.exists(now.resolve("data").resolve(ReleaseMarker.FILE)) || Files.exists(now.resolve(SHIPPED))
        || Files.exists(now.resolve(UPGRADED)))) {
      return stop("This folder is not freshly unpacked: it has run, or an upgrade went into it. Unpack the new release into a "
          + "new folder.");
    }

    Binder settings = settings(old);
    Path data = old.resolve(settings.bind("emc2.data.directory", String.class).orElse("data")).normalize();
    if (!data.equals(old.resolve("data"))) {
      return stop("emc2.data.directory names " + data + ": the upgrade carries only the emcc folder's own data/. Move the "
          + "data folder back into the emcc folder and remove the setting, or carry it across by hand.");
    }
    for (String top : List.of("data", "settings", "plugins")) { // SEC-055, the review's F1: never through a linked folder
      Path folder = old.resolve(top);
      if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS) && UpgradeCopies.isLink(folder)) {
        return stop("The old folder's " + top + "/ is a link or junction: the upgrade never follows one. Make it a real folder "
            + "in the old emcc folder, or carry it across by hand.");
      }
    }

    UpgradeSystem.Service service = system.service();
    boolean fromOld = service.exists() && service.runsFrom(old);
    if (running(old, settings) || fromOld && service.running()) {
      if (o.check()) {
        line("Note: the old emcc runs, so the check read its data while it changed.");
      } else if (fromOld && service.running() && system.admin()) {
        line("Stopping the service " + UpgradeSystem.SERVICE + " of the old folder ...");
        if (!system.stopService()) {
          return stop("The service " + UpgradeSystem.SERVICE + " did not stop: stop it in the Services console, then run the "
              + "upgrade again.");
        }
        stoppedService = true;
        if (stillRunning(old, settings)) {
          return stop("Another emcc still runs on the old folder: stop it, then run the upgrade again.");
        }
      } else if (fromOld && service.running()) {
        return stop("The old folder runs as the service " + UpgradeSystem.SERVICE + ": run the upgrade as administrator, so "
            + "it can move the service, or stop the service first (sc stop emcc).");
      } else {
        return stop("The old emcc runs: stop it (Ctrl+C in its window), then run the upgrade again.");
      }
    }

    // 2. The dry run
    line("");
    line("The dry run, with " + to.name() + "'s code:");
    dryRun(old, now, settings, o);
    if (findings > 0) {
      line("");
      line("The upgrade stopped before writing anything: " + findings + (findings == 1 ? " finding" : " findings")
          + " above. Mend them in the old folder, then run the upgrade again.");
      return STOPPED;
    }
    if (o.check()) {
      line("");
      line("The check found nothing that stops the upgrade. Nothing was written.");
      return OK;
    }

    // 3. The copies
    line("");
    line("The copies:");
    Files.writeString(now.resolve(UPGRADED), "An upgrade from " + from.name() + " in " + old + " went into this folder at "
        + java.time.Instant.now() + ". Unpack the release again for another one.\n", StandardCharsets.UTF_8);
    copy(old, now, from, to);
    stoppedService = false; // the copies are done: the service step moves it, or prints how
    // 4. The service
    line("");
    return service(old, now, service, fromOld);
  }

  // ---- The checks ----------------------------------------------------------------------------

  /** The release a folder's {@code version.properties} names; null without one. */
  static @Nullable String release(Path folder) {
    Path file = folder.resolve(ReleaseInfo.VERSION_FILE);
    if (!Files.isRegularFile(file)) {
      return null;
    }
    Properties p = new Properties();
    try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      p.load(in);
    } catch (IOException e) {
      return null;
    }
    return p.getProperty("emcc.version");
  }

  private static String named(Path folder) {
    String name = release(folder);
    return name == null ? "no version.properties with emcc.version" : "version.properties names " + name;
  }

  /** The old folder's settings as its server reads them: its files, under the environment, as {@code start.bat} sees it. */
  private Binder settings(Path old) {
    List<ConfigurationPropertySource> sources = new ArrayList<>();
    ConfigurationPropertySources.from(new SystemEnvironmentPropertySource(
        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, Map.copyOf(environment))).forEach(sources::add);
    sources.add(new MapConfigurationPropertySource(new SettingsFiles(new NoOpLog(), old).values()));
    return new Binder(sources);
  }

  /** After the service's stop: whether an emcc still runs, given its process up to 10 s to end (the review's F5). */
  private boolean stillRunning(Path old, Binder settings) {
    long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < until) {
      quiet = true;
      boolean running;
      try {
        running = running(old, settings);
      } finally {
        quiet = false;
      }
      if (!running) {
        return false;
      }
      try {
        Thread.sleep(500);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      }
    }
    return running(old, settings);
  }

  private boolean quiet;

  /**
   * Whether an emcc runs on the old folder: its lock (from M12); a process that runs from it, whatever its port (the UDA's
   * finding: {@code start.bat -standalone <port>}); else, for M11, which has no lock, the port its settings name.
   */
  private boolean running(Path old, Binder settings) {
    Path data = old.resolve("data");
    boolean locked = Files.isRegularFile(data.resolve(DataFolderLock.FILE));
    if (locked && DataFolderLock.isHeld(data)) {
      return true;
    }
    String process = system.runningIn(old);
    if (process != null) {
      if (!quiet) {
        line("A process runs from the old folder: " + process + ".");
      }
      return true;
    }
    if (locked) {
      return false;
    }
    String host = settings.bind("server.address", String.class).orElse("");
    if (host.isBlank() || host.equals("0.0.0.0") || host.equals("::") || host.equals("[::]")) {
      host = "127.0.0.1";
    }
    return system.answers(host, settings.bind("server.port", Integer.class).orElse(8080));
  }

  // ---- The dry run ---------------------------------------------------------------------------

  private void dryRun(Path old, Path now, Binder settings, Options o) {
    Path data = old.resolve("data");
    // the picture
    PictureStoreChoice choice;
    try {
      choice = settings.bind("emc2.picture", PictureProperties.class).orElse(new PictureProperties(null, null, null)).choice();
    } catch (RuntimeException e) {
      finding("The picture's settings: " + e.getMessage());
      choice = null;
    }
    if (choice != null && choice.database() == null) {
      try {
        // without a data folder there is no picture; FileStore would make the folder (R1: the old folder is never changed)
        PictureSnapshot picture = Files.isDirectory(data) ? new FileStore(data, json).readOnly() : PictureSnapshot.empty();
        line("  The picture (files): " + picture.layers().size() + " layers, " + picture.objects().size() + " objects. OK.");
      } catch (RuntimeException e) {
        finding("The picture (files) cannot be read: " + e.getMessage());
      }
    } else if (choice != null) {
      try {
        PostgresPictureStore.Checked c = new PostgresPictureStore(choice.database(), json, clock).checkReadOnly();
        if (!c.tables()) {
          line("  The picture (PostgreSQL " + choice.database() + "): no tables yet. OK.");
        } else {
          line("  The picture (PostgreSQL " + choice.database() + "): schema version " + c.schemaVersion() + ", " + c.layers()
              + " layers, " + c.objects() + " objects, read only. OK.");
          if (c.localDays() > 0 || c.defaultRows() > 0) { // owner AUZ B: what schema step 2 repairs
            line("  Its event table has " + c.localDays() + " day " + (c.localDays() == 1 ? "partition" : "partitions")
                + " made as a day of this server's time zone, not as the UTC day of its name, and " + c.defaultRows()
                + (c.defaultRows() == 1 ? " event" : " events") + " outside every day (in events_default). The new release's "
                + "first start brings every day to its UTC day and each of those events to its day (schema step 2). It reads "
                + "each such day once, which takes long for a large history.");
          }
          backup(c.pendingSteps(), o);
        }
      } catch (RuntimeException e) {
        finding("The picture (PostgreSQL) cannot be read: " + e.getMessage());
      }
    }
    // ECore's configuration and every plugin's settings
    ConfigStore.Config config = null;
    try {
      config = new ConfigStore(data, json).load();
      line("  ECore's configuration (" + ConfigStore.FILE + "): OK.");
    } catch (RuntimeException e) {
      finding("ECore's configuration cannot be read: " + e.getMessage());
    }
    plugins(old, now, config == null ? Map.of() : config.pluginSettings(),
        config == null ? Map.of() : config.pluginSettingsVersions());
    // the users' documents
    try {
      UserDocumentStore.Checked users = new UserDocumentStore(data, json).checkReadOnly();
      for (String file : users.unreadable()) {
        finding("A user's document cannot be read: data/" + UserDocumentStore.FOLDER + "/" + file);
      }
      if (users.unreadable().isEmpty()) {
        line("  The users' documents: " + users.documents() + " of " + users.users() + " users. OK.");
      }
    } catch (RuntimeException e) {
      finding("The users' documents cannot be read: " + e.getMessage());
    }
    // the credentials, which the copy must read
    Path credentials = old.resolve(SettingsFiles.CREDENTIALS);
    for (Path file : files(credentials)) {
      try (InputStream in = Files.newInputStream(file)) {
        in.read();
      } catch (AccessDeniedException e) {
        finding("settings/credentials/" + file.getFileName() + " cannot be read by this account: run the upgrade as "
            + "administrator.");
      } catch (IOException e) {
        finding("settings/credentials/" + file.getFileName() + " cannot be read: " + e.getMessage());
      }
    }
    links(old, now);
  }

  /**
   * SEC-055: the links and junctions the copies skip, named before anything is written. They are not followed, since the
   * service account can make one in the old data/ or settings/credentials/ that points anywhere.
   */
  private void links(Path old, Path now) {
    List<String> skipped = new ArrayList<>();
    try {
      Path data = old.resolve("data");
      if (Files.exists(data, LinkOption.NOFOLLOW_LINKS)) {
        UpgradeCopies.skipped(data, Set.of(PluginCacheStore.FOLDER, DataFolderLock.FILE)).forEach(s -> skipped.add("data/" + s));
      }
      Path credentials = old.resolve(SettingsFiles.CREDENTIALS);
      if (Files.exists(credentials, LinkOption.NOFOLLOW_LINKS)) {
        UpgradeCopies.skipped(credentials, Set.of()).forEach(s -> skipped.add("settings/credentials/" + s));
      }
      for (String d : DECLARED) {
        Path from = old.resolve("settings").resolve(d);
        if (Files.exists(from, LinkOption.NOFOLLOW_LINKS)) {
          UpgradeCopies.skipped(from, Set.of()).forEach(s -> skipped.add("settings/" + d + "/" + s));
        }
      }
      for (Path f : pluginFolders(old.resolve("plugins"))) {
        if (!Files.exists(now.resolve("plugins").resolve(f.getFileName().toString()))) {
          UpgradeCopies.skipped(f, Set.of()).forEach(s -> skipped.add("plugins/" + f.getFileName() + "/" + s));
        }
      }
      if (Files.isDirectory(old.resolve("plugins"), LinkOption.NOFOLLOW_LINKS)) {
        try (Stream<Path> list = Files.list(old.resolve("plugins"))) {
          for (Path f : list.sorted().toList()) {
            if (UpgradeCopies.isLink(f)) {
              skipped.add("plugins/" + f.getFileName() + "/");
            }
          }
        }
      }
    } catch (IOException e) {
      finding("The old folder cannot be read for its links: " + e.getMessage());
      return;
    }
    try {
      Path admin = old.resolve(SettingsFiles.SETTINGS);
      if (Files.exists(admin, LinkOption.NOFOLLOW_LINKS) && UpgradeCopies.isLink(admin)) {
        skipped.add("settings/emcc.properties");
      }
    } catch (IOException e) {
      finding("settings/emcc.properties cannot be read: " + e.getMessage());
    }
    if (!skipped.isEmpty()) {
      line("  Links and junctions, not followed and not carried across (" + skipped.size() + "): " + String.join(", ", skipped)
          + ". Copy what they point to by hand if it belongs to emcc.");
    }
  }

  /** ADR-0076 point 3 (ATA A): before a numbered step on the database, a backup with PostgreSQL's own {@code pg_dump}. */
  private void backup(List<String> pending, Options o) {
    if (pending.isEmpty()) {
      return;
    }
    String steps = String.join(", ", pending);
    if (o.check()) {
      line("  The new release changes the database's tables (steps " + steps + "): the upgrade asks for a backup with pg_dump.");
    } else if (o.backupDone() || system.confirm("The new release changes the database's tables (steps " + steps + "). Is a "
        + "backup made with pg_dump?")) {
      line("  The database's backup with pg_dump is confirmed (steps " + steps + " run at the new release's first start).");
    } else {
      finding("The new release changes the database's tables (steps " + steps + "): back the database up with pg_dump first "
          + "(the Administrators Manual says how), then run the upgrade again with " + BACKUP_DONE + ".");
    }
  }

  /** Every plugin of the new release, and each one the old folder adds, read as ECore's start reads it; each one's settings. */
  private void plugins(Path old, Path now, Map<String, JsonObject> stored, Map<String, String> versions) {
    Map<String, Path> folders = new TreeMap<>();
    pluginFolders(now.resolve("plugins")).forEach(f -> folders.put(f.getFileName().toString(), f));
    List<String> added = new ArrayList<>();
    for (Path f : pluginFolders(old.resolve("plugins"))) {
      String id = f.getFileName().toString();
      if (!folders.containsKey(id)) {
        folders.put(id, f);
        added.add(id);
      }
    }
    int fine = 0;
    for (Map.Entry<String, Path> e : folders.entrySet()) {
      String id = e.getKey();
      PluginHost.Read read = PluginHost.readFolder(e.getValue(), json);
      if (read.reason() != null) {
        finding(added.contains(id)
            ? "The plugin " + id + " in the old plugins/, which the new release does not ship, cannot run on it: " + read.reason()
            : "The new release's plugin " + id + " is refused: " + read.reason());
        continue;
      }
      JsonObject settings = stored.get(id);
      PluginManifest manifest = read.manifest();
      if (settings != null && manifest != null) {
        // CR-0069 part 5: the settings hook through the start's path, writing nothing; a failure stops the upgrade
        String storedVersion = versions.get(id);
        SettingsHook.Outcome hook = SettingsHook.due(settings, storedVersion, manifest.version())
            ? SettingsHook.dryRun(e.getValue(), manifest, settings, storedVersion, PluginHost.BUDGET)
            : SettingsHook.NOT_CALLED;
        PluginSettings.Start start = PluginSettings.start(id, read.schema(), settings, hook, json);
        if (start.hookFailure() != null) {
          finding("The settings hook of plugin " + id + " failed: " + start.hookFailure() + ". The new release would start "
              + "it with its " + (start.loaded().problems().isEmpty() ? "stored" : "default") + " settings; ask its maker "
              + "for a release whose hook works, or note its settings and set them again after the upgrade.");
          continue;
        }
        PluginSettings.Loaded loaded = start.loaded();
        if (start.upgraded()) {
          line("  Plugin " + id + ": its settings hook brings its settings from " + (storedVersion == null
              ? "the earlier release" : storedVersion) + " to " + manifest.version() + " at the first start.");
        }
        if (!loaded.problems().isEmpty()) {
          finding("The settings of plugin " + id + " would fall back to its defaults: " + Problem.summary(loaded.problems())
              + ". Mend them in the old release's Settings, or note them and set them again after the upgrade.");
          continue;
        }
        if (!loaded.droppedHidden().isEmpty()) {
          line("  Plugin " + id + ": values of fields its form hides are dropped at the first start: " + loaded.droppedHidden());
        }
      }
      fine++;
    }
    line("  Plugins: " + fine + " of " + folders.size() + " OK" + (added.isEmpty() ? "" : "; carried from the old plugins/: "
        + String.join(", ", added)) + ".");
    stored.keySet().stream().filter(id -> !folders.containsKey(id)).sorted().forEach(id -> line("  Note: the settings of "
        + "plugin " + id + ", which neither release has, stay in " + ConfigStore.FILE + "."));
  }

  private static List<Path> pluginFolders(Path plugins) {
    if (!Files.isDirectory(plugins)) {
      return List.of();
    }
    try (Stream<Path> list = Files.list(plugins)) {
      return list.filter(Upgrade::plainFolder).filter(f -> {
        String name = f.getFileName().toString();
        return !name.startsWith("_") && !name.startsWith(".");
      }).sorted().toList();
    } catch (IOException e) {
      throw new IllegalStateException("cannot list " + plugins + ": " + e.getMessage(), e);
    }
  }

  /** A folder that is no link or junction (SEC-055: Java reports a junction as a folder, not followed or not). */
  private static boolean plainFolder(Path f) {
    try {
      return Files.isDirectory(f, LinkOption.NOFOLLOW_LINKS) && !UpgradeCopies.isLink(f);
    } catch (IOException e) {
      return false;
    }
  }

  private static List<Path> files(Path folder) {
    if (!plainFolder(folder)) {
      return List.of();
    }
    try (Stream<Path> list = Files.list(folder)) {
      return list.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).sorted().toList(); // SEC-055
    } catch (IOException e) {
      throw new IllegalStateException("cannot list " + folder + ": " + e.getMessage(), e);
    }
  }

  // ---- The copies ----------------------------------------------------------------------------

  private void copy(Path old, Path now, ReleaseName oldRelease, ReleaseName to) throws IOException {
    Path data = now.resolve("data");
    if (Files.exists(data)) {
      Files.move(data, now.resolve(SHIPPED));
      line("  The release's own data/ is kept aside as " + SHIPPED + "/.");
    }
    if (Files.isDirectory(old.resolve("data"))) {
      UpgradeCopies.Count c = UpgradeCopies.copy(old.resolve("data"), data, Set.of(PluginCacheStore.FOLDER, DataFolderLock.FILE),
          false);
      line("  data/: " + c + " (not " + PluginCacheStore.FOLDER + "/, which is made again).");
    }
    credentials(old, now);
    for (String d : DECLARED) {
      Path from = old.resolve("settings").resolve(d);
      if (Files.isDirectory(from)) {
        UpgradeCopies.Count c = UpgradeCopies.link(from, now.resolve("settings").resolve(d));
        line("  settings/" + d + "/: " + c + "." + (c.linked() > 0 ? " A linked file is in both folders: replace it, never "
            + "edit it in place, so the old folder stays unchanged." : ""));
      }
    }
    for (Path f : pluginFolders(old.resolve("plugins"))) {
      Path target = now.resolve("plugins").resolve(f.getFileName().toString());
      if (!Files.exists(target)) {
        UpgradeCopies.Count c = UpgradeCopies.copy(f, target, Set.of(), false);
        line("  plugins/" + f.getFileName() + "/ (not in the new release): " + c + ".");
      }
    }
    Path local = old.resolve(SettingsFiles.LOCAL);
    if (Files.isRegularFile(local, LinkOption.NOFOLLOW_LINKS)) { // SEC-055: a link is not followed
      Files.copy(local, now.resolve(SettingsFiles.LOCAL));
      line("  " + SettingsFiles.LOCAL + ": copied. It is deprecated: move its lines to settings/emcc.properties and its "
          + "secrets to settings/credentials/.");
    }
    properties(old, now, oldRelease, to);
  }

  /** {@code settings/credentials/} with the old folder's permissions: the folder's before any file goes in, then each file's. */
  private void credentials(Path old, Path now) throws IOException {
    Path from = old.resolve(SettingsFiles.CREDENTIALS);
    if (!Files.isDirectory(from)) {
      return;
    }
    if (UpgradeCopies.isLink(from)) { // SEC-055
      line("  settings/credentials/: a link or junction in the old folder, not followed: nothing copied.");
      return;
    }
    Path to = now.resolve(SettingsFiles.CREDENTIALS);
    Files.createDirectories(to);
    Path logs = Files.createDirectories(now.resolve("logs"));
    Path scratch = logs.resolve(".upgrade-permissions.tmp");
    system.copyPermissions(from, to, scratch, false);
    UpgradeCopies.Count c = UpgradeCopies.copy(from, to, Set.of(), true, !system.windows()); // POSIX: each file made with its mode
    system.copyPermissions(from, to, scratch, true);
    line("  settings/credentials/: " + c + ", with the old folder's permissions.");
    for (Path file : files(from)) {
      Path copy = to.resolve(file.getFileName().toString());
      try {
        if (!SettingsFiles.readableByOthers(file) && SettingsFiles.readableByOthers(copy)) {
          line("  Warning: settings/credentials/" + file.getFileName() + " can be read by other users here, unlike in the old "
              + "folder: narrow it (server/README.md, \"Settings files\").");
        }
      } catch (IOException | UnsupportedOperationException e) {
        line("  Warning: the permissions of settings/credentials/" + file.getFileName() + " cannot be checked: " + e.getMessage());
      }
    }
  }

  /** ADR-0073 point 8: the key that turns thinning out old history on or off; new in M12. */
  static final String THINNING_ENABLED = "emc2.history.thinning.enabled";
  /** The first release that thins out old history. */
  static final int THINNING_SINCE = 12;

  /**
   * ADR-0076 point 3, amended (owner, 2026-12-12): an upgrade from a release that did not thin out old history (M11) adds
   * {@link #THINNING_ENABLED} set to {@code false}, not as a commented default. Thinning removes moves for good and takes
   * no numbered database step of its own, so it waits until the admin turns it on, after a backup with {@code pg_dump}.
   * (Since schema step 2, owner AUZ B, the upgrade from M11 asks for that backup anyway; thinning stays off all the same.)
   */
  static Map<String, UpgradeProperties.Forced> forcedSettings(ReleaseName from) {
    if (from.milestone() >= THINNING_SINCE) {
      return Map.of();
    }
    return Map.of(THINNING_ENABLED, new UpgradeProperties.Forced("false", List.of(
        "# Set to false by the upgrade from " + from.name() + ", which did not thin out old history: thinning removes old moves",
        "# for good. With the picture in PostgreSQL, take a backup of the database with pg_dump first, then set this to true.",
        "# With the picture in files it has no effect.")));
  }

  private void properties(Path old, Path now, ReleaseName from, ReleaseName to) throws IOException {
    Path admin = old.resolve(SettingsFiles.SETTINGS);
    Path template = now.resolve(SettingsFiles.SETTINGS);
    if (Files.exists(admin, LinkOption.NOFOLLOW_LINKS) && UpgradeCopies.isLink(admin)) { // SEC-055, the review's F2
      line("  settings/emcc.properties: a link in the old folder, not followed: the new release's is kept; set its values "
          + "again by hand.");
      return;
    }
    if (!Files.isRegularFile(admin)) {
      line("  settings/emcc.properties: the old folder has none; the new release's is kept.");
      return;
    }
    // ISO-8859-1 both ways: every byte of the admin's file comes across as it was
    String adminText = Files.readString(admin, StandardCharsets.ISO_8859_1);
    String templateText = Files.isRegularFile(template) ? Files.readString(template, StandardCharsets.ISO_8859_1) : "";
    UpgradeProperties.Merged merged = UpgradeProperties.merge(adminText, templateText, to.name(),
        LocalDate.now(clock).toString(), forcedSettings(from));
    Files.createDirectories(template.getParent());
    Files.writeString(template, merged.text(), StandardCharsets.ISO_8859_1);
    if (merged.added().isEmpty()) {
      line("  settings/emcc.properties: the old folder's, unchanged.");
    } else {
      line("  settings/emcc.properties: the old folder's, with " + merged.added().size()
          + (merged.added().size() == 1 ? " new setting" : " new settings") + " added at its end as comments with their "
          + "defaults: " + String.join(", ", merged.added()) + ".");
      if (!merged.setInTemplate().isEmpty()) {
        line("  The new release's own file sets these, and they are added as comments too: remove the # to use them: "
            + String.join(", ", merged.setInTemplate()) + ".");
      }
      if (merged.forced().contains(THINNING_ENABLED)) {
        line("  " + THINNING_ENABLED + " is added set to false, not as a comment: " + to.name() + " thins out old history "
            + "when the picture is in PostgreSQL, which removes old moves for good, and " + from.name() + " did not. "
            + "Thinning is therefore off after this upgrade. To turn it on, take a backup of the database with pg_dump, "
            + "set " + THINNING_ENABLED + "=true in settings/emcc.properties and start emcc again. With the picture in "
            + "files it has no effect.");
      }
    }
  }

  // ---- The service ---------------------------------------------------------------------------

  private int service(Path old, Path now, UpgradeSystem.Service service, boolean fromOld) {
    String start = system.windows() ? "start.bat" : "./start.sh";
    if (!system.windows()) {
      line("Done. On Linux emcc has no service yet: start the new release with " + start + " in " + now + ".");
      return OK;
    }
    if (!service.exists()) {
      line("Done. There is no service " + UpgradeSystem.SERVICE + ": start the new release with " + start + " in " + now + ".");
      return OK;
    }
    if (!fromOld) {
      line("Done. The service " + UpgradeSystem.SERVICE + " runs another folder (" + service.binaryPath() + "), so the "
          + "upgrade leaves it. Start the new release with " + start + ".");
      return OK;
    }
    Path uninstall = old.resolve("service-uninstall.bat");
    Path install = now.resolve("service-install.bat");
    if (!system.admin()) {
      line("Done but for the service, which needs administrator rights. As administrator, run:");
      line("  \"" + uninstall + "\"");
      line("  \"" + install + "\"");
      return OK;
    }
    line("The service:");
    UpgradeSystem.Result removed = system.runScript(uninstall);
    indent(removed.output());
    if (removed.exit() != 0) {
      line("The old folder's service could not be removed. As administrator, run \"" + uninstall + "\", then \"" + install
          + "\".");
      return STOPPED;
    }
    UpgradeSystem.Result installed = system.runScript(install);
    indent(installed.output());
    if (installed.exit() != 0) {
      line("The new release's service did not install: see above. Mend it and run \"" + install + "\" as administrator; or "
          + "go back: run \"" + old.resolve("service-install.bat") + "\" as administrator.");
      return STOPPED;
    }
    line("Done. The service " + UpgradeSystem.SERVICE + " now runs the new release from " + now + ".");
    return OK;
  }

  // ---- The report ----------------------------------------------------------------------------

  /** Starts the old folder's service again if this run stopped it and the upgrade did not get past its copies. */
  private void startOldServiceAgain() {
    if (!stoppedService) {
      return;
    }
    stoppedService = false;
    UpgradeSystem.Result started = system.startService();
    line(started.exit() == 0 ? "The old service is started again." : "The old service could not be started again: "
        + started.output().strip());
  }

  private void line(String text) {
    out.println(text);
    report.add(text);
  }

  private void indent(String output) {
    output.lines().filter(l -> !l.isBlank()).forEach(l -> line("    " + l.strip()));
  }

  private void finding(String text) {
    findings++;
    line("  STOP: " + text);
  }

  private int stop(String text) {
    line("STOP: " + text);
    line("Nothing was written.");
    return STOPPED;
  }

  /** The report in the new folder's {@code logs/}, {@code upgrade-<date>-<time>.log}. */
  private void writeReport(Path now) {
    if (!Files.isDirectory(now)) {
      return;
    }
    String stamp = LocalDateTime.now(clock).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT));
    try {
      Path file = Files.createDirectories(now.resolve("logs")).resolve("upgrade-" + stamp + ".log");
      Files.write(file, report, StandardCharsets.UTF_8);
      out.println("The report: " + file);
    } catch (IOException e) {
      out.println("The report could not be written in " + now.resolve("logs") + ": " + e.getMessage());
    }
  }
}

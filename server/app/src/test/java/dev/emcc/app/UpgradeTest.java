package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.persistence.DataFolderLock;
import dev.emcc.ecore.persistence.FileStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The upgrade tool against folders shaped as an M11 installation and a freshly unpacked M12 (ADR-0076 point 2, M12 C7). */
class UpgradeTest {

  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-12T10:15:30Z"), ZoneOffset.UTC);
  private static final ModelJson JSON = new ModelJson();
  private static final String PLUGIN = """
      {"id": "%s", "name": "Test plugin %s", "version": "0.1.0", "sdkVersion": "^1.0.0", "kind": "general",
       "server": {"entryClass": "test.Plugin"},
       "settings": {"type": "object", "properties": {"host": {"type": "string", "default": "localhost"}}}}
      """;

  @TempDir
  Path root;
  private Path old;
  private Path now;
  private final FakeSystem system = new FakeSystem();
  private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

  @BeforeEach
  void folders() throws IOException {
    old = root.resolve("emcc-M11");
    now = root.resolve("emcc-M12");
    write(old.resolve("version.properties"), "emcc.version=M11\nemcc.build.date=2026-12-01\n");
    write(old.resolve("settings/emcc.properties"), "server.port=9090\n# emc2.picture.store=files\n");
    write(old.resolve("settings/credentials/login.properties"), "emc2.login.oidc.client-secret=not-a-real-secret\n");
    write(old.resolve("settings/terrain/sundsvall.dt2"), "height cells");
    write(old.resolve("data/cache/p-p1/tile.bin"), "cached");
    write(old.resolve("data/documents/p-p1/links.json"), "{}");
    write(old.resolve("data/ecore-config.json"), "{\"format\": \"emc2-config/1\", \"pluginSettings\": {\"p1\": {\"host\": \"tak\"}}}");
    new FileStore(old.resolve("data"), JSON).load(); // an empty picture, as a start writes it
    write(old.resolve("plugins/p1/plugin.json"), PLUGIN.formatted("p1", "p1"));
    write(old.resolve("plugins/extra/plugin.json"), PLUGIN.formatted("extra", "extra")); // one the admin added

    write(now.resolve("version.properties"), "emcc.version=M12\nemcc.build.date=2026-12-20\n");
    write(now.resolve("settings/emcc.properties"), "# The HTTP port.\n# server.port=8080\n\n# New in M12.\n# emc2.new.key=1\n");
    write(now.resolve("settings/credentials/login.properties"), "# the template\n");
    write(now.resolve("data/demo.json"), "{}"); // a demo build's own data
    write(now.resolve("plugins/p1/plugin.json"), PLUGIN.formatted("p1", "p1"));
  }

  @Test
  void carriesTheStateAcrossAndLeavesTheOldFolderUnchanged() throws IOException {
    Map<String, String> before = contents(old);

    assertThat(run()).as(printed()).isEqualTo(Upgrade.OK);

    assertThat(contents(old)).isEqualTo(before);
    assertThat(now.resolve("data/snapshot.json")).exists();
    assertThat(now.resolve("data/documents/p-p1/links.json")).exists();
    assertThat(now.resolve("data/cache")).doesNotExist();
    assertThat(now.resolve("data-shipped/demo.json")).exists();
    assertThat(now.resolve("data/demo.json")).doesNotExist();
    assertThat(now.resolve("settings/credentials/login.properties")).hasContent("emc2.login.oidc.client-secret=not-a-real-secret");
    assertThat(system.permissions).containsExactly("folder", "files"); // the folder's before the copy, each file's after
    assertThat(now.resolve("settings/terrain/sundsvall.dt2")).hasContent("height cells");
    assertThat(now.resolve("plugins/extra/plugin.json")).exists();
    String properties = Files.readString(now.resolve("settings/emcc.properties"));
    assertThat(properties).startsWith("server.port=9090\n# emc2.picture.store=files\n")
        .contains("# Added by the upgrade to M12 (2026-12-12)").contains("# New in M12.\n# emc2.new.key=1")
        .doesNotContain("# server.port=8080");
    assertThat(printed()).contains("Releases: M11 to M12.").contains("Plugins: 2 of 2 OK; carried from the old plugins/: extra.")
        .contains("with 1 new setting added").contains("On Linux emcc has no service yet");
    try (Stream<Path> logs = Files.list(now.resolve("logs"))) {
      assertThat(logs.map(p -> p.getFileName().toString()).toList()).containsExactly("upgrade-20261212-101530.log");
    }
  }

  /** SEC-055: a junction, which Windows lets any account make (mklink /J), in each place the service account can write. */
  @Test
  void neverFollowsAJunctionAndNamesItBeforeAndAfter() throws Exception {
    org.junit.jupiter.api.Assumptions.assumeTrue(isWindows(), "junctions are Windows'");
    Path outside = root.resolve("outside");
    write(outside.resolve("secret.txt"), "not emcc's");
    junction(old.resolve("data/j"), outside);
    junction(old.resolve("settings/credentials/j"), outside);
    junction(old.resolve("settings/terrain/j"), outside);
    junction(old.resolve("data/back"), old.resolve("data/documents")); // back into data/
    deleteTree(now.resolve("data"));

    assertThat(run("--check")).as(printed()).isEqualTo(Upgrade.OK);
    assertThat(printed()).contains("Links and junctions, not followed and not carried across (4): data/back/, data/j/, "
        + "settings/credentials/j/, settings/terrain/j/.");
    assertThat(now.resolve("data")).doesNotExist();

    assertThat(run()).as(printed()).isEqualTo(Upgrade.OK);
    assertThat(now.resolve("data/j")).doesNotExist();
    assertThat(now.resolve("data/back")).doesNotExist();
    assertThat(now.resolve("data/documents/p-p1/links.json")).exists();
    assertThat(now.resolve("settings/credentials/j")).doesNotExist();
    assertThat(now.resolve("settings/terrain/j")).doesNotExist();
    assertThat(now.resolve("settings/terrain/sundsvall.dt2")).exists();
    assertThat(printed()).contains("skipped (links or junctions, not followed: back/, j/)")
        .contains("settings/credentials/: 1 copied, 1 skipped (links or junctions, not followed: j/)")
        .contains("settings/terrain/: 0 copied, 1 linked, 1 skipped (links or junctions, not followed: j/)");
    assertThat(outside.resolve("secret.txt")).hasContent("not emcc's");
  }

  /** SEC-055, the review's F1 and F6: a junction as the old data/, settings/ or plugins/ is refused; one inside plugins/ is skipped. */
  @Test
  void refusesALinkedTopFolderAndSkipsALinkInPlugins() throws Exception {
    org.junit.jupiter.api.Assumptions.assumeTrue(isWindows(), "junctions are Windows'");
    Path outside = root.resolve("outside");
    write(outside.resolve("other/plugin.json"), PLUGIN.formatted("other", "other"));
    junction(old.resolve("plugins/j"), outside.resolve("other"));

    assertThat(run()).as(printed()).isEqualTo(Upgrade.OK);
    assertThat(now.resolve("plugins/j")).doesNotExist();
    assertThat(printed()).contains("Links and junctions, not followed and not carried across (1): plugins/j/.");

    for (String top : List.of("plugins", "settings")) {
      Path upgraded = root.resolve("emcc-M12-" + top);
      write(upgraded.resolve("version.properties"), "emcc.version=M12\n");
      Path moved = root.resolve("moved-" + top);
      Files.move(old.resolve(top), moved);
      junction(old.resolve(top), moved);
      printed.reset();
      assertThat(new Upgrade(system, CLOCK, Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8))
          .run(new Upgrade.Options(old, upgraded, true, false))).as(printed()).isEqualTo(Upgrade.STOPPED);
      assertThat(printed()).contains("STOP: The old folder's " + top + "/ is a link or junction: the upgrade never follows one.");
      Files.delete(old.resolve(top)); // the junction only
      Files.move(moved, old.resolve(top));
    }
  }

  /** SEC-055: a symbolic link to a file and to a folder; on Windows only where the account may make one. */
  @Test
  void neverFollowsASymbolicLink() throws Exception {
    Path outside = root.resolve("outside");
    write(outside.resolve("secret.txt"), "not emcc's");
    try {
      Files.createSymbolicLink(old.resolve("data/s.txt"), outside.resolve("secret.txt"));
      Files.createSymbolicLink(old.resolve("settings/credentials/d"), outside);
      write(outside.resolve("emcc.properties"), "server.port=1\n");
      Files.delete(old.resolve("settings/emcc.properties"));
      Files.createSymbolicLink(old.resolve("settings/emcc.properties"), outside.resolve("emcc.properties"));
    } catch (IOException | UnsupportedOperationException e) {
      org.junit.jupiter.api.Assumptions.abort("this account may not make symbolic links: " + e);
    }

    assertThat(run()).as(printed()).isEqualTo(Upgrade.OK);

    assertThat(now.resolve("data/s.txt")).doesNotExist();
    assertThat(now.resolve("settings/credentials/d")).doesNotExist();
    assertThat(printed()).contains("Links and junctions, not followed and not carried across (3): data/s.txt, settings/credentials/d, settings/emcc.properties")
        .contains("1 skipped (links or junctions, not followed: s.txt)").contains("settings/emcc.properties: a link in the old folder, not followed");
    assertThat(Files.readString(now.resolve("settings/emcc.properties"))).doesNotContain("server.port=1");
  }

  /** The UDA's and the ITA's finding: a second run into a folder the first one filled is refused. */
  @Test
  void refusesASecondRunIntoTheSameFolder() throws IOException {
    deleteTree(now.resolve("data")); // a release without a demo data/: no data-shipped/ to tell
    assertThat(run()).as(printed()).isEqualTo(Upgrade.OK);
    assertThat(now.resolve(Upgrade.UPGRADED)).content().startsWith("An upgrade from M11 in ");

    assertThat(run()).isEqualTo(Upgrade.STOPPED);
    assertThat(printed()).contains("STOP: This folder is not freshly unpacked");
  }

  /** The UDA's finding: an M11 started with start.bat -standalone on a port its settings do not name. */
  @Test
  void refusesAnOldEmccThatRunsFromTheFolderOnAnyPort() throws IOException {
    system.process = "4711 " + old.resolve("runtime/bin/java.exe");

    assertThat(run()).isEqualTo(Upgrade.STOPPED);
    assertThat(printed()).contains("A process runs from the old folder: 4711 ").contains("STOP: The old emcc runs");
    assertThat(now.resolve(Upgrade.UPGRADED)).doesNotExist();
  }

  private static boolean isWindows() {
    return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows");
  }

  private static void junction(Path link, Path target) throws Exception {
    Files.createDirectories(link.getParent());
    Process p = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString()).redirectErrorStream(true).start();
    String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.Charset.defaultCharset());
    assertThat(p.waitFor()).as(out).isZero();
  }

  @Test
  void linksTheDeclaredFoldersWhereItCan() throws IOException {
    assertThat(run()).as(printed()).isEqualTo(Upgrade.OK);

    assertThat(Files.isSameFile(now.resolve("settings/terrain/sundsvall.dt2"), old.resolve("settings/terrain/sundsvall.dt2")))
        .isTrue(); // one file, two names
    assertThat(printed()).contains("settings/terrain/: 0 copied, 1 linked.").contains("replace it, never edit it in place");
  }

  @Test
  void theCheckWritesNothing() throws IOException {
    Map<String, String> before = contents(old);
    Map<String, String> fresh = contents(now);

    assertThat(run("--check")).as(printed()).isEqualTo(Upgrade.OK);

    assertThat(contents(old)).isEqualTo(before);
    Map<String, String> after = contents(now);
    after.keySet().removeIf(k -> k.startsWith("logs/"));
    assertThat(after).isEqualTo(fresh);
    assertThat(printed()).contains("The check found nothing that stops the upgrade. Nothing was written.");
  }

  @Test
  void stopsOnSettingsThatWouldFallBackToTheDefaultsBeforeWritingAnything() throws IOException {
    write(old.resolve("data/ecore-config.json"), "{\"format\": \"emc2-config/1\", \"pluginSettings\": {\"p1\": {\"host\": 5}}}");
    Map<String, String> fresh = contents(now);

    assertThat(run()).isEqualTo(Upgrade.STOPPED);

    assertThat(printed()).contains("STOP: The settings of plugin p1 would fall back to its defaults: /host")
        .contains("The upgrade stopped before writing anything: 1 finding");
    Map<String, String> after = contents(now);
    after.keySet().removeIf(k -> k.startsWith("logs/"));
    assertThat(after).isEqualTo(fresh);
  }

  /** CR-0069 part 5: p1 of the new release with a settings hook in its jar ({@link dev.emcc.app.testplugin.HookPlugin}). */
  private void hookInTheNewRelease(String storedSettings) throws IOException {
    write(old.resolve("data/ecore-config.json"), "{\"format\": \"emc2-config/1\", \"pluginSettings\": {\"p1\": "
        + storedSettings + "}}");
    write(now.resolve("plugins/p1/plugin.json"), PLUGIN.formatted("p1", "p1")
        .replace("test.Plugin", dev.emcc.app.testplugin.HookPlugin.class.getName()));
    Files.createDirectories(now.resolve("plugins/p1/server"));
    PluginControllerTest.writeJar(now.resolve("plugins/p1/server/p1.jar"));
  }

  @Test
  void runsThePluginsSettingsHookInTheCheck() throws IOException {
    hookInTheNewRelease("{\"server\": \"tak\"}"); // would fall back without the hook: "server" is no longer a setting

    assertThat(run("--check")).as(printed()).isEqualTo(Upgrade.OK);

    assertThat(printed()).contains("Plugin p1: its settings hook brings its settings from the earlier release to 0.1.0 at "
        + "the first start.");
  }

  @Test
  void stopsOnASettingsHookThatFailsBeforeWritingAnything() throws IOException {
    hookInTheNewRelease("{\"port\": 8087}");
    Map<String, String> fresh = contents(now);

    assertThat(run()).isEqualTo(Upgrade.STOPPED);

    assertThat(printed()).contains("STOP: The settings hook of plugin p1 failed: it threw java.lang.IllegalStateException: "
        + "nothing to upgrade from null. The new release would start it with its stored settings");
    Map<String, String> after = contents(now);
    after.keySet().removeIf(k -> k.startsWith("logs/"));
    assertThat(after).isEqualTo(fresh);
  }

  @Test
  void stopsOnAnAddedPluginTheNewSdkRefuses() throws IOException {
    write(old.resolve("plugins/extra/plugin.json"), PLUGIN.formatted("extra", "extra").replace("^1.0.0", "^9.0.0"));

    assertThat(run()).isEqualTo(Upgrade.STOPPED);

    assertThat(printed()).contains("STOP: The plugin extra in the old plugins/, which the new release does not ship, cannot run "
        + "on it: needs SDK ^9.0.0");
  }

  @Test
  void stopsOnAUsersDocumentThatCannotBeRead() throws IOException {
    write(old.resolve("data/user-documents/u-0a1b/n-core/d-setup.json"), "{broken");

    assertThat(run()).isEqualTo(Upgrade.STOPPED);

    assertThat(printed()).contains("STOP: A user's document cannot be read: data/user-documents/u-0a1b/n-core/d-setup.json");
  }

  @Test
  void upgradesFromThePreviousReleaseAndItsPointReleasesOnly() throws IOException {
    Upgrade.ReleaseName m12 = Upgrade.ReleaseName.parse("M12");
    assertThat(m12.upgradesFrom(Upgrade.ReleaseName.parse("M11"))).isTrue();
    assertThat(m12.upgradesFrom(Upgrade.ReleaseName.parse("M11.3"))).isTrue();
    assertThat(m12.upgradesFrom(Upgrade.ReleaseName.parse("M11-RC2"))).isTrue();
    assertThat(m12.upgradesFrom(Upgrade.ReleaseName.parse("M10"))).isFalse();
    assertThat(m12.upgradesFrom(Upgrade.ReleaseName.parse("M12"))).isFalse();
    assertThat(Upgrade.ReleaseName.parse("M12.1").upgradesFrom(m12)).isTrue();
    assertThat(Upgrade.ReleaseName.parse("snapshot")).isNull();

    write(old.resolve("version.properties"), "emcc.version=M10\n");
    assertThat(run()).isEqualTo(Upgrade.STOPPED);
    assertThat(printed()).contains("STOP: M12 upgrades from M11 and its point releases only, not from M10");
  }

  @Test
  void refusesAFolderThatIsNotFreshlyUnpacked() throws IOException {
    write(now.resolve("data/release.json"), "{}");

    assertThat(run()).isEqualTo(Upgrade.STOPPED);

    assertThat(printed()).contains("STOP: This folder is not freshly unpacked");
  }

  @Test
  void refusesADataFolderOutsideTheEmccFolder() throws IOException {
    write(old.resolve("settings/emcc.properties"), "emc2.data.directory=" + root.resolve("elsewhere").toString().replace('\\', '/'));

    assertThat(run()).isEqualTo(Upgrade.STOPPED);

    assertThat(printed()).contains("STOP: emc2.data.directory names");
  }

  @Test
  void refusesAnOldEmccThatRuns() throws IOException {
    system.answering = 9090; // M11 has no lock: its port from the old settings answers

    assertThat(run()).isEqualTo(Upgrade.STOPPED);
    assertThat(printed()).contains("STOP: The old emcc runs: stop it");

    system.answering = 0;
    try (DataFolderLock lock = DataFolderLock.take(old.resolve("data"), "M12", Instant.now())) { // from M12: its lock
      assertThat(run()).isEqualTo(Upgrade.STOPPED);
    }
    assertThat(run("--check")).as(printed()).isEqualTo(Upgrade.OK); // the check reads while it runs, and says so
  }

  @Test
  void movesTheServiceAsAdministratorThroughTheTwoFoldersScripts() throws IOException {
    system.windows = true;
    system.admin = true;
    system.service = new UpgradeSystem.Service(true, true, "\"" + old.resolve("service/prunsrv.exe") + "\" //RS//emcc");

    assertThat(run()).as(printed()).isEqualTo(Upgrade.OK);

    assertThat(system.calls).containsExactly("stop", "script " + old.resolve("service-uninstall.bat"),
        "script " + now.resolve("service-install.bat"));
    assertThat(printed()).contains("The service emcc now runs the new release");
  }

  @Test
  void withoutAdministratorRightsPrintsTheServiceCommands() throws IOException {
    system.windows = true;
    system.service = new UpgradeSystem.Service(true, false, old.resolve("service/prunsrv.exe") + " //RS//emcc");

    assertThat(run()).as(printed()).isEqualTo(Upgrade.OK);

    assertThat(system.calls).isEmpty();
    assertThat(printed()).contains("As administrator, run:").contains(old.resolve("service-uninstall.bat").toString())
        .contains(now.resolve("service-install.bat").toString());
  }

  @Test
  void withoutAdministratorRightsRefusesARunningService() throws IOException {
    system.windows = true;
    system.service = new UpgradeSystem.Service(true, true, old.resolve("service/prunsrv.exe") + " //RS//emcc");

    assertThat(run()).isEqualTo(Upgrade.STOPPED); // the tool cannot stop it: nothing is written

    assertThat(system.calls).isEmpty();
    assertThat(printed()).contains("run the upgrade as administrator").contains("Nothing was written.");
    assertThat(now.resolve(Upgrade.SHIPPED)).doesNotExist();
  }

  @Test
  void startsTheOldServiceAgainWhenTheDryRunStops() throws IOException {
    system.windows = true;
    system.admin = true;
    system.service = new UpgradeSystem.Service(true, true, old.resolve("service/prunsrv.exe") + " //RS//emcc");
    write(old.resolve("data/ecore-config.json"), "{\"format\": \"emc2-config/9\"}");

    assertThat(run()).isEqualTo(Upgrade.STOPPED);

    assertThat(system.calls).containsExactly("stop", "start");
    assertThat(printed()).contains("STOP: ECore's configuration cannot be read").contains("The old service is started again.");
  }

  @Test
  void startsTheOldServiceAgainWhenAnotherEmccStillRunsAfterTheStop() throws IOException {
    system.windows = true;
    system.admin = true;
    system.service = new UpgradeSystem.Service(true, true, old.resolve("service/prunsrv.exe") + " //RS//emcc");
    system.answering = 9090; // still answers after the service stopped: a start.bat of the same folder

    assertThat(run()).isEqualTo(Upgrade.STOPPED);

    assertThat(system.calls).containsExactly("stop", "start");
    assertThat(printed()).contains("Another emcc still runs on the old folder").contains("The old service is started again.");
  }

  @Test
  void anOldFolderWithoutADataFolderGetsNone() throws IOException {
    deleteTree(old.resolve("data"));

    assertThat(run("--check")).as(printed()).isEqualTo(Upgrade.OK);

    assertThat(old.resolve("data")).doesNotExist();
    assertThat(printed()).contains("The picture (files): 0 layers, 0 objects. OK.");
  }

  @Test
  void writesNoReportOutsideANewRelease() throws IOException {
    Files.delete(now.resolve("version.properties"));

    assertThat(run()).isEqualTo(Upgrade.STOPPED);
    assertThat(now.resolve("logs")).doesNotExist();

    int code = new Upgrade(system, CLOCK, Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8))
        .run(new Upgrade.Options(old, old, false, false)); // run in the old folder against itself
    assertThat(code).isEqualTo(Upgrade.STOPPED);
    assertThat(old.resolve("logs")).doesNotExist();
  }

  @Test
  void leavesAServiceOfAnotherFolder() throws IOException {
    system.windows = true;
    system.admin = true;
    system.service = new UpgradeSystem.Service(true, true, root.resolve("emcc-other/service/prunsrv.exe") + " //RS//emcc");

    assertThat(run()).as(printed()).isEqualTo(Upgrade.OK);

    assertThat(system.calls).isEmpty();
    assertThat(printed()).contains("runs another folder");
  }

  @Test
  void readsTheServicesStateAndProgramFromSc() {
    assertThat(UpgradeSystem.Real.state("SERVICE_NAME: emcc\n        TYPE               : 10  WIN32_OWN_PROCESS\n"
        + "        STATE              : 4  RUNNING\n")).isEqualTo("RUNNING");
    assertThat(UpgradeSystem.Real.binary("        BINARY_PATH_NAME   : \"C:\\emcc M11\\service\\prunsrv.exe\" //RS//emcc\n"))
        .isEqualTo("\"C:\\emcc M11\\service\\prunsrv.exe\" //RS//emcc");
    assertThat(new UpgradeSystem.Service(true, true, "\"C:\\EMCC M11\\service\\prunsrv.exe\" //RS//emcc")
        .runsFrom(Path.of("C:\\emcc M11"))).isEqualTo(System.getProperty("os.name").startsWith("Windows"));
  }

  @Test
  void answersAWrongCommandLineWithItsUsage() {
    assertThat(Upgrade.main(new String[] {}, now, system, new PrintStream(printed))).isEqualTo(Upgrade.USAGE);
    assertThat(Upgrade.main(new String[] {"--force", old.toString()}, now, system, new PrintStream(printed)))
        .isEqualTo(Upgrade.USAGE);
    assertThat(printed()).contains("Usage: upgrade [--check] [--backup-done] <old emcc folder>");
  }

  @Test
  void readsAPostgresqlPictureReadOnlyWithThePasswordFromTheEnvironment() throws IOException {
    String file = System.getProperty("emc2.test.postgres");
    Assumptions.assumeTrue(file != null && !file.isBlank(), "no -Demc2.test.postgres: no database to test against");
    var c = JSON.parse(Files.readString(Path.of(file)));
    String schema = "u_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    write(old.resolve("settings/emcc.properties"), "emc2.picture.store=postgresql\n"
        + "emc2.picture.postgresql.host=" + c.get("host").asString() + "\n"
        + "emc2.picture.postgresql.port=" + c.get("port").asInt() + "\n"
        + "emc2.picture.postgresql.database=" + c.get("database").asString() + "\n"
        + "emc2.picture.postgresql.user=" + c.get("user").asString() + "\n"
        + "emc2.picture.postgresql.schema=" + schema + "\n");

    int code = new Upgrade(system, CLOCK, Map.of("EMC2_PICTURE_POSTGRESQL_PASSWORD", c.get("password").asString()),
        new PrintStream(printed, true, StandardCharsets.UTF_8)).run(new Upgrade.Options(old, now, true, false));

    assertThat(code).as(printed()).isEqualTo(Upgrade.OK);
    assertThat(printed()).contains("The picture (PostgreSQL").contains("schema " + schema).contains("no tables yet. OK.")
        .doesNotContain(c.get("password").asString());
  }

  // ---- helpers -------------------------------------------------------------------------------

  private int run(String... more) {
    boolean check = List.of(more).contains("--check");
    return new Upgrade(system, CLOCK, Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8))
        .run(new Upgrade.Options(old, now, check, false));
  }

  private String printed() {
    return printed.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
  }

  private static void write(Path file, String text) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private static void deleteTree(Path folder) throws IOException {
    try (Stream<Path> all = Files.walk(folder)) {
      for (Path p : all.sorted(java.util.Comparator.reverseOrder()).toList()) {
        Files.delete(p);
      }
    }
  }

  /** Every file below {@code folder} with a hash of its bytes. */
  private static Map<String, String> contents(Path folder) throws IOException {
    Map<String, String> all = new TreeMap<>();
    try (Stream<Path> files = Files.walk(folder)) {
      for (Path f : files.filter(Files::isRegularFile).toList()) {
        try {
          all.put(folder.relativize(f).toString().replace('\\', '/'),
              HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f))));
        } catch (java.security.NoSuchAlgorithmException e) {
          throw new IllegalStateException(e);
        }
      }
    }
    return all;
  }

  /** The computer, as a test sets it: no Windows, no service, nothing answers, unless a test says otherwise. */
  static final class FakeSystem implements UpgradeSystem {
    boolean windows;
    boolean admin;
    Service service = Service.NONE;
    int answering;
    final List<String> calls = new ArrayList<>();
    final List<String> permissions = new ArrayList<>();

    @Override
    public boolean windows() {
      return windows;
    }

    @Override
    public boolean admin() {
      return admin;
    }

    @Override
    public Service service() {
      return service;
    }

    @Override
    public boolean stopService() {
      calls.add("stop");
      return true;
    }

    @Override
    public Result startService() {
      calls.add("start");
      return new Result(0, "");
    }

    @Override
    public Result runScript(Path script) {
      calls.add("script " + script);
      return new Result(0, "done");
    }

    @Override
    public boolean answers(String host, int port) {
      return port == answering;
    }

    @Override
    public @org.jspecify.annotations.Nullable String runningIn(Path folder) {
      return process;
    }

    @org.jspecify.annotations.Nullable String process;

    @Override
    public void copyPermissions(Path oldCredentials, Path newCredentials, Path scratch, boolean files) {
      permissions.add(files ? "files" : "folder");
    }

    @Override
    public boolean confirm(String question) {
      return false;
    }
  }
}

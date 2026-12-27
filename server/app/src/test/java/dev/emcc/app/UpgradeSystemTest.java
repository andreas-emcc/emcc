package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The real computer's half of the upgrade tool: the credentials folder's permissions (owner, 2026-12-12: the old ACL). */
class UpgradeSystemTest {

  @TempDir
  Path root;

  private final UpgradeSystem.Real system = new UpgradeSystem.Real();

  /**
   * The UDA's finding (M12): a process whose program lies in the old folder is seen, whatever port it uses; one of a sibling
   * folder (M11b beside M11) is not. A copied shell stands in for a release's own runtime/bin/java.
   */
  @Test
  void seesAProcessThatRunsFromTheFolder() throws Exception {
    Path old = root.resolve("M11");
    Path sibling = root.resolve("M11b");
    Path program;
    List<String> wait;
    if (system.windows()) {
      program = old.resolve("runtime/bin/cmd.exe");
      Files.createDirectories(program.getParent());
      Files.copy(Path.of(System.getenv("SystemRoot"), "System32", "cmd.exe"), program);
      wait = List.of(program.toString(), "/c", "ping -n 30 127.0.0.1 >nul");
    } else {
      program = old.resolve("runtime/bin/sleep");
      Files.createDirectories(program.getParent());
      Files.copy(Path.of("/bin/sleep"), program);
      program.toFile().setExecutable(true);
      wait = List.of(program.toString(), "30");
    }
    Files.createDirectories(sibling);
    assertThat(system.runningIn(old)).isNull();
    Process p = new ProcessBuilder(wait).start();
    try {
      long until = System.nanoTime() + 5_000_000_000L;
      String seen = null;
      while (seen == null && System.nanoTime() < until) {
        seen = system.runningIn(old);
      }
      assertThat(seen).startsWith(p.pid() + " ").contains("runtime");
      assertThat(system.runningIn(sibling)).isNull();
    } finally {
      p.descendants().forEach(ProcessHandle::destroyForcibly);
      p.destroyForcibly().waitFor();
    }
  }

  @Test
  void aCommandLineNamesTheFolderNotASibling() {
    assertThat(UpgradeSystem.Real.names("java -jar C:\\emcc\\M11\\app\\emc2-app.jar", "C:\\emcc\\M11", true)).isTrue();
    assertThat(UpgradeSystem.Real.names("java -jar \"c:\\EMCC\\m11\"", "C:\\emcc\\M11", true)).isTrue();
    assertThat(UpgradeSystem.Real.names("java -jar C:\\emcc\\M11b\\app\\emc2-app.jar", "C:\\emcc\\M11", true)).isFalse();
    assertThat(UpgradeSystem.Real.names("java -jar C:/emcc/M11/app/emc2-app.jar", "C:\\emcc\\M11", true)).isTrue();
    assertThat(UpgradeSystem.Real.names("java -jar /opt/emcc/M11/app/emc2-app.jar", "/opt/emcc/M11", false)).isTrue();
    assertThat(UpgradeSystem.Real.names("java -jar /opt/EMCC/M11/app/emc2-app.jar", "/opt/emcc/M11", false)).isFalse();
  }

  @Test
  void copiesTheCredentialsFoldersWindowsPermissionsExactly() throws IOException {
    Assumptions.assumeTrue(system.windows(), "Windows' ACLs");
    Path old = Files.createDirectories(root.resolve("old/settings/credentials"));
    Files.writeString(old.resolve("login.properties"), "x=1");
    Path now = Files.createDirectories(root.resolve("new/settings/credentials"));
    String me = System.getProperty("user.name");
    // the old folder narrowed as service-install.bat narrows it: nothing inherited; and one file readable by everyone
    icacls(old.toString(), "/inheritance:r", "/grant:r", me + ":(OI)(CI)F", "*S-1-5-18:(OI)(CI)F");
    icacls(old.resolve("login.properties").toString(), "/grant", "*S-1-1-0:R");

    system.copyPermissions(old, now, root.resolve("new/acl.tmp"), false);
    Files.writeString(now.resolve("login.properties"), "x=1");
    system.copyPermissions(old, now, root.resolve("new/acl.tmp"), true);

    assertThat(icacls(now.toString())).doesNotContain("(I)"); // not inherited, as the old folder
    assertThat(SettingsFiles.readableByOthers(now.resolve("login.properties"))).isTrue(); // the file's own entry came too
    assertThat(root.resolve("new/acl.tmp")).doesNotExist();
  }

  @Test
  void copiesTheCredentialsFoldersPosixModes() throws IOException {
    Assumptions.assumeFalse(system.windows(), "POSIX modes");
    Path old = Files.createDirectories(root.resolve("old/settings/credentials"));
    Files.writeString(old.resolve("login.properties"), "x=1");
    Files.setPosixFilePermissions(old, PosixFilePermissions.fromString("rwx------"));
    Files.setPosixFilePermissions(old.resolve("login.properties"), PosixFilePermissions.fromString("rw-------"));
    Path now = Files.createDirectories(root.resolve("new/settings/credentials"));
    Files.writeString(now.resolve("login.properties"), "x=1");

    system.copyPermissions(old, now, root.resolve("new/acl.tmp"), true);

    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(now))).isEqualTo("rwx------");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(now.resolve("login.properties"))))
        .isEqualTo("rw-------");
  }

  @Test
  void readsWhetherASavedAclInheritsNothing() {
    assertThat(UpgradeSystem.Real.protectedDacl("credentials\r\nD:PAI(A;OICI;FA;;;SY)\r\n")).isTrue();
    assertThat(UpgradeSystem.Real.protectedDacl("credentials\r\nD:AI(A;ID;FA;;;SY)\r\n")).isFalse();
    assertThat(UpgradeSystem.Real.protectedDacl("x\r\nD:(A;;FA;;;SY)")).isFalse();
  }

  private static String icacls(String... args) {
    List<String> command = new java.util.ArrayList<>(List.of("icacls"));
    command.addAll(List.of(args));
    UpgradeSystem.Result r = UpgradeSystem.Real.run(command, null);
    assertThat(r.exit()).as(r.output()).isZero();
    return r.output();
  }
}

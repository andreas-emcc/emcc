package dev.emcc.app;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What the upgrade tool asks of the computer (ADR-0076 point 2): the Windows service, administrator rights, whether a port
 * answers, the two folders' service scripts, and copying the credentials folder's permissions. The tests replace it; the
 * real one ({@link #real()}) runs Windows' own commands ({@code sc}, {@code net session}, {@code icacls}, {@code cmd}) and has
 * no procrun logic of its own (ADR-0063).
 */
interface UpgradeSystem {

  /** The service's name, as {@code service-install.bat} registers it. */
  String SERVICE = "emcc";

  /** The Windows service {@value #SERVICE}: whether it exists, whether it runs, and the program it starts. */
  record Service(boolean exists, boolean running, @Nullable String binaryPath) {
    static final Service NONE = new Service(false, false, null);

    /** Whether it starts the procrun of {@code folder} (the path compared without case, as Windows does). */
    boolean runsFrom(Path folder) {
      if (binaryPath == null) {
        return false;
      }
      String program = Path.of(folder.toString(), "service", "prunsrv.exe").toString().toLowerCase(Locale.ROOT);
      return binaryPath.toLowerCase(Locale.ROOT).replace("\"", "").startsWith(program);
    }
  }

  /** A command's exit code and its output (standard output and error together). */
  record Result(int exit, String output) {}

  boolean windows();

  /** Whether the tool runs as administrator (on Windows; false elsewhere). */
  boolean admin();

  Service service();

  /** Stops the service and waits until it has stopped; false if it did not stop in time. */
  boolean stopService();

  Result startService();

  /** Runs a folder's {@code .bat} script, in that folder. */
  Result runScript(Path script);

  /** Whether something answers on the address and port: an emcc that still runs. */
  boolean answers(String host, int port);

  /**
   * Another process that runs from {@code folder}, as "{@code <pid> <program>}", or null: its program lies in the folder
   * (a release's own {@code runtime/bin/java} or the service's {@code prunsrv}), or it is a Java whose command line names
   * the folder. The UDA's finding (M12): an M11 started with {@code start.bat -standalone <port>} answers on a port its
   * settings do not name, and has no lock.
   */
  @Nullable String runningIn(Path folder);

  /**
   * Gives the new credentials folder exactly the old one's permissions (owner, in the CDA's session, 2026-12-12): on Windows
   * the folder's and each file's ACL, and whether it inherits nothing; on Linux the POSIX modes. {@code files} false: the
   * folder only, before anything is copied into it.
   */
  void copyPermissions(Path oldCredentials, Path newCredentials, Path scratch, boolean files) throws IOException;

  /** Asks the admin a yes-or-no question on the console; false without a console. */
  boolean confirm(String question);

  /** The computer's own. */
  static UpgradeSystem real() {
    return new Real();
  }

  /** Windows' and Linux' own commands. */
  final class Real implements UpgradeSystem {

    /** How long a stop may take: the service's own stop timeout (ADR-0063) and a margin. */
    static final int STOP_WAIT_S = 150;
    private static final Pattern STATE = Pattern.compile("STATE\\s*:\\s*\\d+\\s+(\\w+)");
    private static final Pattern BINARY = Pattern.compile("BINARY_PATH_NAME\\s*:\\s*(.+)");

    private static final Charset NATIVE = nativeCharset();
    private final boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    @Override
    public boolean windows() {
      return windows;
    }

    @Override
    public boolean admin() {
      return windows && run(List.of("net", "session"), null).exit() == 0;
    }

    @Override
    public Service service() {
      if (!windows) {
        return Service.NONE;
      }
      Result query = run(List.of("sc", "query", SERVICE), null);
      if (query.exit() != 0) {
        return Service.NONE;
      }
      return new Service(true, "RUNNING".equals(state(query.output())), binary(run(List.of("sc", "qc", SERVICE), null).output()));
    }

    static @Nullable String state(String scQuery) {
      Matcher m = STATE.matcher(scQuery);
      return m.find() ? m.group(1) : null;
    }

    static @Nullable String binary(String scQc) {
      Matcher m = BINARY.matcher(scQc);
      return m.find() ? m.group(1).strip() : null;
    }

    @Override
    public boolean stopService() {
      run(List.of("sc", "stop", SERVICE), null);
      long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(STOP_WAIT_S);
      while (System.nanoTime() < until) {
        if ("STOPPED".equals(state(run(List.of("sc", "query", SERVICE), null).output()))) {
          return true;
        }
        try {
          Thread.sleep(1_000);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return false;
        }
      }
      return false;
    }

    @Override
    public Result startService() {
      return run(List.of("sc", "start", SERVICE), null);
    }

    @Override
    public Result runScript(Path script) {
      return run(List.of("cmd.exe", "/c", script.toString()), script.getParent());
    }

    @Override
    public boolean answers(String host, int port) {
      try (Socket s = new Socket()) {
        s.connect(new InetSocketAddress(host, port), 1_000);
        return true;
      } catch (IOException e) {
        return false;
      }
    }

    @Override
    public @Nullable String runningIn(Path folder) {
      Path root = folder.toAbsolutePath().normalize();
      Path real;
      try {
        real = root.toRealPath(); // the review's F4: on Linux /proc/<pid>/exe is the resolved path
      } catch (IOException e) {
        real = root;
      }
      String rootText = root.toString();
      String realText = real.toString();
      long self = ProcessHandle.current().pid();
      for (ProcessHandle p : ProcessHandle.allProcesses().toList()) {
        if (p.pid() == self) {
          continue;
        }
        ProcessHandle.Info info = p.info();
        String command = info.command().orElse(null);
        if (command == null) {
          continue; // another account's process this one may not see; the lock, the port and the service still tell
        }
        Path program;
        try {
          program = Path.of(command).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
          continue;
        }
        if (program.startsWith(root) || program.startsWith(real)) {
          return p.pid() + " " + command;
        }
        String name = program.getFileName() == null ? "" : program.getFileName().toString().toLowerCase(Locale.ROOT);
        String line = info.commandLine().orElse("");
        if (name.startsWith("java") && (names(line, rootText, windows) || names(line, realText, windows))) {
          return p.pid() + " " + command;
        }
      }
      return null;
    }

    /** Whether a command line names the folder {@code root} itself or a path inside it, not a sibling such as {@code M11b}. */
    static boolean names(String commandLine, String root, boolean windows) {
      Pattern folder = Pattern.compile(Pattern.quote(root) + "([\\\\/\"' ]|$)", windows ? Pattern.CASE_INSENSITIVE : 0);
      // On Windows a command line may write the folder with forward slashes (the review's F4)
      return folder.matcher(commandLine).find() || windows && folder.matcher(commandLine.replace('/', '\\')).find();
    }

    @Override
    public void copyPermissions(Path oldCredentials, Path newCredentials, Path scratch, boolean files) throws IOException {
      if (!windows) {
        Files.setPosixFilePermissions(newCredentials, Files.getPosixFilePermissions(oldCredentials));
        if (files) {
          try (var list = Files.list(oldCredentials)) {
            for (Path old : list.filter(Files::isRegularFile).toList()) {
              Path copy = newCredentials.resolve(old.getFileName().toString());
              if (Files.isRegularFile(copy)) {
                Files.setPosixFilePermissions(copy, Files.getPosixFilePermissions(old));
              }
            }
          }
        }
        return;
      }
      // Each entry with Java's ACL view, as CredentialFiles writes its files; icacls /restore would need the restore
      // privilege, which an admin's account has only elevated. Whether the old one inherits nothing ("D:P" in icacls'
      // /save, which needs no privilege) is set with icacls /inheritance:r, which needs only the owner's right.
      Files.deleteIfExists(scratch);
      try {
        Result saved = run(List.of("icacls", oldCredentials.toString(), "/save", scratch.toString(), "/q"), null);
        if (saved.exit() != 0) {
          throw new IOException("icacls could not read the permissions of " + oldCredentials + ": " + saved.output().strip());
        }
        boolean folderProtected = protectedDacl(Files.readString(scratch, StandardCharsets.UTF_16LE));
        copyAcl(oldCredentials, newCredentials, folderProtected);
        if (!files) {
          return;
        }
        try (var list = Files.list(oldCredentials)) {
          for (Path old : list.filter(Files::isRegularFile).toList()) {
            Path copy = newCredentials.resolve(old.getFileName().toString());
            if (!Files.isRegularFile(copy)) {
              continue;
            }
            Files.deleteIfExists(scratch);
            Result file = run(List.of("icacls", old.toString(), "/save", scratch.toString(), "/q"), null);
            if (file.exit() != 0) {
              throw new IOException("icacls could not read the permissions of " + old + ": " + file.output().strip());
            }
            copyAcl(old, copy, protectedDacl(Files.readString(scratch, StandardCharsets.UTF_16LE)));
          }
        }
      } finally {
        Files.deleteIfExists(scratch);
      }
    }

    /** Whether icacls' saved security descriptor protects its DACL from inheritance: {@code D:P...} before the first entry. */
    static boolean protectedDacl(String saved) {
      int d = saved.indexOf("D:");
      if (d < 0) {
        return false;
      }
      int entry = saved.indexOf('(', d);
      return saved.substring(d + 2, entry < 0 ? saved.length() : entry).contains("P");
    }

    /** The old entry's ACL onto the new one; inherited entries become its own, so it allows exactly what the old one did. */
    private static void copyAcl(Path old, Path copy, boolean protect) throws IOException {
      AclFileAttributeView from = Files.getFileAttributeView(old, AclFileAttributeView.class);
      AclFileAttributeView to = Files.getFileAttributeView(copy, AclFileAttributeView.class);
      if (from == null || to == null) {
        throw new IOException("the file system has no ACLs: " + copy);
      }
      to.setAcl(from.getAcl());
      if (protect) {
        Result r = run(List.of("icacls", copy.toString(), "/inheritance:r", "/q"), null);
        if (r.exit() != 0) {
          throw new IOException("icacls could not stop " + copy + " inheriting permissions: " + r.output().strip());
        }
      }
    }

    @Override
    public boolean confirm(String question) {
      java.io.Console console = System.console();
      if (console == null) {
        return false;
      }
      String answer = console.readLine("%s [y/N] ", question);
      return answer != null && answer.strip().toLowerCase(Locale.ROOT).startsWith("y");
    }

    private static Charset nativeCharset() {
      try {
        return Charset.forName(System.getProperty("native.encoding", "UTF-8"));
      } catch (RuntimeException e) {
        return Charset.defaultCharset();
      }
    }

    /** Runs a command and returns its exit code and output; a command that cannot start gives exit -1. */
    static Result run(List<String> command, @Nullable Path directory) {
      ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
      if (directory != null) {
        builder.directory(directory.toFile());
      }
      try {
        Process process = builder.start();
        process.getOutputStream().close();
        String output;
        try (InputStream in = process.getInputStream()) {
          output = new String(in.readAllBytes(), NATIVE); // the commands are ASCII but for paths
        }
        if (!process.waitFor(10, TimeUnit.MINUTES)) {
          process.destroyForcibly();
          return new Result(-1, output + System.lineSeparator() + String.join(" ", command) + " did not end in 10 minutes");
        }
        return new Result(process.exitValue(), output);
      } catch (IOException e) {
        return new Result(-1, String.join(" ", command) + " could not start: " + e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return new Result(-1, String.join(" ", command) + " was interrupted");
      }
    }
  }
}

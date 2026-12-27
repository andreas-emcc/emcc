package dev.emcc.ecore.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * The converter's check when ECore starts (M9 C5; owner, 2026-11-17): an admin may give an ffmpeg of their own (CR-0045,
 * {@code emc2.conversions.ffmpeg}), so ECore asks it once for its version and whether it has what a conversion needs:
 * the {@code h264_mf} encoder, the {@code mpeg2video} decoder, and {@code mpegts} both ways. Each run has an empty
 * environment, a folder of its own and {@link #TIMEOUT_SECONDS}, its output in a file there, so no thread is needed.
 *
 * <p>SDK 1.9.0 (CR-0050 point 1, the MCA's B4; M9 C10): an encoder needs besides {@code h264_mf} the {@code rawvideo}
 * demuxer and decoder, the {@code h264} muxer and the {@code h264_metadata} bitstream filter. What it lacks of these
 * makes only encoders unavailable ({@link Result#encoderProblem}): an older converter still converts MPEG-2.
 *
 * <p>CR-0066 point 3 (M12 C8, Linux): the H.264 encoder is the first of {@link Encoder}'s that the converter has:
 * {@code h264_mf} (Windows' own, the Windows release's), {@code libopenh264} (Cisco's OpenH264, the Linux release's; not
 * while {@code emc2.conversions.openh264} is off) or {@code libx264} (an admin's own, possibly GPL, ffmpeg). A converter
 * whose folder has a {@code BUILD.txt} naming Cisco's library and its SHA-256, as the Linux release's has, runs only when
 * that file is there with that SHA-256 and the setting is on (owner, in the CDA's session, 2026-12-20): it would not start
 * without it, and must not load another. An admin's own ffmpeg without such a file is not checked by hash.
 */
final class ConverterCheck {

  static final int TIMEOUT_SECONDS = 10;

  /**
   * What the check found: the converter's version line, what conversions miss and what encoders miss ({@code null}:
   * nothing). An encoder also needs what a conversion needs of the H.264 encoder, so a missing one is both. {@code
   * encoder} is the H.264 encoder chosen ({@code null}: none, or the converter did not run).
   */
  record Result(String version, @Nullable String problem, @Nullable String encoderProblem, @Nullable Encoder encoder) {

    /** The credit Cisco's licence asks for where its library is used (CR-0066 point 4c), or {@code null}. */
    @Nullable String credit() {
      return encoder == Encoder.LIBOPENH264 ? OPENH264_CREDIT : null;
    }
  }

  /** The H.264 encoders ECore drives, in the order it chooses them (CR-0066 point 3). */
  enum Encoder {
    H264_MF("h264_mf"), LIBOPENH264("libopenh264"), LIBX264("libx264");

    /** Its name in ffmpeg's {@code -c:v} and {@code -encoders}. */
    final String ffmpegName;

    Encoder(String ffmpegName) {
      this.ffmpegName = ffmpegName;
    }
  }

  /** Cisco's credit, word for word (CR-0066 point 4c). */
  static final String OPENH264_CREDIT = "OpenH264 Video Codec provided by Cisco Systems, Inc.";

  /** The release's file beside its converter that names Cisco's library, and the most of it that is read. */
  static final String BUILD_TXT = "BUILD.txt";
  private static final int BUILD_TXT_MAX = 64 * 1024;
  private static final Pattern SONAME = Pattern.compile("(?m)^\\s+(libopenh264\\.so\\.[0-9]+)\\s*$");
  private static final Pattern SHA256 = Pattern.compile("(?m)^SHA-256 of the unpacked library[^:\\n]*:\\s*([0-9a-fA-F]{64})\\s*$");

  /** How {@link #firstLine} begins for a converter the system could not start, e.g. for a missing library. */
  private static final String CANNOT_START = "cannot start: ";

  /** Cisco's library as a release's {@code BUILD.txt} names it: its file beside the converter, and its SHA-256. */
  record Library(Path file, String sha256) {}

  /** Runs one command and gives its whole output (stdout and stderr), or throws. Tests give their own. */
  @FunctionalInterface
  interface Runner {
    String run(List<String> command) throws IOException;
  }

  private ConverterCheck() {}

  /** With Cisco's OpenH264 allowed. */
  static Result check(Path ffmpeg, Runner runner) {
    return check(ffmpeg, true, runner);
  }

  /** @param openh264 {@code emc2.conversions.openh264}: whether Cisco's OpenH264 may be used */
  static Result check(Path ffmpeg, boolean openh264, Runner runner) {
    String exe = ffmpeg.toAbsolutePath().toString();
    Library library = library(ffmpeg);
    String refused = library == null ? null : libraryProblem(library, openh264);
    if (refused != null) {
      return new Result("", refused, refused, null);
    }
    try {
      String version = firstLine(runner.run(List.of(exe, "-hide_banner", "-version")));
      List<String> missing = new ArrayList<>();
      List<String> encoderMissing = new ArrayList<>();
      String encoders = runner.run(List.of(exe, "-hide_banner", "-encoders"));
      Encoder encoder = null;
      for (Encoder e : Encoder.values()) {
        if ((e != Encoder.LIBOPENH264 || openh264) && listed(encoders, e.ffmpegName, null)) {
          encoder = e;
          break;
        }
      }
      if (encoder == null) {
        String none = "H.264 encoder (h264_mf, libopenh264" + (openh264 ? "" : ", which emc2.conversions.openh264=false turns off,")
            + " or libx264)";
        missing.add(none);
        encoderMissing.add(none);
      }
      String decoders = runner.run(List.of(exe, "-hide_banner", "-decoders"));
      if (!listed(decoders, "mpeg2video", null)) {
        missing.add("the mpeg2video decoder");
      }
      if (!listed(decoders, "rawvideo", null)) {
        encoderMissing.add("the rawvideo decoder");
      }
      String formats = runner.run(List.of(exe, "-hide_banner", "-formats"));
      if (!listed(formats, "mpegts", 'D')) {
        missing.add("the mpegts demuxer");
      }
      if (!listed(formats, "mpegts", 'E')) {
        missing.add("the mpegts muxer");
      }
      if (!listed(formats, "rawvideo", 'D')) {
        encoderMissing.add("the rawvideo demuxer");
      }
      if (!listed(formats, "h264", 'E')) {
        encoderMissing.add("the h264 muxer");
      }
      if (!named(runner.run(List.of(exe, "-hide_banner", "-bsfs")), "h264_metadata")) {
        encoderMissing.add("the h264_metadata bitstream filter");
      }
      return new Result(version, missing.isEmpty() ? null : "the converter " + exe + " has no " + String.join(", no ", missing),
          encoderMissing.isEmpty() ? null : "the converter " + exe + " has no " + String.join(", no ", encoderMissing), encoder);
    } catch (IOException | RuntimeException e) {
      String blocked = blocked(exe, e);
      String message = ConversionHub.printable(String.valueOf(e.getMessage()));
      String problem = blocked != null ? blocked
          : message.startsWith(CANNOT_START) ? "the converter " + exe + " " + message
          : "the converter " + exe + " did not answer: " + message;
      return new Result("", problem, problem, null);
    }
  }

  /** Cisco's library as the converter's {@code BUILD.txt} names it, or {@code null}: no such file, or it names none. */
  static @Nullable Library library(Path ffmpeg) {
    Path build = ffmpeg.toAbsolutePath().resolveSibling(BUILD_TXT);
    if (!Files.isRegularFile(build)) {
      return null;
    }
    String text;
    try (InputStream in = Files.newInputStream(build)) {
      text = new String(in.readNBytes(BUILD_TXT_MAX), StandardCharsets.UTF_8);
    } catch (IOException e) {
      return null; // as for an own ffmpeg: the converter's own start then says what is wrong
    }
    Matcher soname = SONAME.matcher(text);
    Matcher sum = SHA256.matcher(text);
    return soname.find() && sum.find()
        ? new Library(build.resolveSibling(soname.group(1)), sum.group(1).toLowerCase(Locale.ROOT)) : null;
  }

  /** Why the release's converter may not run for Cisco's library, or {@code null}: it is there, the right one, and allowed. */
  static @Nullable String libraryProblem(Library library, boolean openh264) {
    if (!openh264) {
      return "Cisco's OpenH264 is turned off (emc2.conversions.openh264=false), and the converter needs it";
    }
    if (!Files.isRegularFile(library.file())) {
      return "Cisco's OpenH264 library " + library.file() + " is not installed: run install-openh264.sh in emcc's folder, "
          + "then restart emcc (see " + library.file().resolveSibling(BUILD_TXT) + ")";
    }
    String sum;
    try {
      sum = sha256(library.file());
    } catch (IOException e) {
      return "Cisco's OpenH264 library " + library.file() + " could not be read: " + e.getClass().getSimpleName();
    }
    return sum.equals(library.sha256()) ? null
        : "Cisco's OpenH264 library " + library.file() + " is not the one " + BUILD_TXT + " names (its SHA-256 differs): "
            + "install it again with install-openh264.sh";
  }

  /** A file's SHA-256 in lower-case hex. */
  static String sha256(Path file) throws IOException {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    try (InputStream in = Files.newInputStream(file)) {
      byte[] buffer = new byte[64 * 1024];
      for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
        digest.update(buffer, 0, n);
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  /**
   * The owner's AJI A (M10): Windows 11's Smart App Control, on by default on a new install, refuses to start an unsigned
   * ffmpeg. Java's {@code IOException} then carries Windows' error: {@code CreateProcess error=4551}
   * (ERROR_SYSTEM_INTEGRITY_POLICY_VIOLATION, "An Application Control policy has blocked this file"), or {@code
   * error=1260} (ERROR_ACCESS_DISABLED_BY_POLICY, a policy such as AppLocker or a software restriction). Said plainly,
   * with where to read on; {@code null} for any other failure.
   */
  static @Nullable String blocked(String exe, Throwable e) {
    String message = String.valueOf(e.getMessage());
    if (e instanceof IOException && (message.contains("error=4551") || message.contains("error=1260"))) {
      return "Windows blocked " + exe + " (Smart App Control or another application control policy); see the readme";
    }
    return null;
  }

  /** Whether a plain listing (ffmpeg's {@code -bsfs}: a heading, then one name a line) names {@code name}. */
  static boolean named(String listing, String name) {
    return listing.lines().skip(1).anyMatch(line -> line.strip().equals(name));
  }

  /**
   * Whether a listing (after its {@code ---} line) has {@code name} as its second column; with {@code flag}, also with
   * that letter in its first column (the formats' D for demuxing, E for muxing, over all lines of the name).
   */
  static boolean listed(String listing, String name, @Nullable Character flag) {
    boolean after = false;
    for (String line : listing.split("\\R")) {
      String t = line.strip();
      if (!after) {
        after = t.startsWith("---");
        continue;
      }
      String[] cols = t.split("\\s+");
      if (cols.length >= 2 && cols[1].equals(name) && (flag == null || cols[0].indexOf(flag) >= 0)) {
        return true;
      }
    }
    return false;
  }

  private static String firstLine(String text) {
    String first = text.strip().lines().findFirst().orElse("");
    if (first.contains("error while loading shared libraries")) { // Linux's loader, exit 127 before ffmpeg runs (the MCA's B3)
      throw new IllegalStateException(CANNOT_START + first);
    }
    if (!first.toLowerCase(Locale.ROOT).startsWith("ffmpeg version")) {
      throw new IllegalStateException("not ffmpeg: " + first);
    }
    return first;
  }

  /** The real run: an empty environment, a folder of its own, the output in a file there; killed after the timeout. */
  static String run(List<String> command) throws IOException {
    Path folder = Files.createTempDirectory("emcc-conversion-check-");
    try {
      Path out = folder.resolve("out.txt");
      ProcessBuilder pb = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true)
          .redirectOutput(out.toFile()).redirectInput(ProcessBuilder.Redirect.from(nullFile()));
      pb.environment().clear();
      Process p = pb.start();
      try {
        if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
          p.destroyForcibly();
          p.waitFor(1, TimeUnit.SECONDS); // so that its folder is free to remove (Windows)
          throw new IOException("no answer within " + TIMEOUT_SECONDS + " s");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        p.destroyForcibly();
        throw new IOException("interrupted");
      }
      try (InputStream in = Files.newInputStream(out)) {
        return new String(in.readNBytes(1 << 20), StandardCharsets.UTF_8); // at most 1 MiB, whatever it wrote
      }
    } finally {
      delete(folder);
    }
  }

  private static java.io.File nullFile() {
    return new java.io.File(ConversionLimits.windows() ? "NUL" : "/dev/null");
  }

  /** Removes a folder of the converter's and what is in it; what cannot be removed stays (logged by the caller). */
  static boolean delete(Path folder) {
    return remove(folder) == null;
  }

  /** Removes a folder and what is in it: {@code null} when it is gone, else why not (the exception, never its content). */
  static @Nullable String remove(Path folder) {
    if (!Files.exists(folder)) {
      return null;
    }
    try (Stream<Path> all = Files.walk(folder)) {
      for (Path p : all.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(p);
      }
      return null;
    } catch (IOException | UncheckedIOException e) {
      return e.getClass().getSimpleName();
    }
  }
}

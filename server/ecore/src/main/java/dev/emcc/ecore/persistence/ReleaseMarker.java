package dev.emcc.ecore.persistence;

import dev.emcc.ecore.json.ModelJson;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * ADR-0076 point 3 (M12 C6): {@code data/release.json}, the release that last ran on this data folder, its date and the
 * release before it. ECore writes it at a start whose release differs from the one it names, before the picture is
 * opened; the upgrade tool reads it (a fresh folder has none). A marker naming a newer release is logged as a warning
 * and replaced (owner, in the CDA's session, 2026-12-12): the stores keep their own version checks.
 *
 * <pre>{"format": "emcc-release/1", "release": "M12", "date": "2026-12-20", "previous": "M11"}</pre>
 *
 * {@code date} is the release's build date, left out when not known; {@code previous} is left out when there was no
 * marker (a release before M12, or a new data folder).
 */
public final class ReleaseMarker {

  private static final Logger LOG = LoggerFactory.getLogger(ReleaseMarker.class);
  public static final String FILE = "release.json";
  public static final String FORMAT = "emcc-release/1";
  /** A release's name: M, the milestone's number, a point release's number; anything after it (-RC1) is not compared. */
  private static final Pattern NAME = Pattern.compile("M(\\d{1,6})(?:\\.(\\d{1,6}))?(?![0-9.]).*");

  /** The release that starts: its name ({@code emcc.version}, "dev" in a developer run) and build date, if known. */
  public record Release(String name, @Nullable String date) {
    public Release {
      Objects.requireNonNull(name, "name");
      if (name.isBlank()) {
        throw new IllegalArgumentException("a release's name must not be blank");
      }
    }
  }

  /** What the marker said: the release that last ran, and the one before it; either may be null. */
  public record Stored(@Nullable String release, @Nullable String previous) {}

  private ReleaseMarker() {}

  /** The marker in {@code dataFolder}, or null when there is none. A marker that cannot be read counts as none, logged. */
  public static @Nullable Stored read(Path dataFolder, ModelJson json) {
    Path file = dataFolder.resolve(FILE);
    if (!Files.isRegularFile(file)) {
      return null;
    }
    try {
      JsonNode root = json.parse(Files.readString(file, StandardCharsets.UTF_8));
      if (!root.isObject() || !FORMAT.equals(text(root, "format"))) {
        LOG.warn("{} is not of the format {}; it is replaced", file, FORMAT);
        return null;
      }
      return new Stored(text(root, "release"), text(root, "previous"));
    } catch (IOException | RuntimeException e) {
      LOG.warn("{} cannot be read, so it is replaced: {}", file, e.getMessage());
      return null;
    }
  }

  /**
   * Writes the marker when {@code release} is not the one it names. Returns what it said before, null without one.
   *
   * @throws UncheckedIOException if the marker cannot be written: the start stops
   */
  public static @Nullable Stored update(Path dataFolder, Release release, ModelJson json) {
    Stored stored = read(dataFolder, json);
    String last = stored == null ? null : stored.release();
    if (release.name().equals(last)) {
      return stored;
    }
    if (last != null && newer(last, release.name())) {
      LOG.warn("This data folder last ran with emcc {}, newer than this release, {}; going on, as the stores check "
          + "their own versions (ADR-0076)", last, release.name());
    }
    ObjectNode root = JsonNodeFactory.instance.objectNode();
    root.put("format", FORMAT);
    root.put("release", release.name());
    if (release.date() != null && !release.date().isBlank()) {
      root.put("date", release.date().strip());
    }
    if (last != null) {
      root.put("previous", last);
    }
    Path file = dataFolder.resolve(FILE);
    try {
      PluginDocumentStore.write(file, root.toString());
    } catch (IOException e) {
      throw new UncheckedIOException("cannot write " + file, e);
    }
    LOG.info("emcc {} starts on this data folder{} ({})", release.name(),
        last == null ? " for the first time" : ", which last ran with " + last, FILE);
    return stored;
  }

  /** Whether release {@code a} is newer than {@code b}, both of the form M12 or M12.1 (with anything after it); else false. */
  static boolean newer(String a, String b) {
    long[] x = number(a);
    long[] y = number(b);
    if (x == null || y == null) {
      return false;
    }
    return x[0] != y[0] ? x[0] > y[0] : x[1] > y[1];
  }

  private static long @Nullable [] number(String name) {
    Matcher m = NAME.matcher(name);
    if (!m.matches()) {
      return null;
    }
    return new long[] {Long.parseLong(m.group(1)), m.group(2) == null ? 0 : Long.parseLong(m.group(2))};
  }

  private static @Nullable String text(JsonNode n, String name) {
    JsonNode v = n.get(name);
    return v == null || !v.isString() || v.asString().isBlank() ? null : v.asString();
  }
}

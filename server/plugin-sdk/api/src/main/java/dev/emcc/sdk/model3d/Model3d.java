package dev.emcc.sdk.model3d;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * SDK 1.11.0 (CR-0059 part 1 point 4): one model of the library, in a full and a coarse version.
 *
 * <pre>{@code
 * Model3d tank = context.models().model("tank");
 * Mesh mesh = lengthInPixels < 64 ? tank.coarse() : tank.full();   // fmv's rule, ADR-0067 point 5
 * }</pre>
 *
 * <p>A plugin chooses which version to draw. Both are in {@link Mesh}'s frame. ECore makes the
 * coarse version from the full one, by vertex clustering on a grid of 20 cells along the model's
 * length or an equal method.
 *
 * @param id lower-case words joined by {@code -}, 1 to {@link #MAX_ID_LENGTH} characters, e.g. {@code
 *     tank}, {@code truck}, {@code helicopter}, {@code fighter}
 * @param full the full mesh
 * @param coarse at most {@link #MAX_COARSE_TRIANGLES} triangles, and no more than {@code full}
 */
public record Model3d(String id, Mesh full, Mesh coarse) {

  /** The most triangles a coarse version has, 2 048. */
  public static final int MAX_COARSE_TRIANGLES = 2_048;

  /** The longest id, 32 characters. */
  public static final int MAX_ID_LENGTH = 32;

  private static final Pattern ID = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");

  public Model3d {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(full, "full");
    Objects.requireNonNull(coarse, "coarse");
    checkId(id);
    if (coarse.triangles() > MAX_COARSE_TRIANGLES) {
      throw new IllegalArgumentException("a coarse version has at most " + MAX_COARSE_TRIANGLES + " triangles: " + coarse.triangles());
    }
    if (coarse.triangles() > full.triangles()) {
      throw new IllegalArgumentException("a coarse version has no more triangles than the full one: " + coarse.triangles() + " > " + full.triangles());
    }
  }

  /**
   * SDK 1.13.0 (CR-0063): returns {@code id} if it is a valid model id: lower-case words joined by
   * {@code -}, starting with a letter, 1 to {@link #MAX_ID_LENGTH} characters. An admin's file
   * {@code <id>.glb} and a rule's {@code model} follow it.
   *
   * @throws IllegalArgumentException otherwise
   */
  public static String checkId(String id) {
    Objects.requireNonNull(id, "id");
    if (id.length() > MAX_ID_LENGTH || !ID.matcher(id).matches()) {
      throw new IllegalArgumentException("a model id is lower-case words joined by -, 1 to " + MAX_ID_LENGTH + " characters: " + id);
    }
    return id;
  }

  /** The full mesh's extent along y, forward, in metres. */
  public double length() {
    return (double) full.maxY() - full.minY();
  }

  /** The full mesh's extent along x, to the right, in metres. */
  public double width() {
    return (double) full.maxX() - full.minX();
  }

  /** The full mesh's extent along z, up, in metres. */
  public double height() {
    return (double) full.maxZ() - full.minZ();
  }
}

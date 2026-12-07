package dev.emcc.sdk.model3d;

import java.util.Arrays;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.11.0 (CR-0059 part 1 point 5): an immutable triangle mesh with one colour per triangle.
 *
 * <pre>{@code
 * Mesh box = Mesh.of(positions, colours);     // copies and checks both arrays
 * float[] xyz = model.coarse().positions();   // a fresh copy: copy once and keep it, never per frame
 * }</pre>
 *
 * <p><b>The frame:</b> metres, <b>x to the model's right, y forward, z up</b> (right-handed). A
 * library model's box is centred on x = 0 and y = 0, and its lowest point is at z = 0, so <b>at
 * heading 0 the axes are the local east, north and up</b>. At heading h (clockwise from true north),
 * east = x · cos h + y · sin h, north = −x · sin h + y · cos h, and up = z. {@link #of} does not check
 * the centring, so a test may build any mesh; the library's meshes keep it.
 *
 * <p><b>The faces:</b> each triangle's corners run counter-clockwise seen from outside, glTF's front
 * face. <b>The colours:</b> linear RGB, 0 to 1, one per triangle.
 *
 * <p><b>The arrays come as fresh copies</b>, up to about 590 KB for a full mesh. So a plugin copies
 * once and keeps its own: {@code fmv}'s compute task copies the meshes when it starts.
 */
public final class Mesh {

  /** The most triangles a mesh has, 16 384. */
  public static final int MAX_TRIANGLES = 16_384;

  private final float[] positions;
  private final float[] colours;
  private final float minX;
  private final float maxX;
  private final float minY;
  private final float maxY;
  private final float minZ;
  private final float maxZ;

  private Mesh(float[] positions, float[] colours) {
    this.positions = positions;
    this.colours = colours;
    float[] lo = {Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY};
    float[] hi = {Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};
    for (int i = 0; i < positions.length; i++) {
      int axis = i % 3;
      lo[axis] = Math.min(lo[axis], positions[i]);
      hi[axis] = Math.max(hi[axis], positions[i]);
    }
    this.minX = lo[0];
    this.maxX = hi[0];
    this.minY = lo[1];
    this.maxY = hi[1];
    this.minZ = lo[2];
    this.maxZ = hi[2];
  }

  /**
   * A mesh of copies of the two arrays.
   *
   * @param positions 9 floats a triangle: its three corners' x, y and z, in metres; all finite
   * @param colours 3 floats a triangle: linear RGB, each 0 to 1
   * @throws IllegalArgumentException for 0 or more than {@link #MAX_TRIANGLES} triangles, arrays
   *     that do not fit each other, or a value that is not finite or (a colour) not 0 to 1
   */
  public static Mesh of(float[] positions, float[] colours) {
    Objects.requireNonNull(positions, "positions");
    Objects.requireNonNull(colours, "colours");
    if (positions.length % 9 != 0) {
      throw new IllegalArgumentException("positions are 9 floats a triangle: " + positions.length);
    }
    int triangles = positions.length / 9;
    if (triangles < 1 || triangles > MAX_TRIANGLES) {
      throw new IllegalArgumentException("a mesh has 1 to " + MAX_TRIANGLES + " triangles: " + triangles);
    }
    if (colours.length != 3 * triangles) {
      throw new IllegalArgumentException("colours are 3 floats a triangle: " + colours.length + " for " + triangles + " triangles");
    }
    float[] p = positions.clone();
    float[] c = colours.clone();
    for (int i = 0; i < p.length; i++) {
      if (!Float.isFinite(p[i])) {
        throw new IllegalArgumentException("position " + i + " is not finite: " + p[i]);
      }
    }
    for (int i = 0; i < c.length; i++) {
      if (!(c[i] >= 0f && c[i] <= 1f)) {
        throw new IllegalArgumentException("colour " + i + " is not 0 to 1: " + c[i]);
      }
    }
    return new Mesh(p, c);
  }

  /** The number of triangles, 1 to {@link #MAX_TRIANGLES}. */
  public int triangles() {
    return positions.length / 9;
  }

  /** A fresh copy of the positions, 9 floats a triangle. */
  public float[] positions() {
    return positions.clone();
  }

  /** A fresh copy of the colours, 3 floats a triangle. */
  public float[] colours() {
    return colours.clone();
  }

  public float minX() {
    return minX;
  }

  public float maxX() {
    return maxX;
  }

  public float minY() {
    return minY;
  }

  public float maxY() {
    return maxY;
  }

  public float minZ() {
    return minZ;
  }

  public float maxZ() {
    return maxZ;
  }

  /** Equal when both arrays are equal, value by value. */
  @Override
  public boolean equals(@Nullable Object other) {
    return other instanceof Mesh m && Arrays.equals(positions, m.positions) && Arrays.equals(colours, m.colours);
  }

  @Override
  public int hashCode() {
    return 31 * Arrays.hashCode(positions) + Arrays.hashCode(colours);
  }

  /** The triangles and the box. */
  @Override
  public String toString() {
    return "Mesh[" + triangles() + " triangles, x " + minX + ".." + maxX + ", y " + minY + ".." + maxY + ", z " + minZ + ".." + maxZ + "]";
  }
}

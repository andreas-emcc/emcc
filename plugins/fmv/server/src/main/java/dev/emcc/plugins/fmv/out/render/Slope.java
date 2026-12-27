package dev.emcc.plugins.fmv.out.render;

import dev.emcc.plugins.fmv.out.geo.Wgs84;
import dev.emcc.plugins.fmv.out.terrain.Terrain;

/**
 * A ground track's model on the slope (brief section 14 function 53; ADR-0070 point 10): the plane
 * fitted to nine heights over its box, and the model's axes turned onto it.
 *
 * <p>The nine heights are the renderer's own look-up ({@link Terrain#height}, bilinear), at 3 × 3
 * points over the model's full version's box in its own level frame (x right, y forward, z up):
 * across it at −W/2, 0 and +W/2 and along it at −L/2, 0 and +L/2 from the box's centre. The plane
 * z = a + b · x + c · y is their least-squares fit; on that symmetric grid it is three sums.
 *
 * <p>The axes (owner, in PCA-fmv's session, 2026-12-12: the cheaper calculation): the forward axis
 * keeps the heading and rises with the plane, (0, 1, c), so the pitch is atan(c) as the brief says;
 * up is the plane's normal, (−b, −c, 1); right is forward × up. The model's base then lies exactly
 * on the fitted plane, and its roll, the right axis' slope, is atan(b / √(1 + c²)): atan(b) where the
 * ground does not rise along the heading, and within about 1.3° of it on 20° both ways. Two square
 * roots and a cross product, no sine or arctangent.
 */
final class Slope {

  private Slope() {}

  /**
   * Fits the plane under a ground track's model.
   *
   * @param sinH the heading's sine
   * @param cosH the heading's cosine
   * @param out {@code a}, {@code b} and {@code c}: the plane's height at the track's position
   *     (metres HAE), and its rise per metre to the model's right and forward
   * @return false where any of the nine points has no height (no tile, or next to a post without data): the model
   *     then stands level, as before (brief function 53)
   */
  static boolean fit(Terrain terrain, double lon, double lat, double sinH, double cosH, double minX, double maxX, double minY, double maxY,
      double[] out) {
    double cx = (minX + maxX) / 2;
    double cy = (minY + maxY) / 2;
    double hw = (maxX - minX) / 2;
    double hl = (maxY - minY) / 2;
    double degreesPerMetreNorth = Math.toDegrees(1 / Wgs84.meridianRadius(lat));
    double degreesPerMetreEast = Math.toDegrees(1 / (Wgs84.primeVerticalRadius(lat) * Math.cos(Math.toRadians(lat))));
    double z0 = 0;
    double sum = 0;
    double across = 0;
    double along = 0;
    // the centre first, so that the sum of the others' differences from it is exact on level ground
    for (int k = 0; k < 9; k++) {
      int m = k == 0 ? 4 : k <= 4 ? k - 1 : k; // the 3 × 3 row by row, its centre (4) first
      int i = m % 3 - 1;
      int j = m / 3 - 1;
      double x = cx + i * hw;
      double y = cy + j * hl;
      double east = x * cosH + y * sinH;
      double north = -x * sinH + y * cosH;
      double z = terrain.height(lon + east * degreesPerMetreEast, lat + north * degreesPerMetreNorth);
      if (Double.isNaN(z)) {
        return false;
      }
      if (k == 0) {
        z0 = z;
      } else {
        sum += z - z0;
      }
      across += i * z;
      along += j * z;
    }
    double b = hw > 0 ? across / (6 * hw) : 0;
    double c = hl > 0 ? along / (6 * hl) : 0;
    out[0] = z0 + sum / 9 - b * cx - c * cy;
    out[1] = b;
    out[2] = c;
    return true;
  }

  /**
   * The model's axes turned onto a plane of rise {@code b} to its right and {@code c} forward, in its
   * own level frame: {@code out[0..2]} right, {@code out[3..5]} forward, {@code out[6..8]} up, each a
   * unit vector.
   */
  static void axes(double b, double c, double[] out) {
    double f = 1 / Math.sqrt(1 + c * c);
    double u = 1 / Math.sqrt(1 + b * b + c * c);
    // forward (0, 1, c) · f; up (−b, −c, 1) · u; right = forward × up
    out[3] = 0;
    out[4] = f;
    out[5] = c * f;
    out[6] = -b * u;
    out[7] = -c * u;
    out[8] = u;
    out[0] = out[4] * out[8] - out[5] * out[7];
    out[1] = out[5] * out[6] - out[3] * out[8];
    out[2] = out[3] * out[7] - out[4] * out[6];
  }
}

package dev.emcc.plugins.fmv.out.geo;

/**
 * EPSG:3857, Web Mercator (EPSG's Popular Visualisation Pseudo-Mercator; brief section 13 function 47):
 * {@code fmv}'s own conversion, no library. The sphere has WGS84's semi-major axis {@link #R}, and
 * emcc's longitude and latitude go in as they are (no datum shift). Coordinates are longitude and
 * latitude in degrees, or easting and northing in metres, x before y.
 */
public final class WebMercator {

  /** WGS84's semi-major axis, the sphere's radius, in metres. */
  public static final double R = 6_378_137;

  /** The projection's edge north and south, in degrees: the latitude where y is ±πR. */
  public static final double MAX_LATITUDE = 85.05112878;

  /** The lowest and the highest zoom level the grid uses (function 47). */
  public static final int MIN_LEVEL = 0;

  public static final int MAX_LEVEL = 22;

  private WebMercator() {}

  /** x = R · λ and y = R · ln(tan(π/4 + φ/2)), λ and φ in radians. */
  public static void forward(double lonDeg, double latDeg, double[] out) {
    out[0] = R * Math.toRadians(lonDeg);
    out[1] = R * Math.log(Math.tan(Math.PI / 4 + Math.toRadians(latDeg) / 2));
  }

  /** λ = x / R and φ = 2 · atan(exp(y / R)) − π/2. */
  public static void inverse(double x, double y, double[] out) {
    out[0] = Math.toDegrees(x / R);
    out[1] = Math.toDegrees(2 * Math.atan(Math.exp(y / R)) - Math.PI / 2);
  }

  /** Whether a latitude is within the projection's edge. */
  public static boolean inside(double latDeg) {
    return Math.abs(latDeg) <= MAX_LATITUDE;
  }

  /** A pixel at a zoom level, in metres of the projection: 2πR / (256 · 2^level), for both tile sizes. */
  public static double pixelMetres(int level) {
    return 2 * Math.PI * R / (256 * Math.pow(2, level));
  }

  /**
   * The zoom level whose ground size per pixel at a latitude, {@link #pixelMetres} · cos φ, is nearest
   * {@code metresPerPixel}, nearest by ratio, of levels 0 to 22 (function 47): at 62.4° N and 1 m, 16.
   */
  public static int level(double metresPerPixel, double latDeg) {
    double cos = Math.cos(Math.toRadians(Math.max(-MAX_LATITUDE, Math.min(MAX_LATITUDE, latDeg))));
    int best = MIN_LEVEL;
    double bestRatio = Double.POSITIVE_INFINITY;
    for (int z = MIN_LEVEL; z <= MAX_LEVEL; z++) {
      double ratio = Math.abs(Math.log(pixelMetres(z) * cos / metresPerPixel));
      if (ratio < bestRatio) {
        bestRatio = ratio;
        best = z;
      }
    }
    return best;
  }
}

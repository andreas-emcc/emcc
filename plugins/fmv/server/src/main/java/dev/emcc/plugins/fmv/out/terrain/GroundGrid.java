package dev.emcc.plugins.fmv.out.terrain;

/**
 * {@code fmv}'s two fixed grids of ground heights in WGS84 (brief section 14, function 51; G7 and
 * the owner's GQ1 B): tiles of {@link #POSTS} × {@link #POSTS} posts, the posts {@link
 * #spacingMetres()} apart in latitude and the same angle in longitude (1° = {@link
 * #METRES_PER_DEGREE} m), so a tile spans 127 intervals. Neighbouring tiles share their edge posts,
 * and a tile's corners are posts on the grid from longitude −180 and latitude −90.
 */
public enum GroundGrid {
  /** The fine tiles, within 2 km of where a camera looks: posts 10 m apart, a tile 1 270 m. */
  FINE(10),
  /** The coarse ring, 10 km round the camera: posts 80 m apart, a tile 10 160 m. */
  COARSE(80);

  /** Posts a tile has each way. */
  public static final int POSTS = 128;

  /** Metres in a degree of latitude, and the angle of a post's spacing in longitude. */
  public static final double METRES_PER_DEGREE = 111_320;

  private final double spacingMetres;
  private final double step;
  private final double span;

  GroundGrid(double spacingMetres) {
    this.spacingMetres = spacingMetres;
    this.step = spacingMetres / METRES_PER_DEGREE;
    this.span = step * (POSTS - 1);
  }

  /** The posts' spacing, metres north to south. */
  public double spacingMetres() {
    return spacingMetres;
  }

  /** The posts' spacing in degrees, both ways. */
  public double step() {
    return step;
  }

  /** A tile's width and height in degrees: 127 steps. */
  public double span() {
    return span;
  }

  /** The column of the tile that holds a longitude; a point on a tile's east edge is in the next. */
  public int column(double lonDeg) {
    return (int) Math.floor((lonDeg + 180) / span);
  }

  /** The row of the tile that holds a latitude; a point on a tile's north edge is in the next. */
  public int row(double latDeg) {
    return (int) Math.floor((latDeg + 90) / span);
  }
}

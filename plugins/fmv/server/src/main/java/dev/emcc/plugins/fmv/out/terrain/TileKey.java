package dev.emcc.plugins.fmv.out.terrain;

/**
 * One tile of a {@link GroundGrid} by its column (from longitude −180) and row (from latitude −90):
 * its box is {@code west}, {@code south}, {@code east} and {@code north}, each a post of the grid.
 *
 * @param grid the fine or the coarse grid
 * @param column from 0 at longitude −180
 * @param row from 0 at latitude −90
 */
public record TileKey(GroundGrid grid, int column, int row) {

  /** The tile that holds a point. */
  public static TileKey containing(GroundGrid grid, double lonDeg, double latDeg) {
    return new TileKey(grid, grid.column(lonDeg), grid.row(latDeg));
  }

  public double west() {
    return -180 + column * grid.span();
  }

  public double south() {
    return -90 + row * grid.span();
  }

  public double east() {
    return west() + grid.span();
  }

  public double north() {
    return south() + grid.span();
  }

  /**
   * Whether the whole box lies within longitude −180 to 180 and latitude −90 to 90, as {@code
   * terrain.heights} takes a box: a tile across the antimeridian or a pole is never asked (its ground
   * is flat at 0 m).
   */
  public boolean inRange() {
    return west() >= -180 && east() <= 180 && south() >= -90 && north() <= 90;
  }

  /** A short name for logs and the inbox's key, e.g. {@code fine:16807:13336}. */
  public String name() {
    return grid.name().toLowerCase(java.util.Locale.ROOT) + ":" + column + ":" + row;
  }
}

package dev.emcc.plugins.fmv.out.terrain;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The ground a compute task holds: its tiles of {@code terrain.heights} by key (brief section 14,
 * function 51). It is the task's own state (section 10.3 point 12), never shared. A point takes a
 * held fine tile where there is one, else a held coarse tile, else no height ({@code NaN}: the
 * renderer's flat 0 m, O5); no blending at the edge between them. The renderer, the frame centre and
 * corners, and the models read this one surface; it asks many times a frame, so it keeps the last
 * tile of each grid it used.
 */
public final class Terrain {

  private final Map<TileKey, GroundTile> tiles = new HashMap<>();
  private final Last fine = new Last(GroundGrid.FINE);
  private final Last coarse = new Last(GroundGrid.COARSE);

  /** The last tile of a grid looked at, or none held there. */
  private final class Last {
    final GroundGrid grid;
    int column = Integer.MIN_VALUE;
    int row = Integer.MIN_VALUE;
    @Nullable GroundTile tile;

    Last(GroundGrid grid) {
      this.grid = grid;
    }

    @Nullable GroundTile at(double lonDeg, double latDeg) {
      int c = grid.column(lonDeg);
      int r = grid.row(latDeg);
      if (c != column || r != row) {
        column = c;
        row = r;
        tile = tiles.get(new TileKey(grid, c, r));
      }
      return tile;
    }

    void forget() {
      column = Integer.MIN_VALUE;
      row = Integer.MIN_VALUE;
      tile = null;
    }
  }

  /** Adds a tile, or replaces the one of its key (an incomplete answer by the complete one). */
  public void put(GroundTile tile) {
    tiles.put(tile.key(), tile);
    forget();
  }

  /** Removes a tile. */
  public void remove(TileKey key) {
    tiles.remove(key);
    forget();
  }

  public boolean has(TileKey key) {
    return tiles.containsKey(key);
  }

  public int size() {
    return tiles.size();
  }

  private void forget() {
    fine.forget();
    coarse.forget();
  }

  /** The height at a point, metres HAE; {@code NaN} where no tile is held, or next to a post without data. */
  public double height(double lonDeg, double latDeg) {
    if (tiles.isEmpty()) {
      return Double.NaN;
    }
    GroundTile tile = fine.at(lonDeg, latDeg);
    if (tile == null) {
      tile = coarse.at(lonDeg, latDeg);
    }
    return tile == null ? Double.NaN : tile.height(lonDeg, latDeg);
  }
}

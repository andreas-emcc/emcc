package dev.emcc.plugins.fmv.out.render;

/**
 * One track the worker kept for a frame (brief section 12 functions 40 and 41): which model, where
 * and how it stands, and its classification, for the frame's (function 42). Immutable, so the worker
 * posts it to the compute task in the frame.
 *
 * @param track the track's id, for what the raster keeps per track from frame to frame (the coarse
 *     or full version, AKF A)
 * @param model the library's model id, e.g. {@code tank}
 * @param lon its longitude
 * @param lat its latitude
 * @param height its height in metres HAE for an air track; {@link Double#NaN} for a ground track,
 *     which stands on the ground (the terrain, else 0 m HAE)
 * @param heading 0 to below 360, clockwise from true north
 * @param rank its classification's place in the camera's policy's order, lowest 0
 * @param classification ST 0102's classification for it, 1 to 5, through the link's names
 */
public record ModelPlace(String track, String model, double lon, double lat, double height, double heading, int rank, int classification) {

  /** Whether it stands on the ground. */
  public boolean onGround() {
    return Double.isNaN(height);
  }
}

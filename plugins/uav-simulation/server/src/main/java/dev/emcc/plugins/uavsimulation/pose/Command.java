package dev.emcc.plugins.uavsimulation.pose;

/**
 * A controller's command for a Controlled camera (M11, brief functions 28 and section 12.2): angles or
 * a point to look at, and the horizontal field of view, which replaces the camera's setting (U13).
 * The channel's schema has checked the values; these records refuse only what the geometry cannot use.
 */
public sealed interface Command {

  /** The horizontal field of view, degrees. */
  double horizontalFov();

  /**
   * Angles: an azimuth, clockwise, and a depression, positive down.
   *
   * @param azimuth 0 to below 360 (360 is taken as 0)
   * @param depression −90 to 90
   * @param north whether the azimuth is relative to true north ({@code relativeTo} {@code north}),
   *     else to the platform's heading ({@code vehicle})
   * @param horizontalFov degrees
   */
  record Aimed(double azimuth, double depression, boolean north, double horizontalFov) implements Command {
    public Aimed {
      if (!(azimuth >= 0 && azimuth <= 360)) {
        throw new IllegalArgumentException("azimuth must be 0 to 360: " + azimuth);
      }
      azimuth = Angles.azimuth(azimuth);
      if (!(depression >= -90 && depression <= 90)) {
        throw new IllegalArgumentException("depression must be -90 to 90: " + depression);
      }
      requireFov(horizontalFov);
    }
  }

  /**
   * A point to look at, aimed as Track a point each frame (brief function 6).
   *
   * @param longitude the point's longitude
   * @param latitude the point's latitude
   * @param height metres HAE
   * @param horizontalFov degrees
   */
  record LookAt(double longitude, double latitude, double height, double horizontalFov) implements Command {
    public LookAt {
      if (!(longitude >= -180 && longitude <= 180) || !(latitude >= -90 && latitude <= 90) || !Double.isFinite(height)) {
        throw new IllegalArgumentException("not a point (lon, lat order!): " + longitude + ", " + latitude + ", " + height);
      }
      requireFov(horizontalFov);
    }
  }

  private static void requireFov(double horizontalFov) {
    if (!(horizontalFov > 0 && horizontalFov < 180)) {
      throw new IllegalArgumentException("horizontal field of view must be above 0 and below 180: " + horizontalFov);
    }
  }
}

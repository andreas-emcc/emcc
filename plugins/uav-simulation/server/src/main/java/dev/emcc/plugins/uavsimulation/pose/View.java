package dev.emcc.plugins.uavsimulation.pose;

import java.util.Objects;

/**
 * Whether a track is in a pose's view (brief function 22, U12; CR-0059 part 3 point 3), for the 3D
 * models {@code fmv} draws. The camera's frame is the pose's full pointing, the sway included, aimed as
 * {@link Footprint} aims it ({@code fmv}'s {@code Camera}), on WGS84 through ECEF.
 *
 * <ul>
 *   <li><b>In view:</b> the direction from the camera to the point is ahead of it and within both
 *       half-angles of the field of view, horizontal and vertical, each widened by the angle the model's
 *       length subtends at its distance, {@code atan(length / distance)}, up to {@link #MAX_HALF_ANGLE}.
 *   <li><b>Near:</b> a point nearer than the model's length counts as in view.
 *   <li><b>A ground track</b> ({@link #seesVertical}) is tested along the vertical at its position from
 *       0 m HAE to the camera's height, any point of it counting, since its ground height is {@code fmv}'s
 *       terrain and not known here. Its distance is the one to its 0 m point.
 * </ul>
 */
public final class View {

  /** The widest half-angle tested, degrees: a wider one would have no tangent. */
  static final double MAX_HALF_ANGLE = 89.9;

  /** A point closer than this ahead of the camera, metres, is not ahead of it. */
  private static final double AHEAD = 1e-6;

  private final double[] camera;
  private final double[] forward;
  private final double[] right;
  private final double[] up;
  private final double halfH;
  private final double halfV;
  private final double height;

  private View(double[] camera, double[][] axes, double halfH, double halfV, double height) {
    this.camera = camera;
    this.forward = axes[0];
    this.right = axes[1];
    this.up = axes[2];
    this.halfH = halfH;
    this.halfV = halfV;
    this.height = height;
  }

  /** The view of {@code pose}. */
  public static View of(Pose pose) {
    Objects.requireNonNull(pose, "pose");
    double lon = pose.position().longitude();
    double lat = pose.position().latitude();
    double height = pose.position().altitude() == null ? 0 : pose.position().altitude();
    double[][] ned = Footprint.axes(pose);
    double[][] ecef = new double[3][];
    for (int i = 0; i < 3; i++) {
      ecef[i] = nedToEcef(lon, lat, ned[i]);
    }
    return new View(LookAngles.ecef(lon, lat, height), ecef, pose.horizontalFov() / 2, pose.verticalFov() / 2, height);
  }

  /** The straight-line distance from the camera to the point, metres. */
  public double distance(double lon, double lat, double h) {
    double[] p = LookAngles.ecef(lon, lat, h);
    return Math.sqrt(sq(p[0] - camera[0]) + sq(p[1] - camera[1]) + sq(p[2] - camera[2]));
  }

  /** An air track: whether the point at height {@code h} (metres HAE) is in view, for a model {@code length} metres long. */
  public boolean sees(double lon, double lat, double h, double length) {
    double distance = distance(lon, lat, h);
    return distance < length || along(lon, lat, h, h, distance, length);
  }

  /** A ground track: whether any point of the vertical from 0 m HAE to the camera's height is in view. */
  public boolean seesVertical(double lon, double lat, double length) {
    double distance = distance(lon, lat, 0);
    return distance < length || along(lon, lat, Math.min(0, height), Math.max(0, height), distance, length);
  }

  /**
   * Whether a point of the vertical at {@code lon}, {@code lat} between heights {@code lo} and {@code
   * hi} is in view. Along the vertical, the point's position in the camera's frame is linear in its
   * height (the ellipsoid's normal is fixed there), so each bound of the view is one linear inequality,
   * and the heights that meet them all are one interval.
   */
  private boolean along(double lon, double lat, double lo, double hi, double distance, double length) {
    double widen = Math.toDegrees(Math.atan(length / Math.max(distance, 1e-9)));
    double kH = Math.tan(Math.toRadians(Math.min(halfH + widen, MAX_HALF_ANGLE)));
    double kV = Math.tan(Math.toRadians(Math.min(halfV + widen, MAX_HALF_ANGLE)));
    double[] base = LookAngles.ecef(lon, lat, 0);
    double phi = Math.toRadians(lat);
    double lambda = Math.toRadians(lon);
    double[] normal = {Math.cos(phi) * Math.cos(lambda), Math.cos(phi) * Math.sin(lambda), Math.sin(phi)};
    double[] v = {base[0] - camera[0], base[1] - camera[1], base[2] - camera[2]};
    double f0 = dot(v, forward);
    double f1 = dot(normal, forward);
    double r0 = dot(v, right);
    double r1 = dot(normal, right);
    double u0 = dot(v, up);
    double u1 = dot(normal, up);
    double[] range = {lo, hi};
    // Each bound as a + b·t ≤ 0, t the height: ahead; then right and left; then up and down.
    return within(range, AHEAD - f0, -f1)
        && within(range, r0 - kH * f0, r1 - kH * f1) && within(range, -r0 - kH * f0, -r1 - kH * f1)
        && within(range, u0 - kV * f0, u1 - kV * f1) && within(range, -u0 - kV * f0, -u1 - kV * f1);
  }

  /** Narrows {@code range} to the heights where {@code a + b·t ≤ 0}; whether any is left. */
  private static boolean within(double[] range, double a, double b) {
    if (Math.abs(b) < 1e-12) {
      return a <= 0;
    }
    double t = -a / b;
    if (b > 0) {
      range[1] = Math.min(range[1], t);
    } else {
      range[0] = Math.max(range[0], t);
    }
    return range[0] <= range[1];
  }

  /** A direction {north, east, down} at {@code lon}, {@code lat} in ECEF. */
  private static double[] nedToEcef(double lon, double lat, double[] d) {
    double phi = Math.toRadians(lat);
    double lambda = Math.toRadians(lon);
    double sinLat = Math.sin(phi);
    double cosLat = Math.cos(phi);
    double sinLon = Math.sin(lambda);
    double cosLon = Math.cos(lambda);
    return new double[] {
        -sinLat * cosLon * d[0] - sinLon * d[1] - cosLat * cosLon * d[2],
        -sinLat * sinLon * d[0] + cosLon * d[1] - cosLat * sinLon * d[2],
        cosLat * d[0] - sinLat * d[2]};
  }

  private static double dot(double[] a, double[] b) {
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  }

  private static double sq(double x) {
    return x * x;
  }
}

package dev.emcc.plugins.uavsimulation.pose;

import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.model.Position;
import java.util.List;

/**
 * Where a pose's frame meets the ground (brief function 18, M10's V4; ADR-0066 point 4, owner Q8 A):
 * the four corner rays' points, the footprint, and the centre ray's, the line of sight's end.
 *
 * <ul>
 *   <li><b>The ground is flat at 0 m HAE</b> on the WGS84 ellipsoid, {@code fmv}'s ground without
 *       height data (its O5). Each ray meets the ellipsoid in closed form, through ECEF.
 *   <li><b>The rays are aimed as {@code fmv} aims them</b> (its {@code Camera}): the platform's heading,
 *       pitch and roll, then the camera's azimuth relative to the heading, its elevation (−depression)
 *       and roll, as a yaw, pitch, roll sequence in north, east, down; a corner is the forward axis
 *       plus the half fields of view's tangents along the right and the picture's up.
 *   <li><b>A ray at or above the horizon,</b> or one meeting the ground more than {@link #CUT_METRES}
 *       from the camera's ground point, is cut: its point is that far along the ray's direction on the
 *       ground, and marked {@code cut}, so the map shows it is not a ground point. A camera at or below
 *       0 m HAE sees no ground, so all its rays are cut.
 * </ul>
 *
 * @param camera the camera's position, longitude and latitude (ADR-0007)
 * @param corners the picture's top left, top right, bottom right and bottom left, in that order
 * @param centre the centre ray's point
 */
public record Footprint(Position camera, List<Ground> corners, Ground centre) {

  /** Brief function 18: a ray is cut this far from the camera's ground point, metres. */
  public static final double CUT_METRES = 20_000;

  /** A ray's point on the ground, or where it was cut. */
  public record Ground(double longitude, double latitude, boolean cut) {}

  public Footprint {
    corners = List.copyOf(corners);
  }

  /** The footprint of {@code pose}. */
  public static Footprint of(Pose pose) {
    Position at = pose.position();
    double height = at.altitude() == null ? 0 : at.altitude();
    double[][] axes = axes(pose);
    double tanH = Math.tan(Math.toRadians(pose.horizontalFov()) / 2);
    double tanV = Math.tan(Math.toRadians(pose.verticalFov()) / 2);
    Rays rays = new Rays(at.longitude(), at.latitude(), height, pose.heading());
    Ground[] corners = new Ground[4];
    // The picture's corners as (right, up) in −1 to 1: top left, top right, bottom right, bottom left.
    for (int i = 0; i < 4; i++) {
      double right = i == 0 || i == 3 ? -1 : 1;
      double up = i < 2 ? 1 : -1;
      corners[i] = rays.ground(ray(axes, right * tanH, up * tanV));
    }
    return new Footprint(Position.of(at.longitude(), at.latitude()), List.of(corners), rays.ground(ray(axes, 0, 0)));
  }

  /** The camera's forward, right and picture-up axes, each {north, east, down}, as {@code fmv}'s {@code Camera}. */
  static double[][] axes(Pose pose) {
    double[][] r = multiply(
        multiply(rz(pose.heading()), multiply(ry(pose.pitch()), rx(pose.roll()))),
        multiply(rz(pose.aim().azimuth()), multiply(ry(-pose.aim().depression()), rx(pose.cameraRoll()))));
    double[] forward = {r[0][0], r[1][0], r[2][0]};
    double[] right = {r[0][1], r[1][1], r[2][1]};
    double[] up = {-r[0][2], -r[1][2], -r[2][2]}; // the picture's up is the sensor's −z (down)
    return new double[][] {forward, right, up};
  }

  private static double[] ray(double[][] axes, double a, double b) {
    double[] d = new double[3];
    for (int k = 0; k < 3; k++) {
      d[k] = axes[0][k] + a * axes[1][k] + b * axes[2][k];
    }
    return d;
  }

  /** Rays from one camera to the ellipsoid. */
  private static final class Rays {
    private final double sinLat;
    private final double cosLat;
    private final double sinLon;
    private final double cosLon;
    private final double[] p;
    private final Position nadir;
    private final double heading;
    private final double height;

    Rays(double lon, double lat, double height, double heading) {
      double phi = Math.toRadians(lat);
      double lambda = Math.toRadians(lon);
      sinLat = Math.sin(phi);
      cosLat = Math.cos(phi);
      sinLon = Math.sin(lambda);
      cosLon = Math.cos(lambda);
      p = LookAngles.ecef(lon, lat, height);
      nadir = Position.of(lon, lat);
      this.heading = heading;
      this.height = height;
    }

    /** Where the ray {@code d}, {north, east, down}, meets the ground, or is cut. */
    Ground ground(double[] d) {
      double azimuth = Math.hypot(d[0], d[1]) < 1e-12 ? heading : Angles.azimuth(Math.toDegrees(Math.atan2(d[1], d[0])));
      double[] e = {
          -sinLat * cosLon * d[0] - sinLon * d[1] - cosLat * cosLon * d[2],
          -sinLat * sinLon * d[0] + cosLon * d[1] - cosLat * sinLon * d[2],
          cosLat * d[0] - sinLat * d[2]};
      double t = height > 0 ? hit(e) : Double.NaN;
      if (!Double.isNaN(t)) {
        double[] geo = geodetic(p[0] + t * e[0], p[1] + t * e[1], p[2] + t * e[2]);
        Position point = Position.of(geo[0], geo[1]);
        if (Geodesy.inverse(nadir, point).distanceMetres() <= CUT_METRES) {
          return new Ground(geo[0], geo[1], false);
        }
      }
      Position cut = Geodesy.direct(nadir, azimuth, CUT_METRES);
      return new Ground(cut.longitude(), cut.latitude(), true);
    }

    /** The nearest positive distance along {@code e} (ECEF) to the ellipsoid, or NaN when it is not met. */
    private double hit(double[] e) {
      double k = LookAngles.A / b();
      double px = p[0];
      double py = p[1];
      double pz = p[2] * k;
      double ex = e[0];
      double ey = e[1];
      double ez = e[2] * k;
      double qa = ex * ex + ey * ey + ez * ez;
      double qb = 2 * (px * ex + py * ey + pz * ez);
      double qc = px * px + py * py + pz * pz - LookAngles.A * LookAngles.A;
      double disc = qb * qb - 4 * qa * qc;
      if (disc < 0) {
        return Double.NaN;
      }
      double root = Math.sqrt(disc);
      double near = (-qb - root) / (2 * qa);
      return near > 0 ? near : Double.NaN;
    }
  }

  /** WGS84 semi-minor axis, metres. */
  private static double b() {
    return LookAngles.A * (1 - LookAngles.F);
  }

  /** ECEF to longitude, latitude and height (Bowring's iteration; to well below a millimetre near the ground). */
  static double[] geodetic(double x, double y, double z) {
    double lon = Math.toDegrees(Math.atan2(y, x));
    double p = Math.hypot(x, y);
    double lat = Math.atan2(z, p * (1 - LookAngles.E2));
    double h = 0;
    for (int i = 0; i < 8; i++) {
      double sin = Math.sin(lat);
      double n = LookAngles.A / Math.sqrt(1 - LookAngles.E2 * sin * sin);
      h = p / Math.cos(lat) - n;
      lat = Math.atan2(z, p * (1 - LookAngles.E2 * n / (n + h)));
    }
    return new double[] {lon, Math.toDegrees(lat), h};
  }

  private static double[][] rz(double deg) {
    double c = Math.cos(Math.toRadians(deg));
    double s = Math.sin(Math.toRadians(deg));
    return new double[][] {{c, -s, 0}, {s, c, 0}, {0, 0, 1}};
  }

  private static double[][] ry(double deg) {
    double c = Math.cos(Math.toRadians(deg));
    double s = Math.sin(Math.toRadians(deg));
    return new double[][] {{c, 0, s}, {0, 1, 0}, {-s, 0, c}};
  }

  private static double[][] rx(double deg) {
    double c = Math.cos(Math.toRadians(deg));
    double s = Math.sin(Math.toRadians(deg));
    return new double[][] {{1, 0, 0}, {0, c, -s}, {0, s, c}};
  }

  private static double[][] multiply(double[][] a, double[][] b) {
    double[][] m = new double[3][3];
    for (int i = 0; i < 3; i++) {
      for (int j = 0; j < 3; j++) {
        m[i][j] = a[i][0] * b[0][j] + a[i][1] * b[1][j] + a[i][2] * b[2][j];
      }
    }
    return m;
  }
}

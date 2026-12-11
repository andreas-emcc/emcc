package dev.emcc.plugins.mavlink.codec;

/**
 * MAVLink's latitude and longitude, degrees × 10⁷ in {@code int32} fields with latitude first, and
 * emcc's WGS84 {@code [longitude, latitude]} (ADR-0007). Positions turn here and only here.
 */
public final class Degrees {

  private Degrees() {}

  /** Degrees as MAVLink's degrees × 10⁷. */
  public static long toE7(double degrees) {
    return Math.round(degrees * 1e7);
  }

  /** MAVLink's degrees × 10⁷ as degrees. */
  public static double fromE7(long e7) {
    return e7 / 1e7;
  }

  /** emcc's {@code [longitude, latitude]} from MAVLink's latitude and longitude fields, in that order. */
  public static double[] lonLat(long latE7, long lonE7) {
    return new double[] {fromE7(lonE7), fromE7(latE7)};
  }
}

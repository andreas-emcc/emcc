package dev.emcc.sdk.geo;

/**
 * SWEREF 99 TM (EPSG:3006): transverse Mercator on GRS80, central meridian 15° E, scale 0.9996,
 * false easting 500 000 m, false northing 0, by the Gauss–Krüger series to the fourth order in n
 * (Lantmäteriet's formulas, "Gauss Conformal Projection (Transverse Mercator): Krüger's Formulas"),
 * well under a millimetre within Sweden. SWEREF 99 is taken as WGS84 (CR-0056 part 3).
 */
final class SwerefTm {

  private static final double A = 6_378_137.0;
  private static final double F = 1 / 298.257222101;
  private static final double LON0 = Math.toRadians(15.0);
  private static final double K0 = 0.9996;
  private static final double FE = 500_000.0;
  private static final double FN = 0.0;

  private static final double E2 = F * (2 - F);
  private static final double N = F / (2 - F);
  private static final double A_HAT = A / (1 + N) * (1 + N * N / 4 + Math.pow(N, 4) / 64);

  // geodetic latitude to conformal latitude
  private static final double CA = E2;
  private static final double CB = (5 * E2 * E2 - Math.pow(E2, 3)) / 6;
  private static final double CC = (104 * Math.pow(E2, 3) - 45 * Math.pow(E2, 4)) / 120;
  private static final double CD = 1237 * Math.pow(E2, 4) / 1260;
  private static final double[] BETA = {
    N / 2 - 2 * N * N / 3 + 5 * Math.pow(N, 3) / 16 + 41 * Math.pow(N, 4) / 180,
    13 * N * N / 48 - 3 * Math.pow(N, 3) / 5 + 557 * Math.pow(N, 4) / 1440,
    61 * Math.pow(N, 3) / 240 - 103 * Math.pow(N, 4) / 140,
    49561 * Math.pow(N, 4) / 161280,
  };
  // conformal latitude back to geodetic latitude
  private static final double IA = E2 + E2 * E2 + Math.pow(E2, 3) + Math.pow(E2, 4);
  private static final double IB = -(7 * E2 * E2 + 17 * Math.pow(E2, 3) + 30 * Math.pow(E2, 4)) / 6;
  private static final double IC = (224 * Math.pow(E2, 3) + 889 * Math.pow(E2, 4)) / 120;
  private static final double ID = -4279 * Math.pow(E2, 4) / 1260;
  private static final double[] DELTA = {
    N / 2 - 2 * N * N / 3 + 37 * Math.pow(N, 3) / 96 - Math.pow(N, 4) / 360,
    N * N / 48 + Math.pow(N, 3) / 15 - 437 * Math.pow(N, 4) / 1440,
    17 * Math.pow(N, 3) / 480 - 37 * Math.pow(N, 4) / 840,
    4397 * Math.pow(N, 4) / 161280,
  };

  private SwerefTm() {}

  /** Longitude and latitude in degrees to {easting, northing} in metres. */
  static double[] forward(double longitude, double latitude) {
    double phi = Math.toRadians(latitude);
    double s = Math.sin(phi);
    double s2 = s * s;
    double conformal = phi - s * Math.cos(phi) * (CA + CB * s2 + CC * s2 * s2 + CD * s2 * s2 * s2);
    double dLambda = Math.toRadians(longitude) - LON0;
    double xiP = Math.atan2(Math.tan(conformal), Math.cos(dLambda));
    double etaP = atanh(Math.cos(conformal) * Math.sin(dLambda));
    double x = xiP;
    double y = etaP;
    for (int i = 0; i < 4; i++) {
      int k = 2 * (i + 1);
      x += BETA[i] * Math.sin(k * xiP) * Math.cosh(k * etaP);
      y += BETA[i] * Math.cos(k * xiP) * Math.sinh(k * etaP);
    }
    return new double[] {K0 * A_HAT * y + FE, K0 * A_HAT * x + FN};
  }

  /** Easting and northing in metres to {longitude, latitude} in degrees. */
  static double[] inverse(double easting, double northing) {
    double xi = (northing - FN) / (K0 * A_HAT);
    double eta = (easting - FE) / (K0 * A_HAT);
    double xiP = xi;
    double etaP = eta;
    for (int i = 0; i < 4; i++) {
      int k = 2 * (i + 1);
      xiP -= DELTA[i] * Math.sin(k * xi) * Math.cosh(k * eta);
      etaP -= DELTA[i] * Math.cos(k * xi) * Math.sinh(k * eta);
    }
    double conformal = Math.asin(Math.sin(xiP) / Math.cosh(etaP));
    double dLambda = Math.atan2(Math.sinh(etaP), Math.cos(xiP));
    double s = Math.sin(conformal);
    double s2 = s * s;
    double phi = conformal + s * Math.cos(conformal) * (IA + IB * s2 + IC * s2 * s2 + ID * s2 * s2 * s2);
    return new double[] {Math.toDegrees(LON0 + dLambda), Math.toDegrees(phi)};
  }

  private static double atanh(double v) {
    return 0.5 * Math.log((1 + v) / (1 - v));
  }
}

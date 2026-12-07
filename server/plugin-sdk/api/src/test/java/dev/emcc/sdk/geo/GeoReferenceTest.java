package dev.emcc.sdk.geo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.model.Position;
import org.junit.jupiter.api.Test;

/**
 * SDK 1.10.0 (CR-0056 part 3 points 4 and 7): the georeference converts both ways, in both CRSs, at
 * points where latitude ≠ longitude (ADR-0007).
 *
 * <p>The EPSG:3006 reference values are from an independent implementation: proj4js 2.22.0 (the web
 * client's own dependency, its extended transverse Mercator), with {@code +proj=utm +zone=33
 * +ellps=GRS80 +towgs84=0,0,0,0,0,0,0 +units=m}, which is SWEREF 99 TM. Run 2026-11-23.
 */
class GeoReferenceTest {

  private static final double MM = 0.001;
  private static final double DEG_MM = 1e-8; // about a millimetre

  /** {longitude, latitude, easting, northing}, by proj4js. */
  private static final double[][] SWEREF = {
    {17.3069, 62.3908, 619260.2498, 6919844.8038}, // Sundsvall
    {20.2253, 67.8558, 719583.1230, 7536069.9699}, // Kiruna
    {13.0038, 55.605, 374243.7585, 6163926.5534}, // Malmö
    {24.1365, 65.8355, 916164.3166, 7331934.2064}, // Haparanda, far from the central meridian
  };

  @Test
  void swerefTmMatchesProj4BothWays() {
    for (double[] p : SWEREF) {
      double[] en = SwerefTm.forward(p[0], p[1]);
      assertThat(en[0]).as("easting at %s", p[0]).isCloseTo(p[2], within(MM));
      assertThat(en[1]).as("northing at %s", p[1]).isCloseTo(p[3], within(MM));
      double[] lonLat = SwerefTm.inverse(p[2], p[3]);
      assertThat(lonLat[0]).isCloseTo(p[0], within(DEG_MM));
      assertThat(lonLat[1]).isCloseTo(p[1], within(DEG_MM));
    }
    double[] inv = SwerefTm.inverse(615000, 6923000); // proj4js: 17.2266688581, 62.4204394881
    assertThat(inv[0]).isCloseTo(17.2266688581, within(DEG_MM));
    assertThat(inv[1]).isCloseTo(62.4204394881, within(DEG_MM));
    double[] meridian = SwerefTm.inverse(500000, 7000000); // proj4js: 15.0, 63.1293397129
    assertThat(meridian[0]).isCloseTo(15.0, within(DEG_MM));
    assertThat(meridian[1]).isCloseTo(63.1293397129, within(DEG_MM));
  }

  @Test
  void aGridIn3006ConvertsPixelsToLongitudeAndLatitudeAndBack() {
    var ref = new GeoReference(GeoReference.Crs.EPSG_3006, 40, 30, 615000, 6923000, 10, 10, null);
    Position corner = ref.toWgs84(0, 0);
    assertThat(corner.longitude()).as("longitude first").isCloseTo(17.2266688581, within(DEG_MM));
    assertThat(corner.latitude()).isCloseTo(62.4204394881, within(DEG_MM));
    Position centre = ref.toWgs84(10.5, 20.5);
    var back = ref.toPixel(centre);
    assertThat(back.column()).isCloseTo(10.5, within(1e-6));
    assertThat(back.row()).isCloseTo(20.5, within(1e-6));
    // Sundsvall's point lies at E 619260.2498 N 6919844.8038: column 426.02, row 315.52
    var sundsvall = ref.toPixel(Position.of(17.3069, 62.3908));
    assertThat(sundsvall.column()).isCloseTo((619260.2498 - 615000) / 10, within(1e-4));
    assertThat(sundsvall.row()).isCloseTo((6923000 - 6919844.8038) / 10, within(1e-4));
  }

  @Test
  void aGridIn4326IsLongitudeAndLatitudeDirectly() {
    var ref = new GeoReference(GeoReference.Crs.EPSG_4326, 64, 48, 17.0, 62.5, 0.001, 0.0005, null);
    Position p = ref.toWgs84(10, 20);
    assertThat(p.longitude()).isCloseTo(17.010, within(1e-12));
    assertThat(p.latitude()).isCloseTo(62.490, within(1e-12));
    var px = ref.toPixel(Position.of(17.0325, 62.48));
    assertThat(px.column()).isCloseTo(32.5, within(1e-9));
    assertThat(px.row()).isCloseTo(40.0, within(1e-9));
  }

  @Test
  void windowCoversABoxClampedToTheImageOrIsNull() {
    var ref = new GeoReference(GeoReference.Crs.EPSG_4326, 64, 48, 17.0, 62.5, 0.001, 0.0005, null);
    // columns 10.5 to 20.5, rows 9.6 to 20.4: the pixels 10 to 20 and 9 to 20
    assertThat(ref.window(17.0105, 62.4898, 17.0205, 62.4952, 1)).isEqualTo(new GeoTiffRegion(10, 9, 11, 12, 1));
    assertThat(ref.window(16.9, 62.0, 18.0, 63.0, 4)).as("clamped").isEqualTo(new GeoTiffRegion(0, 0, 64, 48, 4));
    assertThat(ref.window(18.0, 62.0, 18.5, 63.0, 1)).as("east of the image").isNull();
    assertThatThrownBy(() -> ref.window(179.0, 62.0, -179.0, 63.0, 1)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("antimeridian");
    assertThatThrownBy(() -> ref.window(17.0, 63.0, 17.1, 62.0, 1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ref.window(17.0, 62.0, 17.1, 62.4, 0)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ref.window(-181, 62.0, 17.1, 62.4, 1)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void windowIn3006TakesTheBoxsCurvedEdgesIn() {
    var ref = new GeoReference(GeoReference.Crs.EPSG_3006, 1000, 1000, 600000, 6940000, 50, 50, null);
    GeoTiffRegion r = ref.window(17.2, 62.3, 17.5, 62.4, 2);
    assertThat(r).isNotNull();
    // every corner and edge midpoint lies inside the region
    for (double[] p : new double[][] {{17.2, 62.3}, {17.5, 62.4}, {17.2, 62.4}, {17.5, 62.3}, {17.35, 62.4}, {17.35, 62.3}}) {
      var px = ref.toPixel(Position.of(p[0], p[1]));
      assertThat(px.column()).isBetween((double) r.x(), (double) r.x() + r.width());
      assertThat(px.row()).isBetween((double) r.y(), (double) r.y() + r.height());
    }
    assertThat(r.step()).isEqualTo(2);
  }

  @Test
  void aRegionsGeoreferenceKeepsEachSampledPixelsCentre() {
    var ref = new GeoReference(GeoReference.Crs.EPSG_4326, 64, 48, 17.0, 62.5, 0.001, 0.0005, 5714);
    var region = new GeoTiffRegion(8, 4, 33, 20, 4);
    GeoReference sub = ref.ofRegion(region);
    assertThat(sub.width()).isEqualTo(9);
    assertThat(sub.height()).isEqualTo(5);
    assertThat(sub.pixelWidth()).isCloseTo(0.004, within(1e-15));
    assertThat(sub.verticalCrs()).isEqualTo(5714);
    for (int j = 0; j < sub.width(); j++) {
      Position a = sub.toWgs84(j + 0.5, 2.5);
      Position b = ref.toWgs84(region.x() + j * 4 + 0.5, region.y() + 2 * 4 + 0.5);
      assertThat(a.longitude()).isCloseTo(b.longitude(), within(1e-12));
      assertThat(a.latitude()).isCloseTo(b.latitude(), within(1e-12));
    }
    GeoReference same = ref.ofRegion(new GeoTiffRegion(8, 4, 10, 10, 1));
    assertThat(same.originX()).as("step 1: the window's top-left corner").isCloseTo(17.008, within(1e-12));
    assertThat(same.originY()).isCloseTo(62.498, within(1e-12));
  }

  @Test
  void refusesAGridWithoutAPositivePixelSize() {
    assertThatThrownBy(() -> new GeoReference(GeoReference.Crs.EPSG_4326, 1, 1, 0, 0, 0, 1, null)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new GeoReference(GeoReference.Crs.EPSG_4326, 1, 1, 0, 0, 1, -1, null)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new GeoReference(GeoReference.Crs.EPSG_4326, 0, 1, 0, 0, 1, 1, null)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new GeoReference(GeoReference.Crs.EPSG_4326, 1, 1, Double.NaN, 0, 1, 1, null)).isInstanceOf(IllegalArgumentException.class);
    assertThat(GeoReference.Crs.EPSG_3006.code()).isEqualTo(3006);
  }
}

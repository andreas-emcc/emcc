package dev.emcc.plugins.fmv.out.geo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

/**
 * EPSG:3857, {@code fmv}'s own conversion (M11, the brief's function 47), with a point whose latitude is
 * not its longitude (CLAUDE.md section 4; criterion 69).
 */
class WebMercatorTest {

  @Test
  void criterion69TheConversionAndBackWithLatitudeNotLongitudeSoSwappedAxesFail() {
    double[] xy = new double[2];
    WebMercator.forward(17.3, 62.4, xy);
    assertThat(xy[0]).isCloseTo(1_925_827.191, within(0.001));
    assertThat(xy[1]).isCloseTo(8_954_618.386, within(0.001));
    double[] back = new double[2];
    WebMercator.inverse(xy[0], xy[1], back);
    assertThat(back[0]).isCloseTo(17.3, within(1e-9));
    assertThat(back[1]).isCloseTo(62.4, within(1e-9));

    double[] swapped = new double[2];
    WebMercator.forward(62.4, 17.3, swapped);
    assertThat(swapped[0]).isCloseTo(6_946_336.226, within(0.001));
    assertThat(swapped[1]).isCloseTo(1_955_774.944, within(0.001));
    assertThat(swapped[0]).isNotCloseTo(xy[0], within(1_000.0));
  }

  @Test
  void criterion70TheLevelIsTheOneWhoseGroundPixelIsNearestByRatio() {
    assertThat(WebMercator.level(1, 62.4)).isEqualTo(16);
    assertThat(WebMercator.pixelMetres(16) * Math.cos(Math.toRadians(62.4))).isCloseTo(1.11, within(0.01));
    assertThat(WebMercator.level(1, 0)).isEqualTo(17);
    assertThat(WebMercator.pixelMetres(17)).isCloseTo(1.19, within(0.01));
    assertThat(WebMercator.level(10, 62.4)).isEqualTo(13);
    assertThat(WebMercator.level(0.25, 62.4)).isEqualTo(18);
    assertThat(WebMercator.level(1e-6, 0)).isEqualTo(WebMercator.MAX_LEVEL);
    assertThat(WebMercator.level(1e9, 0)).isEqualTo(WebMercator.MIN_LEVEL);
  }

  @Test
  void theEdgeIs85Point05Degrees() {
    double[] xy = new double[2];
    WebMercator.forward(0, WebMercator.MAX_LATITUDE, xy);
    assertThat(xy[1]).isCloseTo(Math.PI * WebMercator.R, within(1.0));
    assertThat(WebMercator.inside(85.05)).isTrue();
    assertThat(WebMercator.inside(-85.05)).isTrue();
    assertThat(WebMercator.inside(86)).isFalse();
    assertThat(WebMercator.inside(-86)).isFalse();
  }
}

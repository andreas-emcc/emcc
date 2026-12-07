package dev.emcc.plugins.fmv.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.fmv.out.wms.WmsView;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.testkit.TestJson;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * Where a moving view will be when a WMS tile asked for now comes (owner, 2026-11-26: fetch ahead
 * of the camera): its speed times the server's time for a tile, 1 to 10 s, never farther than the
 * round. At 62.4° N, where latitude ≠ longitude.
 */
class AheadTest {

  private static final double[] AT = {17.3, 62.4};

  private static OutputWorker.Out out(double east, double north) {
    OutputWorker.Out out = new OutputWorker.Out(OutLink.from((JsonObject) TestJson.parse(
        "{\"id\":\"0193a1f2-7c4e-7d10-9a3b-000000000001\",\"name\":\"UAV North\",\"direction\":\"out\",\"mode\":\"udp\",\"port\":15000}")));
    out.viewEast = east;
    out.viewNorth = north;
    return out;
  }

  /** Metres east and north of {@link #AT}. */
  private static double[] metres(double[] p) {
    return new double[] {Math.toRadians(p[0] - AT[0]) * Math.cos(Math.toRadians(AT[1])) * 6_371_009, Math.toRadians(p[1] - AT[1]) * 6_371_009};
  }

  @Test
  void theLeadIsTheServersTimeForATileFromOneToTenSeconds() {
    assertThat(metres(OutputWorker.ahead(out(110, 0), AT, Duration.ofSeconds(3)))[0]).isCloseTo(330, within(0.5)); // T5's camera, GeoServer's 3 s
    assertThat(metres(OutputWorker.ahead(out(110, 0), AT, Duration.ofMillis(200)))[0]).as("at least 1 s").isCloseTo(110, within(0.5));
    assertThat(metres(OutputWorker.ahead(out(110, 0), AT, Duration.ofSeconds(20)))[0]).as("at most 10 s").isCloseTo(1100, within(0.5));
    double[] north = metres(OutputWorker.ahead(out(0, -50), AT, Duration.ofSeconds(4)));
    assertThat(north[1]).as("south, the latitude only").isCloseTo(-200, within(0.5));
    assertThat(north[0]).isCloseTo(0, within(1e-6));
    assertThat(OutputWorker.ahead(out(0, 0), AT, Duration.ofSeconds(3))).as("a still view looks at itself").containsExactly(AT);
  }

  @Test
  void aJumpOfTheLineOfSightGivesNoPointOutsideTheRound() {
    double[] far = metres(OutputWorker.ahead(out(3000, 4000), AT, Duration.ofSeconds(3))); // 15 km in 3 s: a sweep, or the fallback point
    assertThat(Math.hypot(far[0], far[1])).isCloseTo(WmsView.RADIUS_METRES, within(0.5));
    assertThat(far[1] / far[0]).as("the same direction").isCloseTo(4.0 / 3, within(1e-6));
  }
}

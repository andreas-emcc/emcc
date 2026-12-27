package dev.emcc.plugins.fmv.out.terrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.ServiceFailure;
import dev.emcc.sdk.service.ServiceResult;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The worker's side of the ground (brief section 14, function 51; criteria 79, 81, 83, 84 and 88 in
 * pure state): the tiles planned, their order, the asks at a time, the failures' rules and the tiles
 * held. Every point has latitude ≠ longitude (ADR-0007).
 */
class GroundPlanTest {

  static final double LON = 17.3;
  static final double LAT = 62.4;
  static final Instant T0 = Instant.parse("2026-12-19T10:00:00Z");

  /** A point {@code east} and {@code north} metres from (LON, LAT). */
  static double[] at(double east, double north) {
    return new double[] {LON + east / (GroundGrid.METRES_PER_DEGREE * Math.cos(Math.toRadians(LAT))), LAT + north / GroundGrid.METRES_PER_DEGREE};
  }

  /** The camera at (LON, LAT), looking at a point 1 732 m north-east (1 000 m up, 30° down), standing still. */
  static GroundPlan aimed() {
    GroundPlan p = new GroundPlan();
    double[] view = at(1225, 1225);
    assertThat(p.aim(view[0], view[1], view[0], view[1], LON, LAT)).isTrue();
    return p;
  }

  static ServiceResult answer(boolean incomplete, int bytes) {
    JsonObject json = JsonObject.builder().put("columns", JsonNumber.of(128)).put("rows", JsonNumber.of(128)).put("spacingMetres", JsonNumber.of(10.0))
        .put("incomplete", JsonBoolean.of(incomplete)).put("partlyWithoutData", JsonBoolean.of(false)).build();
    return new ServiceResult.Answered(new ServiceData(json, Bytes.of(new byte[bytes])));
  }

  static ServiceResult complete() {
    return answer(false, GroundTile.BYTES);
  }

  static ServiceResult failed(ServiceFailure reason, String detail) {
    return new ServiceResult.Failed(reason, detail);
  }

  /** The first of the first four asks; the other three answered complete. */
  static GroundPlan.Ask firstOfFour(GroundPlan p) {
    List<GroundPlan.Ask> asks = p.next(T0, true);
    assertThat(asks).hasSize(4);
    asks.subList(1, 4).forEach(x -> assertThat(p.onResult(x.id(), complete(), T0)).isNotNull());
    return asks.getFirst();
  }

  /** Answers every ask, again and again, until none is left: the tiles taken, in order. */
  static List<TileKey> answerAll(GroundPlan p, Instant now) {
    List<TileKey> taken = new ArrayList<>();
    for (List<GroundPlan.Ask> asks = p.next(now, true); !asks.isEmpty(); asks = p.next(now, true)) {
      for (GroundPlan.Ask a : asks) {
        GroundPlan.Taken t = p.onResult(a.id(), complete(), now);
        if (t != null) {
          taken.add(t.key());
        }
      }
    }
    return taken;
  }

  // ------------------------------------------------------------------- the grids (G7, GQ1 B)

  @Test
  void theFineGridsTilesAre128PostsOf10MetresTheirCornersOnTheGridFromMinus180AndMinus90() {
    TileKey k = TileKey.containing(GroundGrid.FINE, LON, LAT);
    double step = 10 / 111_320.0;
    assertThat(k.east() - k.west()).isCloseTo(127 * step, within(1e-12));
    assertThat(k.north() - k.south()).isCloseTo(127 * step, within(1e-12));
    assertThat((k.west() + 180) / step).isCloseTo(Math.rint((k.west() + 180) / step), within(1e-6));
    assertThat((k.south() + 90) / step).isCloseTo(Math.rint((k.south() + 90) / step), within(1e-6));
    assertThat(k.west()).isLessThanOrEqualTo(LON).isGreaterThan(LON - 127 * step);
    assertThat(k.south()).isLessThanOrEqualTo(LAT).isGreaterThan(LAT - 127 * step); // lat ≠ lon: not swapped
    TileKey east = new TileKey(GroundGrid.FINE, k.column() + 1, k.row());
    assertThat(east.west()).as("neighbours share their edge posts").isCloseTo(k.east(), within(1e-12));
    TileKey coarse = TileKey.containing(GroundGrid.COARSE, LON, LAT);
    assertThat((coarse.north() - coarse.south()) * GroundGrid.METRES_PER_DEGREE).isCloseTo(10_160, within(1e-6));
  }

  @Test
  void theRequestIsTheTilesBoxAnd128By128Posts() {
    TileKey k = TileKey.containing(GroundGrid.FINE, LON, LAT);
    JsonObject r = GroundPlan.request(k);
    assertThat(r.getNumber("west").doubleValue()).isEqualTo(k.west());
    assertThat(r.getNumber("south").doubleValue()).isEqualTo(k.south());
    assertThat(r.getNumber("east").doubleValue()).isEqualTo(k.east());
    assertThat(r.getNumber("north").doubleValue()).isEqualTo(k.north());
    assertThat(r.getNumber("columns").longValueExact()).isEqualTo(128);
    assertThat(r.getNumber("rows").longValueExact()).isEqualTo(128);
  }

  // ------------------------------------------------------------------- which tiles, in what order (criteria 79, 88)

  @Test
  void criterion79TheFineTilesLieWithin2KmOfWhereTheCameraLooksTheOneThereFirstNeverMoreThan4Outstanding() {
    GroundPlan p = aimed();
    double[] view = at(1225, 1225);
    assertThat(p.finePlan()).isNotEmpty().allSatisfy(k -> {
      assertThat(k.grid()).isEqualTo(GroundGrid.FINE);
      assertThat(GroundPlan.boxMetres(k, view[0], view[1])).isLessThanOrEqualTo(2_000);
    });
    assertThat(p.finePlan().getFirst()).isEqualTo(TileKey.containing(GroundGrid.FINE, view[0], view[1]));
    // every tile of the grid within 2 km is there
    Set<TileKey> all = new HashSet<>();
    for (int r = -10; r <= 10; r++) {
      for (int c = -10; c <= 10; c++) {
        TileKey k = new TileKey(GroundGrid.FINE, p.finePlan().getFirst().column() + c, p.finePlan().getFirst().row() + r);
        if (GroundPlan.boxMetres(k, view[0], view[1]) <= 2_000) {
          all.add(k);
        }
      }
    }
    assertThat(p.finePlan()).containsExactlyInAnyOrderElementsOf(all);
    List<GroundPlan.Ask> asks = p.next(T0, true);
    assertThat(asks).hasSize(GroundPlan.MAX_OUTSTANDING);
    assertThat(asks).extracting(GroundPlan.Ask::key).containsExactlyElementsOf(p.finePlan().subList(0, 4));
    assertThat(p.next(T0, true)).as("4 outstanding").isEmpty();
    assertThat(p.next(T0.plusSeconds(10), true)).as("still 4 outstanding").isEmpty();
  }

  @Test
  void aMovingViewAsksTheTilesNearestThePointAheadFirst() {
    GroundPlan p = new GroundPlan();
    double[] view = at(1225, 1225);
    double[] ahead = at(1225 + 1500, 1225); // the view moves east
    p.aim(view[0], view[1], ahead[0], ahead[1], LON, LAT);
    TileKey first = p.finePlan().getFirst();
    assertThat(GroundPlan.boxMetres(first, ahead[0], ahead[1])).isZero();
    assertThat(first.west()).isGreaterThan(view[0]);
  }

  @Test
  void criterion88TheCoarseRingCovers10KmRoundTheCameraAskedAfterTheFineTiles() {
    GroundPlan p = aimed();
    assertThat(p.coarsePlan()).allSatisfy(k -> {
      assertThat(k.grid()).isEqualTo(GroundGrid.COARSE);
      assertThat((k.east() - k.west()) / 127 * GroundGrid.METRES_PER_DEGREE).isCloseTo(80, within(1e-6));
      assertThat(GroundPlan.boxMetres(k, LON, LAT)).isLessThanOrEqualTo(10_000);
    });
    // 10 km round: every point within it lies in a tile of the ring (the owner, 2026-12-19: 10 to 16 at 62.4° N, not 9; AWB)
    for (int bearing = 0; bearing < 360; bearing += 10) {
      for (double r : new double[] {0, 5_000, 9_990}) {
        double[] q = at(r * Math.sin(Math.toRadians(bearing)), r * Math.cos(Math.toRadians(bearing)));
        assertThat(p.coarsePlan()).as("%d° %s m", bearing, r).contains(TileKey.containing(GroundGrid.COARSE, q[0], q[1]));
      }
    }
    assertThat(p.coarsePlan()).as("every tile meeting the 10 km circle, and no other (AWB)")
        .containsExactlyInAnyOrderElementsOf(Grounds.meetingTheCircle(GroundGrid.COARSE, LON, LAT, 10_000));
    assertThat(p.coarsePlan().getFirst()).as("nearest the camera first").isEqualTo(TileKey.containing(GroundGrid.COARSE, LON, LAT));
    List<TileKey> taken = answerAll(p, T0);
    assertThat(taken).hasSize(p.finePlan().size() + p.coarsePlan().size());
    assertThat(taken.subList(0, p.finePlan().size())).as("the fine tiles first").allSatisfy(k -> assertThat(k.grid()).isEqualTo(GroundGrid.FINE));
  }

  @Test
  // two rows of tiles near the tile's north or south edge (a tile is 10 160 m tall), three in between;
  // five or six tiles a row at 62.4 N (a tile is about 4 700 m wide there): 10 to 16 tiles
  void criterion88TheRingIs10To16TilesNear62NorthDependingOnWhereTheCameraSitsInItsTile() {
    TileKey own = TileKey.containing(GroundGrid.COARSE, LON, LAT);
    Set<Integer> sizes = new HashSet<>();
    for (int i = 0; i <= 10; i++) {
      for (int j = 0; j <= 10; j++) {
        double lon = own.west() + (own.east() - own.west()) * (0.001 + 0.998 * i / 10);
        double lat = own.south() + (own.north() - own.south()) * (0.001 + 0.998 * j / 10);
        List<TileKey> ring = GroundPlan.tiles(GroundGrid.COARSE, lon, lat, GroundPlan.COARSE_RADIUS_METRES, lon, lat);
        assertThat(ring).as("%.5f E %.5f N", lon, lat).doesNotHaveDuplicates()
            .containsExactlyInAnyOrderElementsOf(Grounds.meetingTheCircle(GroundGrid.COARSE, lon, lat, 10_000));
        sizes.add(ring.size());
      }
    }
    assertThat(sizes).as("the ring's sizes over the tile").allSatisfy(n -> assertThat(n).isBetween(10, 16)).contains(10, 16);
  }

  @Test
  void criterion88TheFineTilesArePlannedAgainAfter500MetresTheRingAfter5Km() {
    GroundPlan p = aimed();
    List<TileKey> ring = p.coarsePlan();
    List<TileKey> fine = p.finePlan();
    double[] view = at(1225 + 450, 1225);
    assertThat(p.aim(view[0], view[1], view[0], view[1], LON, LAT)).as("450 m: no plan").isFalse();
    view = at(1225 + 550, 1225);
    assertThat(p.aim(view[0], view[1], view[0], view[1], LON, LAT)).isTrue();
    assertThat(p.finePlan()).isNotEqualTo(fine);
    assertThat(p.coarsePlan()).as("the camera has not moved").isEqualTo(ring);
    double[] camera = at(5_100, 0);
    view = at(5_100 + 1225, 1225);
    assertThat(p.aim(view[0], view[1], view[0], view[1], camera[0], camera[1])).isTrue();
    assertThat(p.coarsePlan()).isNotEqualTo(ring).contains(TileKey.containing(GroundGrid.COARSE, at(14_000, 0)[0], LAT));
  }

  // ------------------------------------------------------------------- answers and failures (criteria 81, 83)

  @Test
  void criterion81AnIncompleteAnswerIsHeldAndAskedAgainAfter1SecondUntilComplete() {
    GroundPlan p = aimed();
    GroundPlan.Ask a = firstOfFour(p);
    GroundPlan.Taken t = p.onResult(a.id(), answer(true, GroundTile.BYTES), T0);
    assertThat(t).isNotNull();
    assertThat(t.key()).isEqualTo(a.key());
    assertThat(p.held()).isEqualTo(4);
    assertThat(p.incomplete()).isEqualTo(1);
    List<GroundPlan.Ask> before = p.next(T0.plusMillis(900), true);
    assertThat(before).extracting(GroundPlan.Ask::key).doesNotContain(a.key());
    before.forEach(x -> p.onResult(x.id(), complete(), T0.plusMillis(900)));
    List<GroundPlan.Ask> again = p.next(T0.plusMillis(1000), true);
    assertThat(again.getFirst().key()).as("the fine plan's first, asked again").isEqualTo(a.key());
    assertThat(p.onResult(again.getFirst().id(), complete(), T0.plusSeconds(1))).isNotNull();
    again.subList(1, again.size()).forEach(x -> p.onResult(x.id(), complete(), T0.plusSeconds(1)));
    answerAll(p, T0.plusSeconds(3));
    assertThat(p.next(T0.plusSeconds(60), true)).as("all complete: nothing asked again").isEmpty();
  }

  @Test
  void criterion83TimeoutAndBusyAreAskedAgainAfter1Second() {
    for (ServiceFailure reason : new ServiceFailure[] {ServiceFailure.TIMEOUT, ServiceFailure.BUSY}) {
      GroundPlan p = aimed();
      GroundPlan.Ask a = firstOfFour(p);
      assertThat(p.onResult(a.id(), failed(reason, "x"), T0)).isNull();
      List<GroundPlan.Ask> before = p.next(T0.plusMillis(999), true);
      assertThat(before).as("%s", reason).extracting(GroundPlan.Ask::key).doesNotContain(a.key());
      before.forEach(x -> p.onResult(x.id(), complete(), T0.plusMillis(999)));
      assertThat(p.next(T0.plusSeconds(1), true).getFirst().key()).as("%s", reason).isEqualTo(a.key());
      assertThat(p.failures()).containsEntry(reason, 1L);
    }
  }

  @Test
  void criterion83RefusedIsNotAskedAgainUntilTheNextPlanAndItsReasonIsKept() {
    GroundPlan p = aimed();
    GroundPlan.Ask a = p.next(T0, true).getFirst();
    String reason = "x".repeat(200);
    p.onResult(a.id(), failed(ServiceFailure.REFUSED, reason), T0);
    assertThat(p.refusal()).hasSize(GroundPlan.MAX_REASON);
    List<TileKey> later = answerAll(p, T0.plusSeconds(60));
    assertThat(later).doesNotContain(a.key());
    double[] view = at(1225 + 600, 1225);
    p.aim(view[0], view[1], view[0], view[1], LON, LAT);
    assertThat(p.refusal()).isNull();
    assertThat(p.finePlan()).contains(a.key()); // still in the round 600 m on
    assertThat(answerAll(p, T0.plusSeconds(61))).contains(a.key());
  }

  @Test
  void criterion83AFaultOfABuildIsNotAskedAgainUntilUnblockedAndABadAnswerIsOne() {
    GroundPlan p = aimed();
    List<GroundPlan.Ask> asks = p.next(T0, true);
    p.onResult(asks.get(0).id(), failed(ServiceFailure.INVALID_ANSWER, "/incomplete: missing"), T0);
    assertThat(p.fault()).isEqualTo("INVALID_ANSWER: /incomplete: missing");
    assertThat(p.onResult(asks.get(1).id(), answer(false, 1000), T0)).as("too few bytes: not drawn").isNull();
    assertThat(p.badAnswers()).isEqualTo(1);
    assertThat(p.fault()).startsWith("bad answer");
    p.onResult(asks.get(2).id(), complete(), T0);
    p.onResult(asks.get(3).id(), complete(), T0);
    List<TileKey> later = answerAll(p, T0.plusSeconds(60));
    assertThat(later).doesNotContain(asks.get(0).key(), asks.get(1).key());
    double[] view = at(1225 + 600, 1225);
    p.aim(view[0], view[1], view[0], view[1], LON, LAT);
    assertThat(answerAll(p, T0.plusSeconds(61))).as("a new plan does not lift a fault").doesNotContain(asks.get(0).key());
    p.unblock();
    assertThat(p.fault()).isNull();
    assertThat(answerAll(p, T0.plusSeconds(62))).contains(asks.get(0).key());
  }

  @Test
  void criterion82StoppedAndNoProviderAreAskedAgainOnlyWhileTheServiceIsUp() {
    GroundPlan p = aimed();
    GroundPlan.Ask a = p.next(T0, true).getFirst();
    p.onResult(a.id(), failed(ServiceFailure.STOPPED, "stopped"), T0);
    assertThat(p.next(T0.plusSeconds(5), false)).as("down: nothing asked").isEmpty();
    assertThat(p.next(T0.plusSeconds(5), true)).extracting(GroundPlan.Ask::key).contains(a.key());
  }

  @Test
  void anAnswerOfATileNoLongerWantedOrFromBeforeAResetIsDropped() {
    GroundPlan p = aimed();
    GroundPlan.Ask a = p.next(T0, true).getFirst();
    p.reset();
    assertThat(p.outstanding()).as("still counted until its result").isEqualTo(4);
    assertThat(p.onResult(a.id(), complete(), T0)).isNull();
    assertThat(p.held()).isZero();
    assertThat(p.onResult(a.id(), complete(), T0)).as("a second result of one ask").isNull();
  }

  @Test
  void aRefusalOrFaultOfATileNoLongerPlannedIsCountedOnly() {
    GroundPlan p = aimed();
    List<GroundPlan.Ask> asks = p.next(T0, true);
    p.reset();
    p.onResult(asks.get(0).id(), failed(ServiceFailure.REFUSED, "no"), T0);
    p.onResult(asks.get(1).id(), failed(ServiceFailure.INVALID_ANSWER, "bad"), T0);
    assertThat(p.refusal()).isNull();
    assertThat(p.fault()).isNull();
    assertThat(p.failures()).containsEntry(ServiceFailure.REFUSED, 1L).containsEntry(ServiceFailure.INVALID_ANSWER, 1L);
  }

  @Test
  void theServiceGoingDownDropsEveryTileAndUpAsksThePlanAgain() {
    GroundPlan p = aimed();
    List<TileKey> taken = answerAll(p, T0);
    assertThat(p.dropAll()).containsExactlyInAnyOrderElementsOf(taken);
    assertThat(p.held()).isZero();
    assertThat(answerAll(p, T0.plusSeconds(1))).containsExactlyInAnyOrderElementsOf(taken);
  }

  // ------------------------------------------------------------------- the tiles held (criterion 84)

  @Test
  void criterion84ALongFlightHoldsAtMost256TilesTheLeastRecentlyUsedGoingFirstNeverOneOfTheCurrentPlans() {
    GroundPlan p = new GroundPlan();
    Set<TileKey> held = new HashSet<>();
    List<TileKey> firstPlan = null;
    Instant t = T0;
    for (int km = 0; km <= 60; km++) { // 60 km east, a plan every 1 km
      double[] camera = at(km * 1000.0, 0);
      double[] view = at(km * 1000.0 + 1225, 1225);
      p.aim(view[0], view[1], view[0], view[1], camera[0], camera[1]);
      if (firstPlan == null) {
        firstPlan = p.finePlan();
      }
      for (List<GroundPlan.Ask> asks = p.next(t, true); !asks.isEmpty(); asks = p.next(t, true)) {
        for (GroundPlan.Ask a : asks) {
          GroundPlan.Taken taken = p.onResult(a.id(), complete(), t);
          if (taken != null) {
            held.add(taken.key());
            assertThat(taken.dropped()).doesNotContainAnyElementsOf(p.finePlan()).doesNotContainAnyElementsOf(p.coarsePlan());
            taken.dropped().forEach(held::remove);
          }
        }
      }
      assertThat(p.held()).isLessThanOrEqualTo(GroundPlan.MAX_HELD).isEqualTo(held.size());
      t = t.plusSeconds(10);
    }
    assertThat(p.held()).isEqualTo(GroundPlan.MAX_HELD);
    assertThat(held).as("the first plan's tiles went first").doesNotContainAnyElementsOf(firstPlan);
    assertThat(held).containsAll(p.finePlan()).containsAll(p.coarsePlan());
  }

  @Test
  void criterion84TheCoarseRingsCurrentTilesAreNeverDroppedForFineOnes() {
    GroundPlan p = new GroundPlan();
    Instant t = T0;
    List<TileKey> ring = null;
    int dropped = 0;
    for (int n = 0; n < 80; n++) { // the camera holds still while its view sweeps 2 to 9 km round it: many fine plans, one ring
      double angle = Math.toRadians(n * 37);
      double r = 2_000 + 7_000 * (n % 8) / 7.0;
      double[] view = at(r * Math.sin(angle), r * Math.cos(angle));
      p.aim(view[0], view[1], view[0], view[1], LON, LAT);
      if (ring == null) {
        ring = p.coarsePlan();
      }
      assertThat(p.coarsePlan()).isEqualTo(ring);
      for (List<GroundPlan.Ask> asks = p.next(t, true); !asks.isEmpty(); asks = p.next(t, true)) {
        for (GroundPlan.Ask a : asks) {
          GroundPlan.Taken taken = p.onResult(a.id(), complete(), t);
          if (taken != null) {
            assertThat(taken.dropped()).doesNotContainAnyElementsOf(ring).doesNotContainAnyElementsOf(p.finePlan());
            dropped += taken.dropped().size();
          }
        }
      }
      t = t.plusSeconds(10);
    }
    assertThat(dropped).as("fine tiles went").isPositive();
    assertThat(p.held()).isEqualTo(GroundPlan.MAX_HELD);
  }

  @Test
  void theFinestSpacingAndTheCountsAreKeptForTheStatus() {
    GroundPlan p = aimed();
    assertThat(p.finestSpacing()).isNull();
    GroundPlan.Ask a = p.next(T0, true).getFirst();
    assertThat(p.waiting()).isTrue();
    JsonObject json = JsonObject.builder().put("columns", JsonNumber.of(128)).put("rows", JsonNumber.of(128)).put("spacingMetres", JsonNull.INSTANCE)
        .put("incomplete", JsonBoolean.of(false)).put("partlyWithoutData", JsonBoolean.of(true)).build();
    p.onResult(a.id(), new ServiceResult.Answered(new ServiceData(json, Bytes.of(new byte[GroundTile.BYTES]))), T0);
    assertThat(p.finestSpacing()).as("no data: no spacing").isNull();
    assertThat(p.waiting()).isFalse();
    answerAll(p, T0);
    assertThat(p.finestSpacing()).isEqualTo(10.0);
    assertThat(p.asks()).isEqualTo(p.finePlan().size() + p.coarsePlan().size());
    assertThat(Duration.between(T0, T0.plus(GroundPlan.TIMEOUT))).isEqualTo(Duration.ofSeconds(5));
  }
}

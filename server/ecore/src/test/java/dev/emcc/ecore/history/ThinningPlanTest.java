package dev.emcc.ecore.history;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.history.ThinningPlan.Due;
import dev.emcc.ecore.history.ThinningPlan.Partition;
import dev.emcc.ecore.history.ThinningSettings.Band;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Which days are due for which band, and when a night's run starts (ADR-0073 points 5 and 7). */
class ThinningPlanTest {

  private static final List<Band> BANDS = ThinningSettings.parseBands("1d:10s,7d:1m,30d:10m");
  private static final Instant NOW = Instant.parse("2026-12-20T02:00:00Z");

  /** A UTC day's partition. */
  private static Partition day(String date) {
    LocalDate day = LocalDate.parse(date);
    return new Partition(day, day.atStartOfDay().toInstant(ZoneOffset.UTC), day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));
  }

  @Test
  void aDayEntersABandWhenItsNewestHourIsOlderThanTheBandsAge() {
    // 2026-12-18 ends at 12-19 00:00; a day later is 12-20 00:00, which has passed at 02:00
    assertThat(ThinningPlan.entered(day("2026-12-18"), BANDS, NOW)).isEqualTo(BANDS.get(0));
    assertThat(ThinningPlan.entered(day("2026-12-19"), BANDS, NOW)).isNull(); // yesterday: its end is only 2 hours old
    assertThat(ThinningPlan.entered(day("2026-12-18"), BANDS, Instant.parse("2026-12-19T23:59:59Z"))).isNull();
    assertThat(ThinningPlan.entered(day("2026-12-18"), BANDS, Instant.parse("2026-12-20T00:00:00Z"))).isEqualTo(BANDS.get(0));
    assertThat(ThinningPlan.entered(day("2026-12-12"), BANDS, NOW)).isEqualTo(BANDS.get(1)); // ended 12-13 00:00, 7 days ago
    assertThat(ThinningPlan.entered(day("2026-12-13"), BANDS, NOW)).isEqualTo(BANDS.get(0));
    assertThat(ThinningPlan.entered(day("2026-11-19"), BANDS, NOW)).isEqualTo(BANDS.get(2));
    assertThat(ThinningPlan.entered(day("2025-01-01"), BANDS, NOW)).isEqualTo(BANDS.get(2));
  }

  @Test
  void todayAndTomorrowAreNeverDue() {
    List<Partition> days = List.of(day("2026-12-20"), day("2026-12-21"), day("2026-12-19"));

    assertThat(ThinningPlan.due(days, Map.of(), BANDS, NOW)).isEmpty();
    // not even with the youngest band an admin may set, at the last instant of today
    assertThat(ThinningPlan.due(days, Map.of(), ThinningSettings.parseBands("1d:1s"), Instant.parse("2026-12-20T23:59:59.999Z"))).isEmpty();
  }

  @Test
  void theDueDaysComeOldestFirstEachWithTheCoarsestBandItHasEntered() {
    List<Partition> days = List.of(day("2026-12-18"), day("2026-11-01"), day("2026-12-20"), day("2026-12-10"));

    assertThat(ThinningPlan.due(days, Map.of(), BANDS, NOW)).containsExactly(
        new Due(day("2026-11-01"), BANDS.get(2)), new Due(day("2026-12-10"), BANDS.get(1)), new Due(day("2026-12-18"), BANDS.get(0)));
  }

  @Test
  void aDayThinnedToItsBandOrACoarserOneIsNotDue() {
    List<Partition> days = List.of(day("2026-12-18"), day("2026-12-10"), day("2026-11-01"));

    assertThat(ThinningPlan.due(days, Map.of(LocalDate.parse("2026-12-18"), 10, LocalDate.parse("2026-12-10"), 10,
        LocalDate.parse("2026-11-01"), 600), BANDS, NOW)).containsExactly(new Due(day("2026-12-10"), BANDS.get(1)));
    // an admin made the bands finer afterwards: what was removed stays removed, and the day is at its band
    assertThat(ThinningPlan.due(days, Map.of(LocalDate.parse("2026-12-18"), 3600, LocalDate.parse("2026-12-10"), 3600,
        LocalDate.parse("2026-11-01"), 3600), BANDS, NOW)).isEmpty();
  }

  @Test
  void aPartitionsOwnBoundsCountNotItsName() {
    // M11 made the days in the server's zone: this one, named 12-18, ends at 12-18 23:00 UTC
    Partition local = new Partition(LocalDate.parse("2026-12-18"), Instant.parse("2026-12-17T23:00:00Z"), Instant.parse("2026-12-18T23:00:00Z"));

    assertThat(ThinningPlan.entered(local, BANDS, Instant.parse("2026-12-19T22:59:59Z"))).isNull();
    assertThat(ThinningPlan.entered(local, BANDS, Instant.parse("2026-12-19T23:00:00Z"))).isEqualTo(BANDS.get(0));
    assertThat(local.table()).isEqualTo("events_20261218");
  }

  @Test
  void aRunStartsAtTheTimeOfDayInTheServersZone() {
    ZoneId stockholm = ZoneId.of("Europe/Stockholm");
    LocalTime two = LocalTime.of(2, 0);

    // 02:00 in Stockholm in December is 01:00 UTC
    assertThat(ThinningPlan.windowStart(Instant.parse("2026-12-20T01:00:00Z"), two, stockholm)).isEqualTo(Instant.parse("2026-12-20T01:00:00Z"));
    assertThat(ThinningPlan.windowStart(Instant.parse("2026-12-20T00:59:59Z"), two, stockholm)).isEqualTo(Instant.parse("2026-12-19T01:00:00Z"));
    assertThat(ThinningPlan.windowStart(Instant.parse("2026-12-20T18:00:00Z"), two, stockholm)).isEqualTo(Instant.parse("2026-12-20T01:00:00Z"));
    assertThat(ThinningPlan.nextStart(Instant.parse("2026-12-20T00:59:59Z"), two, stockholm)).isEqualTo(Instant.parse("2026-12-20T01:00:00Z"));
    assertThat(ThinningPlan.nextStart(Instant.parse("2026-12-20T01:00:00Z"), two, stockholm)).isEqualTo(Instant.parse("2026-12-21T01:00:00Z"));
    // in summer it is 00:00 UTC
    assertThat(ThinningPlan.nextStart(Instant.parse("2026-07-01T12:00:00Z"), two, stockholm)).isEqualTo(Instant.parse("2026-07-02T00:00:00Z"));
  }

  @Test
  void newDaysAreStartedFromTheStartUntilTheLongestRunHasPassed() {
    Instant start = Instant.parse("2026-12-20T02:00:00Z");
    Duration twoHours = Duration.ofHours(2);

    assertThat(ThinningPlan.inWindow(start, start, twoHours)).isTrue();
    assertThat(ThinningPlan.inWindow(Instant.parse("2026-12-20T03:59:59Z"), start, twoHours)).isTrue();
    assertThat(ThinningPlan.inWindow(Instant.parse("2026-12-20T04:00:00Z"), start, twoHours)).isFalse();
    assertThat(ThinningPlan.inWindow(Instant.parse("2026-12-20T01:59:59Z"), start, twoHours)).isFalse();
  }
}

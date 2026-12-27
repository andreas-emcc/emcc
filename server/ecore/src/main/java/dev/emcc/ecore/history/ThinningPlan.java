package dev.emcc.ecore.history;

import dev.emcc.ecore.history.ThinningSettings.Band;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Which days are due for which band, and when a night's run starts (ADR-0073 points 5 and 7). Pure:
 * no database, no clock of its own.
 */
final class ThinningPlan {

  private ThinningPlan() {}

  /**
   * A day's partition of the event table, {@code events_YYYYMMDD}, with the bounds the database
   * gives it: they are read, never taken from the name.
   *
   * @param day the date in its name
   * @param from its first instant
   * @param to the first instant after it
   */
  record Partition(LocalDate day, Instant from, Instant to) {

    /** The table's name, without its schema. */
    String table() {
      return "events_" + day.toString().replace("-", "");
    }
  }

  /** A day to thin, and the band it has entered. */
  record Due(Partition partition, Band band) {}

  /**
   * The days to thin now, oldest first, each with the coarsest band it has entered: a day enters a
   * band when its newest hour is older than the band's age, that is, when its end plus the age has
   * passed. A day already thinned to that interval or a coarser one is at its band. A band's age is
   * at least a day, so today's partition and tomorrow's are never due.
   *
   * @param applied the coarsest interval each day was thinned to, in seconds
   */
  static List<Due> due(List<Partition> partitions, Map<LocalDate, Integer> applied, List<Band> bands, Instant now) {
    List<Due> due = new ArrayList<>();
    for (Partition p : partitions) {
      Band entered = entered(p, bands, now);
      if (entered != null && applied.getOrDefault(p.day(), 0) < entered.intervalSeconds()) {
        due.add(new Due(p, entered));
      }
    }
    due.sort(Comparator.comparing((Due d) -> d.partition().to()).thenComparing(d -> d.partition().day()));
    return List.copyOf(due);
  }

  /** The coarsest band {@code p} has entered at {@code now}, or null while it is younger than every band. */
  static @Nullable Band entered(Partition p, List<Band> bands, Instant now) {
    Band entered = null;
    for (Band band : bands) {
      if (!p.to().plus(band.age()).isAfter(now)) {
        entered = band;
      }
    }
    return entered;
  }

  /** The latest start of a night's run that is not after {@code now}: today's {@code at}, or yesterday's. */
  static Instant windowStart(Instant now, LocalTime at, ZoneId zone) {
    LocalDate today = now.atZone(zone).toLocalDate();
    Instant start = ZonedDateTime.of(today, at, zone).toInstant();
    return start.isAfter(now) ? ZonedDateTime.of(today.minusDays(1), at, zone).toInstant() : start;
  }

  /** The first start of a night's run after {@code now}. */
  static Instant nextStart(Instant now, LocalTime at, ZoneId zone) {
    LocalDate today = now.atZone(zone).toLocalDate();
    Instant start = ZonedDateTime.of(today, at, zone).toInstant();
    return start.isAfter(now) ? start : ZonedDateTime.of(today.plusDays(1), at, zone).toInstant();
  }

  /** Whether a run may start a new day at {@code now}: inside the window that began at {@code windowStart}. */
  static boolean inWindow(Instant now, Instant windowStart, Duration maxDuration) {
    return !now.isBefore(windowStart) && now.isBefore(windowStart.plus(maxDuration));
  }
}

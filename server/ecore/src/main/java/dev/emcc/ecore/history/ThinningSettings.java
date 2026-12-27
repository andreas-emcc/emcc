package dev.emcc.ecore.history;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An admin's settings for thinning out old history (ADR-0073 points 4, 7 and 8), from {@code
 * emc2.history.thinning.*}. They count only with PostgreSQL: the file store keeps no history.
 *
 * @param enabled whether old days are thinned; on for a new install, off after an upgrade from M11
 * @param bands the age bands, youngest first
 * @param at when a night's run starts, in {@code zone}
 * @param maxDuration how long after {@code at} a new day may still be started; a day whose copy has
 *     begun is always finished (owner, 2026-12-13)
 * @param zone the server's time zone, for {@code at}
 */
public record ThinningSettings(boolean enabled, List<Band> bands, LocalTime at, Duration maxDuration, ZoneId zone) {

  /** The most bands an admin may set. */
  public static final int MAX_BANDS = 8;
  /** The defaults (ADR-0073 point 4): after 1 day one move per 10 s, after 7 days per minute, after 30 days per 10 minutes. */
  public static final String DEFAULT_BANDS = "1d:10s,7d:1m,30d:10m";
  public static final String DEFAULT_AT = "02:00";
  public static final Duration DEFAULT_MAX_DURATION = Duration.ofHours(2);

  private static final Duration DAY = Duration.ofDays(1);
  private static final Pattern DURATION = Pattern.compile("([0-9]{1,9})([smhd])");
  private static final Pattern AT = Pattern.compile("([01][0-9]|2[0-3]):([0-5][0-9])");

  /**
   * One age band: a day whose newest hour is older than {@code age} keeps at most one move per
   * object per {@code interval}.
   *
   * @param age from 1 day
   * @param interval whole seconds, from 1 s to 1 day
   */
  public record Band(Duration age, Duration interval) {

    public Band {
      Objects.requireNonNull(age, "age");
      Objects.requireNonNull(interval, "interval");
      if (age.compareTo(DAY) < 0) {
        throw new IllegalArgumentException("a band's age must be at least 1 day: " + text(age));
      }
      if (interval.compareTo(Duration.ofSeconds(1)) < 0 || interval.compareTo(DAY) > 0 || interval.getNano() != 0) {
        throw new IllegalArgumentException("a band's interval must be whole seconds, from 1 s to 1 day: " + text(interval));
      }
    }

    /** The interval in seconds, 1 to 86 400. */
    public int intervalSeconds() {
      return (int) interval.toSeconds();
    }

    @Override
    public String toString() {
      return text(age) + ":" + text(interval);
    }
  }

  public ThinningSettings {
    bands = List.copyOf(bands);
    Objects.requireNonNull(at, "at");
    Objects.requireNonNull(maxDuration, "maxDuration");
    Objects.requireNonNull(zone, "zone");
    if (bands.isEmpty() || bands.size() > MAX_BANDS) {
      throw new IllegalArgumentException("there must be 1 to " + MAX_BANDS + " bands: " + bands.size());
    }
    for (int i = 1; i < bands.size(); i++) {
      Band before = bands.get(i - 1);
      Band band = bands.get(i);
      if (band.age().compareTo(before.age()) <= 0 || band.interval().compareTo(before.interval()) <= 0) {
        throw new IllegalArgumentException("the bands' ages and intervals must both rise: " + band + " follows " + before);
      }
    }
    checkMaxDuration(maxDuration);
  }

  /** The longest run is from 1 minute to 1 day. */
  public static void checkMaxDuration(Duration maxDuration) {
    if (maxDuration.compareTo(Duration.ofMinutes(1)) < 0 || maxDuration.compareTo(DAY) > 0) {
      throw new IllegalArgumentException("the longest run must be from 1 minute to 1 day: " + text(maxDuration));
    }
  }

  /** On, with the default bands, at 02:00 for at most 2 hours. */
  public static ThinningSettings defaults(ZoneId zone) {
    return new ThinningSettings(true, parseBands(DEFAULT_BANDS), parseAt(DEFAULT_AT), DEFAULT_MAX_DURATION, zone);
  }

  /** The same settings, on or off. */
  public ThinningSettings enabled(boolean on) {
    return new ThinningSettings(on, bands, at, maxDuration, zone);
  }

  /**
   * The bands as an admin writes them: {@code age:interval} pairs separated by commas, each a whole
   * number with {@code s}, {@code m}, {@code h} or {@code d}, e.g. {@code 1d:10s,7d:1m,30d:10m}.
   *
   * @throws IllegalArgumentException saying what is wrong
   */
  public static List<Band> parseBands(String text) {
    List<Band> bands = new ArrayList<>();
    for (String pair : text.split(",", -1)) {
      String[] parts = pair.strip().split(":", -1);
      if (parts.length != 2) {
        throw new IllegalArgumentException("a band is written age:interval, e.g. 7d:1m: \"" + pair.strip() + "\"");
      }
      bands.add(new Band(parseDuration(parts[0].strip()), parseDuration(parts[1].strip())));
    }
    return List.copyOf(bands);
  }

  /** A whole number of seconds, minutes, hours or days: {@code 10s}, {@code 1m}, {@code 2h}, {@code 30d}. */
  public static Duration parseDuration(String text) {
    Matcher m = DURATION.matcher(text);
    if (!m.matches()) {
      throw new IllegalArgumentException("a time is a whole number with s, m, h or d, e.g. 10s or 30d: \"" + text + "\"");
    }
    long n = Long.parseLong(m.group(1));
    return switch (m.group(2)) {
      case "s" -> Duration.ofSeconds(n);
      case "m" -> Duration.ofMinutes(n);
      case "h" -> Duration.ofHours(n);
      default -> Duration.ofDays(n);
    };
  }

  /** The time of day a run starts, {@code HH:mm}. */
  public static LocalTime parseAt(String text) {
    Matcher m = AT.matcher(text);
    if (!m.matches()) {
      throw new IllegalArgumentException("the time of day is written HH:mm, e.g. 02:00: \"" + text + "\"");
    }
    try {
      return LocalTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
    } catch (DateTimeException e) {
      throw new IllegalArgumentException("the time of day is written HH:mm, e.g. 02:00: \"" + text + "\"", e);
    }
  }

  /** A duration as an admin writes it, in its largest whole unit. */
  static String text(Duration d) {
    long s = d.toSeconds();
    if (d.getNano() != 0 || s == 0) {
      return d.toString();
    }
    return s % 86_400 == 0 ? s / 86_400 + "d" : s % 3_600 == 0 ? s / 3_600 + "h" : s % 60 == 0 ? s / 60 + "m" : s + "s";
  }
}

package dev.emcc.app;

import dev.emcc.ecore.history.ThinningSettings;
import java.time.Duration;
import java.time.ZoneId;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Thinning out old history (ADR-0073 points 4, 7 and 8), from {@code emc2.history.thinning.*}:
 *
 * <ul>
 *   <li>{@code enabled}: {@code true} by default; the upgrade from M11 writes {@code false};
 *   <li>{@code bands}: age and interval pairs, {@code 1d:10s,7d:1m,30d:10m} by default: at most 8, ages and
 *       intervals both rising, an age from 1 day, an interval from 1 s to 1 day;
 *   <li>{@code at}: when a night's run starts, {@code 02:00} by default, in the server's time zone;
 *   <li>{@code max-duration}: how long after that a new day may still be started, {@code 2h} by default.
 * </ul>
 *
 * They count only with the picture in PostgreSQL (the file store keeps no history); there, a wrong value stops the
 * start.
 */
@ConfigurationProperties("emc2.history.thinning")
record HistoryProperties(@Nullable Boolean enabled, @Nullable String bands, @Nullable String at, @Nullable Duration maxDuration) {

  /** Whether an admin set any of them: with the file store they are ignored, and the log says so. */
  boolean anySet() {
    return enabled != null || bands != null || at != null || maxDuration != null;
  }

  /**
   * ECore's settings; throws {@link IllegalStateException} with the key that is wrong.
   *
   * @param zone the server's time zone, for {@code at}
   */
  ThinningSettings settings(ZoneId zone) {
    String key = "bands";
    try {
      var parsedBands = ThinningSettings.parseBands(bands == null || bands.isBlank() ? ThinningSettings.DEFAULT_BANDS : bands.strip());
      key = "at";
      var parsedAt = ThinningSettings.parseAt(at == null || at.isBlank() ? ThinningSettings.DEFAULT_AT : at.strip());
      key = "max-duration";
      Duration longest = maxDuration == null ? ThinningSettings.DEFAULT_MAX_DURATION : maxDuration;
      ThinningSettings.checkMaxDuration(longest);
      key = "bands";
      return new ThinningSettings(enabled == null || enabled, parsedBands, parsedAt, longest, zone);
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("emc2.history.thinning." + key + ": " + e.getMessage(), e);
    }
  }
}

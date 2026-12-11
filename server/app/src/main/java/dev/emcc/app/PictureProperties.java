package dev.emcc.app;

import dev.emcc.ecore.persistence.PictureHealth;
import dev.emcc.ecore.persistence.PictureStoreChoice;
import dev.emcc.ecore.persistence.PostgresSettings;
import java.time.Duration;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where the picture is kept (ADR-0068 points 2, 3 and 7), from {@code emc2.picture.*}:
 *
 * <ul>
 *   <li>{@code emc2.picture.store}: {@code files}, the default, or {@code postgresql};
 *   <li>{@code emc2.picture.postgresql.host}, {@code .port}, {@code .database}, {@code .user} and
 *       {@code .schema} in {@code settings/emcc.properties}, and {@code .password} in a credentials
 *       file, {@code settings/credentials/postgresql.properties} (ADR-0060);
 *   <li>{@code emc2.picture.copy-back}: {@code true} with the file store copies the picture from that
 *       database into an empty file store at the next start, once;
 *   <li>{@code emc2.picture.postgresql.max-backlog} (100 000) and {@code .max-away} (5m): past either,
 *       while the database cannot be written, saved changes are refused with {@code STORE_UNAVAILABLE}
 *       (ADR-0068 point 9, M11 C4).
 * </ul>
 *
 * A wrong value stops the start. Nothing here loads the JDBC driver.
 */
@ConfigurationProperties("emc2.picture")
record PictureProperties(@Nullable String store, @Nullable Postgresql postgresql, @Nullable Boolean copyBack) {

  /** The database's settings, as configured. */
  record Postgresql(
      @Nullable String host, @Nullable Integer port, @Nullable String database, @Nullable String user, @Nullable String password,
      @Nullable String schema, @Nullable Integer maxBacklog, @Nullable Duration maxAway) {

    /** Never shows the password. */
    @Override
    public String toString() {
      return "Postgresql[" + user + "@" + host + ":" + port + "/" + database + ", schema " + schema + ", max-backlog " + maxBacklog
          + ", max-away " + maxAway + ", password not shown]";
    }
  }

  /** ECore's choice; throws {@link IllegalStateException} with the key that is wrong. */
  PictureStoreChoice choice() {
    String chosen = store == null || store.isBlank() ? "files" : store.strip().toLowerCase(Locale.ROOT);
    boolean back = copyBack != null && copyBack;
    return switch (chosen) {
      case "files" -> back ? PictureStoreChoice.filesCopiedBackFrom(settings()) : PictureStoreChoice.FILES;
      case "postgresql" -> {
        if (back) {
          throw new IllegalStateException("emc2.picture.copy-back is for the file store: set emc2.picture.store=files with it");
        }
        Postgresql p = postgresql;
        int backlog = p == null || p.maxBacklog() == null ? PictureHealth.DEFAULT_MAX_BACKLOG : p.maxBacklog();
        Duration away = p == null || p.maxAway() == null ? PictureHealth.DEFAULT_MAX_AWAY : p.maxAway();
        if (backlog < 1) {
          throw new IllegalStateException("emc2.picture.postgresql.max-backlog must be at least 1: " + backlog);
        }
        if (away.isNegative() || away.isZero()) {
          throw new IllegalStateException("emc2.picture.postgresql.max-away must be longer than 0: " + away);
        }
        yield PictureStoreChoice.postgres(settings()).withLimits(backlog, away);
      }
      default -> throw new IllegalStateException("emc2.picture.store must be files or postgresql: " + store);
    };
  }

  private PostgresSettings settings() {
    Postgresql p = postgresql == null ? new Postgresql(null, null, null, null, null, null, null, null) : postgresql;
    if (p.password() == null || p.password().isEmpty()) {
      throw new IllegalStateException("emc2.picture.postgresql.password is not set: put it in settings/credentials/postgresql.properties");
    }
    try {
      return new PostgresSettings(orElse(p.host(), "127.0.0.1"), p.port() == null ? 5432 : p.port(), orElse(p.database(), "emcc"),
          orElse(p.user(), "emcc"), p.password(), orElse(p.schema(), PostgresSettings.DEFAULT_SCHEMA));
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("emc2.picture.postgresql.*: " + e.getMessage(), e);
    }
  }

  private static String orElse(@Nullable String value, String otherwise) {
    return value == null || value.isBlank() ? otherwise : value.strip();
  }

  /** Never shows the password. */
  @Override
  public String toString() {
    return "PictureProperties[store=" + store + ", postgresql=" + postgresql + ", copyBack=" + copyBack + "]";
  }
}

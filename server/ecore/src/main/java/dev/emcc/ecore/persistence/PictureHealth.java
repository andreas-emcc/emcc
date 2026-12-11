package dev.emcc.ecore.persistence;

import java.time.Duration;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * How the picture's store is doing (ADR-0068 points 8 and 9; M11 C4), for the Monitor and for the
 * object store's refusals. Immutable: the persistence worker makes one after each flush.
 *
 * @param store {@code files}, {@code postgresql} or {@code memory}
 * @param state {@link #OK}; {@link #DEGRADED} while writes fail and the changes wait in memory;
 *     {@link #UNAVAILABLE} past a limit, while the object store refuses saved changes with {@code
 *     STORE_UNAVAILABLE}
 * @param backlog the saved changes waiting to be written
 * @param lastWrittenMillis when a write last succeeded; null before the first
 * @param lastWriteMillis how long that write took
 * @param awaySinceMillis when writes began to fail; null while they succeed
 * @param lastError why the last write failed, without its statement or data; null while they succeed
 * @param maxBacklog the backlog past which saved changes are refused; 0 for a store with no limit
 * @param maxAwaySeconds how long writes may fail before saved changes are refused; 0 for no limit
 */
public record PictureHealth(
    String store, String state, long backlog, @Nullable Long lastWrittenMillis, long lastWriteMillis,
    @Nullable Long awaySinceMillis, @Nullable String lastError, long maxBacklog, long maxAwaySeconds) {

  public static final String OK = "OK";
  public static final String DEGRADED = "DEGRADED";
  public static final String UNAVAILABLE = "UNAVAILABLE";

  /** The default limits (ADR-0068 point 9): 100 000 changes waiting, or 5 minutes. */
  public static final int DEFAULT_MAX_BACKLOG = 100_000;
  public static final Duration DEFAULT_MAX_AWAY = Duration.ofMinutes(5);

  public PictureHealth {
    Objects.requireNonNull(store, "store");
    Objects.requireNonNull(state, "state");
  }

  /** A store that never goes away: the file store, or memory in tests. */
  public static PictureHealth always(String store) {
    return new PictureHealth(store, OK, 0, null, 0, null, null, 0, 0);
  }

  /** Whether saved changes are refused. */
  public boolean refusing() {
    return UNAVAILABLE.equals(state);
  }
}

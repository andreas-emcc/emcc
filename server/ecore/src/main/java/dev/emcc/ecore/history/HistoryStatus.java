package dev.emcc.ecore.history;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * How thinning is doing (ADR-0073 point 11), for the Monitor's "History" line. Immutable: the
 * history worker makes a new one when something changes.
 *
 * @param state {@link #NONE} (the file store: no history kept), {@link #OFF}, {@link #IDLE}, {@link
 *     #RUNNING} or {@link #FAILED} (the last run stopped on an error; the next night tries again)
 * @param lastRunStartedMillis when the last run started; null before the first one known
 * @param lastRunEndedMillis when it ended; null while it runs, and before the first
 * @param partitionsThinned the days the last run thinned
 * @param rowsRemoved the moves the last run removed
 * @param bytesFreed the bytes the last run freed: the old tables' sizes less the new ones'
 * @param oldestDayNotAtBand the oldest day, {@code YYYY-MM-DD}, that has entered a band it is not
 *     thinned to; null when every day is at its band, or not known
 * @param nextRunMillis when the next run starts; null when off
 * @param lastError why the last run stopped, without statements or data; null when it ended well
 * @param thinningDay the day being copied now, {@code YYYY-MM-DD}; null when none is
 */
public record HistoryStatus(
    String state, @Nullable Long lastRunStartedMillis, @Nullable Long lastRunEndedMillis, int partitionsThinned, long rowsRemoved,
    long bytesFreed, @Nullable String oldestDayNotAtBand, @Nullable Long nextRunMillis, @Nullable String lastError,
    @Nullable String thinningDay) {

  public static final String NONE = "none";
  public static final String OFF = "off";
  public static final String IDLE = "idle";
  public static final String RUNNING = "running";
  public static final String FAILED = "failed";

  /** With the file store, or in memory: no history is kept, so there is nothing to thin (ADR-0073 point 1). */
  public static final HistoryStatus NO_HISTORY = new HistoryStatus(NONE, null, null, 0, 0, 0, null, null, null, null);

  /** PostgreSQL with thinning turned off. */
  public static final HistoryStatus TURNED_OFF = new HistoryStatus(OFF, null, null, 0, 0, 0, null, null, null, null);

  public HistoryStatus {
    Objects.requireNonNull(state, "state");
  }
}

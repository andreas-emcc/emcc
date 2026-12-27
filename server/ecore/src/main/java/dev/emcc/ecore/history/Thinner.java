package dev.emcc.ecore.history;

import dev.emcc.ecore.history.HistoryDatabase.Applied;
import dev.emcc.ecore.history.HistoryDatabase.LastRun;
import dev.emcc.ecore.history.HistoryDatabase.Slice;
import dev.emcc.ecore.history.ThinningPlan.Due;
import dev.emcc.ecore.history.ThinningPlan.Partition;
import dev.emcc.ecore.persistence.PostgresPictureStore;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A night's run, one step at a time (ADR-0073 points 5 to 7), and the status for the Monitor. The
 * history worker calls {@link #tick()} on its timer and {@link #step()} for each step, so that every
 * handler call is one short piece of work: one slice of a copy, or one try of a swap.
 *
 * <p>Every night's run first makes the event table's partitions of today and the days ahead (the external review's ARK-7),
 * also when thinning is turned off: then that is all it does.
 *
 * <p>A run starts when the clock is inside the window from {@code at} to {@code at} plus {@code
 * max-duration} and none has started in that window; a server started inside the window runs that
 * night too. It first drops what a stopped run left, then takes the days that are due, oldest
 * first. No new day is started once the window has ended; a day whose copy has begun is always
 * finished (owner, 2026-12-13). A database that goes away stops the run, and the next night's run
 * goes on from the record.
 *
 * <p>Used by one thread at a time: the history worker's.
 */
final class Thinner {

  /** A slice's rows at the start of a day; it then follows how long a slice takes. */
  static final int FIRST_SLICE = 20_000;
  static final int MIN_SLICE = 1_000;
  static final int MAX_SLICE = 200_000;
  /** A slice that takes longer is followed by smaller ones, a shorter one by larger ones. */
  static final Duration SLOW_SLICE = Duration.ofSeconds(8);
  static final Duration FAST_SLICE = Duration.ofSeconds(2);
  /** How often the swap is tried before the day is left for the next night, and the pause between tries. */
  static final int MAX_SWAP_TRIES = 10;
  static final Duration SWAP_PAUSE = Duration.ofMinutes(1);
  /** How often, between runs, the days are looked at for the Monitor's "oldest day not at its band". */
  static final Duration LOOK_EVERY = Duration.ofHours(1);

  private static final Logger LOG = LoggerFactory.getLogger(Thinner.class);

  private final ThinningSettings settings;
  private final HistoryDatabase db;
  private final Clock clock;
  private final HistoryBoard board;
  private final BooleanSupplier stopping;
  private final int firstSlice;

  private @Nullable Run run;
  /** The window the last run started in: one run a night. */
  private @Nullable Instant lastWindow;
  private @Nullable Instant lookedAt;
  private @Nullable LastRun last;
  private @Nullable String lastError;
  private @Nullable String oldestNotAtBand;

  /** A run under way. */
  private static final class Run {
    final Instant started;
    final Instant newDaysUntil;
    final Deque<Due> queue = new ArrayDeque<>();
    boolean planned;
    @Nullable Copy copy;
    /** While a swap waits for its next try. */
    @Nullable Instant waitUntil;
    int partitions;
    long rowsRemoved;
    long bytesFreed;

    Run(Instant started, Instant newDaysUntil) {
      this.started = started;
      this.newDaysUntil = newDaysUntil;
    }
  }

  /** A day being copied. */
  private static final class Copy {
    final Due due;
    final long bytesBefore;
    @Nullable UUID after;
    long read;
    long kept;
    int sliceRows;
    boolean copied;
    int swapTries;

    Copy(Due due, long bytesBefore, int sliceRows) {
      this.due = due;
      this.bytesBefore = bytesBefore;
      this.sliceRows = sliceRows;
    }
  }

  /**
   * @param stopping whether ECore is stopping: no further step is taken then
   */
  Thinner(ThinningSettings settings, HistoryDatabase db, Clock clock, HistoryBoard board, BooleanSupplier stopping) {
    this(settings, db, clock, board, stopping, FIRST_SLICE);
  }

  /** For tests: another size for a day's first slice. */
  Thinner(ThinningSettings settings, HistoryDatabase db, Clock clock, HistoryBoard board, BooleanSupplier stopping, int firstSlice) {
    this.firstSlice = firstSlice;
    this.settings = settings;
    this.db = db;
    this.clock = clock;
    this.board = board;
    this.stopping = stopping;
  }

  /**
   * The timer's call. Starts a run when one is due; between runs it looks, now and then, for the
   * oldest day not at its band. Returns whether {@link #step()} is to be called now.
   */
  boolean tick() {
    Instant now = clock.instant();
    Run r = run;
    if (r != null) {
      return r.waitUntil == null || !now.isBefore(r.waitUntil);
    }
    Instant window = ThinningPlan.windowStart(now, settings.at(), settings.zone());
    if (!window.equals(lastWindow) && ThinningPlan.inWindow(now, window, settings.maxDuration())) {
      lastWindow = window;
      lastError = null;
      run = new Run(now, window.plus(settings.maxDuration()));
      if (settings.enabled()) {
        LOG.info("Thinning out old history: tonight's run starts ({}, bands {}); new days are started until {}",
            db.settingsText(), settings.bands(), window.plus(settings.maxDuration()));
      }
      publish(now);
      return true;
    }
    if (settings.enabled() && (lookedAt == null || !now.isBefore(lookedAt.plus(LOOK_EVERY)))) {
      look(now);
    }
    publish(now);
    return false;
  }

  /**
   * One step of the run: the plan, the start of a day, one slice, or one try of a swap. Returns
   * whether the next step is to follow at once; false when the run has ended or waits for a swap's
   * next try. Never throws: a failure ends the run and shows in the status.
   */
  boolean step() {
    Run r = run;
    if (r == null || stopping.getAsBoolean()) {
      return false;
    }
    try {
      boolean more = advance(r, clock.instant());
      publish(clock.instant());
      return more;
    } catch (SQLException | RuntimeException e) {
      fail(r, e);
      return false;
    }
  }

  private boolean advance(Run r, Instant now) throws SQLException {
    if (!r.planned) {
      daysAhead(now);
      if (!settings.enabled()) { // thinning is off: the night's run was the days ahead
        run = null;
        return false;
      }
      List<String> left = db.dropHalfMade();
      if (!left.isEmpty()) {
        LOG.info("Thinning out old history: dropped {} that a stopped run left; their days are whole", left);
      }
      r.queue.addAll(ThinningPlan.due(db.partitions(), db.applied(), settings.bands(), now));
      r.planned = true;
      return true;
    }
    Copy copy = r.copy;
    if (copy == null) {
      Due next = r.queue.peek();
      if (next == null || !now.isBefore(r.newDaysUntil)) {
        finish(r, now);
        return false;
      }
      r.queue.remove();
      r.copy = new Copy(next, db.begin(next.partition()), firstSlice);
      return true;
    }
    return copy.copied ? swap(r, copy, now) : slice(copy);
  }

  /**
   * The external review's ARK-7 (owner AVB): each night, first, the event table's partitions of today and the days ahead,
   * so that the picture's writer does not make one inside a write. A lock that is not free leaves it to the next night:
   * the days are made a week ahead.
   */
  private void daysAhead(Instant now) throws SQLException {
    try {
      int made = db.makeDaysAhead(LocalDate.ofInstant(now, ZoneOffset.UTC));
      if (made > 0) {
        LOG.info("The event table's days ahead: {} made, up to {} days after today", made, PostgresPictureStore.DAYS_AHEAD);
      }
    } catch (SQLException e) {
      if (!HistoryDatabase.LOCK_NOT_AVAILABLE.equals(e.getSQLState())) {
        throw e;
      }
      LOG.warn("The event table's days ahead could not be made tonight: its locks were not free within {} s. The next "
          + "night tries again", HistoryDatabase.LOCK_SECONDS);
    }
  }

  private boolean slice(Copy copy) throws SQLException {
    long started = System.nanoTime();
    Slice slice;
    try {
      slice = db.copySlice(copy.due.partition(), copy.after, copy.sliceRows, copy.due.band().intervalSeconds());
    } catch (SQLException e) {
      if (HistoryDatabase.QUERY_CANCELED.equals(e.getSQLState()) && copy.sliceRows > MIN_SLICE && !stopping.getAsBoolean()) {
        copy.sliceRows = Math.max(MIN_SLICE, copy.sliceRows / 4); // too much for one statement: the same rows in smaller slices
        return true;
      }
      throw e;
    }
    Duration took = Duration.ofNanos(System.nanoTime() - started);
    copy.read += slice.read();
    copy.kept += slice.kept();
    copy.after = slice.last();
    copy.copied = slice.done();
    if (took.compareTo(SLOW_SLICE) > 0) {
      copy.sliceRows = Math.max(MIN_SLICE, copy.sliceRows / 2);
    } else if (took.compareTo(FAST_SLICE) < 0) {
      copy.sliceRows = Math.min(MAX_SLICE, copy.sliceRows * 2);
    }
    return true;
  }

  private boolean swap(Run r, Copy copy, Instant now) throws SQLException {
    Partition p = copy.due.partition();
    int interval = copy.due.band().intervalSeconds();
    if (copy.kept == copy.read) { // nothing to remove: the day is at its band as it is
      db.keepAsItIs(p, new Applied(p.day(), interval, now, r.started, copy.read, copy.kept, copy.bytesBefore, copy.bytesBefore));
      LOG.info("Thinning out old history: {} has no move to remove at one per {}; it stays as it is", p.day(),
          ThinningSettings.text(copy.due.band().interval()));
      r.partitions++;
      r.copy = null;
      return true;
    }
    long bytesAfter = db.copySize(p);
    if (db.swap(p, new Applied(p.day(), interval, now, r.started, copy.read, copy.kept, copy.bytesBefore, bytesAfter))) {
      LOG.info("Thinning out old history: {} thinned to one move per {}: {} of {} events kept, {} of {} bytes", p.day(),
          ThinningSettings.text(copy.due.band().interval()), copy.kept, copy.read, bytesAfter, copy.bytesBefore);
      r.partitions++;
      r.rowsRemoved += copy.read - copy.kept;
      r.bytesFreed += copy.bytesBefore - bytesAfter;
      r.copy = null;
      r.waitUntil = null;
      return true;
    }
    copy.swapTries++;
    if (copy.swapTries >= MAX_SWAP_TRIES) {
      db.dropCopy(p);
      LOG.warn("Thinning out old history: {} could not be swapped in {} tries, the event table's locks were never free "
          + "within {} s; its copy is dropped and the day waits for the next night", p.day(), MAX_SWAP_TRIES,
          HistoryDatabase.LOCK_SECONDS);
      r.copy = null;
      r.waitUntil = null;
      return true;
    }
    r.waitUntil = now.plus(SWAP_PAUSE);
    return false;
  }

  private void finish(Run r, Instant now) {
    run = null;
    last = new LastRun(r.started, now, r.partitions, r.rowsRemoved, r.bytesFreed);
    if (r.queue.isEmpty()) {
      LOG.info("Thinning out old history: tonight's run is done: {}, {} events removed, {} bytes freed", days(r.partitions),
          r.rowsRemoved, r.bytesFreed);
    } else {
      LOG.info("Thinning out old history: tonight's run ends at its longest time: {}, {} events removed, {} bytes "
          + "freed; {} wait for the next night, the oldest {}", days(r.partitions), r.rowsRemoved, r.bytesFreed,
          days(r.queue.size()), r.queue.peek().partition().day());
    }
    look(now);
  }

  private static String days(int n) {
    return n == 1 ? "1 day" : n + " days";
  }

  /** A failure stops the run (point 7): what it finished stays, a half-made copy is dropped by the next run. */
  private void fail(Run r, Exception e) {
    Instant now = clock.instant();
    run = null;
    if (!settings.enabled()) { // only the days ahead were to be made
      if (!stopping.getAsBoolean()) {
        LOG.warn("The event table's days ahead could not be made tonight ({}). A write makes its day itself when it must, "
            + "and the next night tries again", PostgresPictureStore.shortly(e));
      }
      db.close();
      return;
    }
    last = new LastRun(r.started, now, r.partitions, r.rowsRemoved, r.bytesFreed);
    if (stopping.getAsBoolean()) {
      LOG.info("Thinning out old history: the run stops with the server; a half-made copy is dropped by the next run");
    } else {
      lastError = PostgresPictureStore.shortly(e);
      Copy copy = r.copy;
      LOG.warn("Thinning out old history: the run stopped{} ({}); the old days are whole, and the next night's run goes on",
          copy == null ? "" : " while copying " + copy.due.partition().day(), lastError);
    }
    db.close();
    publish(now);
  }

  /** Reads which day is the oldest not at its band, and once the newest run in the record. A failure leaves what was known. */
  private void look(Instant now) {
    lookedAt = now;
    try {
      List<Partition> partitions = db.partitions();
      Map<LocalDate, Integer> applied = db.applied();
      List<Due> due = ThinningPlan.due(partitions, applied, settings.bands(), now);
      oldestNotAtBand = due.isEmpty() ? null : due.get(0).partition().day().toString();
      if (last == null) {
        last = db.lastRun();
      }
    } catch (SQLException | RuntimeException e) {
      LOG.debug("Thinning out old history: the days could not be read ({})", PostgresPictureStore.shortly(e));
      db.close();
    }
  }

  private void publish(Instant now) {
    if (!settings.enabled()) {
      return; // the status stays "off"
    }
    Run r = run;
    LastRun done = last;
    Long next = ThinningPlan.nextStart(now, settings.at(), settings.zone()).toEpochMilli();
    if (r != null) {
      Copy copy = r.copy;
      board.set(new HistoryStatus(HistoryStatus.RUNNING, r.started.toEpochMilli(), null, r.partitions, r.rowsRemoved, r.bytesFreed,
          oldestNotAtBand, next, null, copy == null ? null : copy.due.partition().day().toString()));
    } else {
      board.set(new HistoryStatus(lastError == null ? HistoryStatus.IDLE : HistoryStatus.FAILED,
          done == null ? null : done.started().toEpochMilli(), done == null ? null : done.ended().toEpochMilli(),
          done == null ? 0 : done.partitions(), done == null ? 0 : done.rowsRemoved(), done == null ? 0 : done.bytesFreed(),
          oldestNotAtBand, next, lastError, null));
    }
  }
}

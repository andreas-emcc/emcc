package dev.emcc.ecore.history;

import dev.emcc.ecore.persistence.PostgresSettings;
import dev.emcc.ecore.runtime.Owner;
import dev.emcc.ecore.runtime.WorkerHandle;
import dev.emcc.ecore.runtime.WorkerOptions;
import dev.emcc.ecore.runtime.WorkerRuntime;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Thinning out old history, as ECore starts and stops it (ADR-0073): the history worker with its
 * timer and its own database connection, when the picture is in PostgreSQL. Each night the worker
 * also makes the event table's partitions for the days ahead (the external review's ARK-7, owner
 * AVB), so it runs with thinning turned off too: then it thins nothing, and connects only at night.
 */
public final class HistoryThinning {

  /** The owner of the history worker and its timer. */
  public static final String OWNER = "core-history";
  /** How often the worker looks whether a run is due. */
  public static final Duration TICK = Duration.ofSeconds(30);

  private static final Logger LOG = LoggerFactory.getLogger(HistoryThinning.class);

  private final WorkerRuntime runtime;
  private final HistoryBoard board;
  private final HistoryDatabase database;
  /** Set once, at the stop: the worker takes no further step. */
  private final AtomicBoolean stopping = new AtomicBoolean();

  private HistoryThinning(WorkerRuntime runtime, HistoryBoard board, HistoryDatabase database) {
    this.runtime = runtime;
    this.board = board;
    this.database = database;
  }

  /**
   * Starts thinning for the picture's database.
   *
   * @param database where the picture is kept; the history worker gets a connection of its own to it
   */
  public static HistoryThinning start(WorkerRuntime runtime, ThinningSettings settings, PostgresSettings database, Clock clock) {
    Objects.requireNonNull(runtime, "runtime");
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(database, "database");
    Objects.requireNonNull(clock, "clock");
    HistoryBoard board = new HistoryBoard(!settings.enabled() ? HistoryStatus.TURNED_OFF
        : new HistoryStatus(HistoryStatus.IDLE, null, null, 0, 0, 0, null,
            ThinningPlan.nextStart(clock.instant(), settings.at(), settings.zone()).toEpochMilli(), null, null));
    HistoryDatabase db = new HistoryDatabase(database);
    HistoryThinning thinning = new HistoryThinning(runtime, board, db);
    Owner owner = runtime.owner(OWNER);
    WorkerHandle<HistoryWorker.Msg> worker = owner.spawn(WorkerOptions.<HistoryWorker.Msg>of("history",
            () -> new HistoryWorker(new Thinner(settings, db, clock, board, thinning.stopping::get)))
        .budget(WorkerOptions.MAX_BUDGET));
    owner.every(TICK, worker, HistoryWorker.Tick.TICK);
    if (settings.enabled()) {
      LOG.info("Thinning out old history is on: bands {}, nightly at {} ({}), new days started for {}", settings.bands(),
          settings.at(), settings.zone(), ThinningSettings.text(settings.maxDuration()));
    } else {
      LOG.info("Thinning out old history is off (emc2.history.thinning.enabled=false): the event table keeps every move. "
          + "Its days ahead are still made nightly at {} ({})", settings.at(), settings.zone());
    }
    return thinning;
  }

  /** How thinning is doing, for the Monitor. Any thread. */
  public HistoryStatus status() {
    return board.current();
  }

  /**
   * Stops the history worker: no further step is taken, a slice in flight is cancelled, and the
   * connection is closed. A half-made copy stays; the next run drops it, and its day is whole.
   */
  public void stop() {
    stopping.set(true);
    database.cancelInFlight();
    runtime.owner(OWNER).stop(); // joins the worker: the connection is then no one's
    database.close();
  }
}

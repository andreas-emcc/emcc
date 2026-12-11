package dev.emcc.ecore.persistence;

import static dev.emcc.ecore.persistence.Events.layerCreated;
import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.runtime.MessageHandler;
import dev.emcc.ecore.runtime.Overflow;
import dev.emcc.ecore.runtime.ReplyHandle;
import dev.emcc.ecore.runtime.RuntimeConfig;
import dev.emcc.ecore.runtime.SendOutcome;
import dev.emcc.ecore.runtime.WorkerHandle;
import dev.emcc.ecore.runtime.WorkerOptions;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.ecore.store.PictureSnapshot;
import dev.emcc.ecore.store.StoreMsg;
import dev.emcc.sdk.model.ChangeEvent;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * ADR-0068 point 9 (M11 C4): the picture store's health, what the persistence worker does with it,
 * and when the PostgreSQL store says DEGRADED and UNAVAILABLE. No database: a closed loopback port
 * stands for one that went away.
 */
class PictureHealthTest {

  private static final PictureHealth AWAY = new PictureHealth("postgresql", PictureHealth.UNAVAILABLE, 7, null, 0, 1L, "gone", 5, 60);

  /** A store whose health the test sets. */
  private static final class Store implements PictureStore {
    PictureHealth health = PictureHealth.always("postgresql");

    @Override
    public Stored load() {
      return new Stored(PictureSnapshot.empty(), List.of());
    }

    @Override
    public void append(ChangeEvent event) {}

    @Override
    public void appendNotSaved(long from, long to) {}

    @Override
    public void appendNotSavedVersion(UUID id, long version, long before) {}

    @Override
    public void flush() {}

    @Override
    public void replaceWith(PictureSnapshot snapshot) {}

    @Override
    public PictureHealth health() {
      return health;
    }

    @Override
    public void close() {}
  }

  @Test
  void theWorkerPublishesTheHealthAndTellsTheObjectStoreOnceEachWayAgainAfterADrop() throws Exception {
    // The object store: a mailbox of one, and a handler held on a latch, so that a send can be dropped.
    List<StoreMsg.Availability> told = new CopyOnWriteArrayList<>();
    CountDownLatch hold = new CountDownLatch(1);
    CountDownLatch holding = new CountDownLatch(1);
    MessageHandler<StoreMsg> handler = (msg, ctx) -> {
      if (msg instanceof StoreMsg.Availability a) {
        told.add(a);
      } else {
        holding.countDown();
        try {
          if (!hold.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("not released");
          }
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    };
    try (WorkerRuntime runtime = WorkerRuntime.start(RuntimeConfig.defaults())) {
      WorkerHandle<StoreMsg> objectStore = runtime.owner("core-store")
          .spawn(WorkerOptions.<StoreMsg>of("object-store", () -> handler).mailbox(1, Overflow.DROP_NEWEST));
      Store store = new Store();
      PictureHealthBoard board = new PictureHealthBoard(store.health());
      PersistenceWorker worker = new PersistenceWorker(store, objectStore, 0, 0, 10_000, board);

      worker.handle(PersistMsg.Flush.TICK, null);
      assertThat(board.current().state()).isEqualTo(PictureHealth.OK);

      objectStore.send(new StoreMsg.GetSnapshot(NO_REPLY)); // held in the handler
      assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(objectStore.send(new StoreMsg.GetSnapshot(NO_REPLY))).isEqualTo(SendOutcome.ACCEPTED); // fills the mailbox
      store.health = AWAY;
      worker.handle(PersistMsg.Flush.TICK, null); // dropped: told again at the next flush
      assertThat(board.current()).isEqualTo(AWAY);
      hold.countDown();
      waitFor(() -> objectStore.send(new StoreMsg.GetSnapshot(NO_REPLY)) == SendOutcome.ACCEPTED); // the mailbox has room again
      assertThat(told).as("the dropped message never arrived").isEmpty();
      // The probe above may still sit in the one-place mailbox, so a flush may be dropped again: flush until it arrives
      waitFor(() -> flushed(worker) && !told.isEmpty());

      store.health = PictureHealth.always("postgresql");
      waitFor(() -> flushed(worker) && told.size() == 2);
      assertThat(told).containsExactly(new StoreMsg.Availability(false), new StoreMsg.Availability(true));
      assertThat(board.current().state()).isEqualTo(PictureHealth.OK);
    }
  }

  private static final ReplyHandle<PictureSnapshot> NO_REPLY = new ReplyHandle<>() {
    @Override
    public String id() {
      return "test";
    }

    @Override
    public void reply(PictureSnapshot value) {}

    @Override
    public void fail(String reason) {}
  };

  /** One flush tick; true, so it can lead a condition. A told state is not sent again, so extra ticks send nothing more. */
  private static boolean flushed(PersistenceWorker worker) {
    worker.handle(PersistMsg.Flush.TICK, null);
    return true;
  }

  private static void waitFor(java.util.function.BooleanSupplier done) throws InterruptedException {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!done.getAsBoolean()) {
      assertThat(System.nanoTime()).as("waited 10 s").isLessThan(until);
      Thread.sleep(10);
    }
  }

  @Test
  void theFileStoreIsAlwaysOk() {
    assertThat(PictureHealth.always("files").refusing()).isFalse();
    assertThat(new PictureHealth("files", PictureHealth.OK, 0, null, 0, null, null, 0, 0))
        .isEqualTo(PictureHealth.always("files"));
  }

  /** Writes fail: DEGRADED at once, UNAVAILABLE once they have failed for max-away; the changes wait. */
  @Test
  void aDatabaseThatIsAwayIsDegradedThenUnavailableAfterMaxAway() throws Exception {
    MovingClock clock = new MovingClock(Instant.parse("2026-12-08T12:00:00Z"));
    try (PostgresPictureStore store = new PostgresPictureStore(away(), new ModelJson(), clock, 100, Duration.ofMinutes(5))) {
      assertThat(store.health().state()).isEqualTo(PictureHealth.OK);
      store.append(layerCreated(1));
      store.flush();

      PictureHealth degraded = store.health();
      assertThat(degraded.state()).isEqualTo(PictureHealth.DEGRADED);
      assertThat(degraded.backlog()).isEqualTo(1);
      assertThat(degraded.awaySinceMillis()).isEqualTo(clock.instant().toEpochMilli());
      assertThat(degraded.lastError()).contains("refused").doesNotContain("not-shown-pw");
      assertThat(degraded.maxBacklog()).isEqualTo(100);
      assertThat(degraded.maxAwaySeconds()).isEqualTo(300);

      clock.now = clock.now.plus(Duration.ofMinutes(5).minusMillis(1));
      assertThat(store.health().state()).isEqualTo(PictureHealth.DEGRADED);
      clock.now = clock.now.plusMillis(1);
      assertThat(store.health().state()).isEqualTo(PictureHealth.UNAVAILABLE);
      assertThat(store.health().refusing()).isTrue();
    }
  }

  /** More changes waiting than max-backlog: UNAVAILABLE, however short the time. */
  @Test
  void aBacklogPastMaxBacklogIsUnavailable() throws Exception {
    try (PostgresPictureStore store = new PostgresPictureStore(away(), new ModelJson(), Clock.systemUTC(), 2, Duration.ofHours(1))) {
      store.append(layerCreated(1));
      store.append(layerCreated(2));
      store.flush();
      assertThat(store.health().state()).isEqualTo(PictureHealth.DEGRADED);
      store.append(layerCreated(3));
      assertThat(store.health().state()).isEqualTo(PictureHealth.UNAVAILABLE);
      assertThat(store.health().backlog()).isEqualTo(3);
    }
  }

  private static PostgresSettings away() throws Exception {
    int closed;
    try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closed = s.getLocalPort(); // free again once closed: nothing listens there
    }
    return new PostgresSettings("127.0.0.1", closed, "emcc", "emcc", "not-shown-pw", "emcc");
  }

  private static final class MovingClock extends Clock {
    Instant now;

    MovingClock(Instant now) {
      this.now = now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneId.of("UTC");
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}

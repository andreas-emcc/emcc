package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.plugin.ServiceHub.Call;
import dev.emcc.ecore.plugin.ServiceHub.Data;
import dev.emcc.ecore.plugin.ServiceHub.Failure;
import dev.emcc.ecore.plugin.ServiceHub.Result;
import dev.emcc.ecore.plugin.ServiceHub.State;
import dev.emcc.ecore.runtime.Cancellable;
import dev.emcc.ecore.runtime.ManualTime;
import dev.emcc.ecore.runtime.Overflow;
import dev.emcc.ecore.runtime.Owner;
import dev.emcc.ecore.runtime.OwnerLimits;
import dev.emcc.ecore.runtime.RuntimeConfig;
import dev.emcc.ecore.runtime.RuntimeListener;
import dev.emcc.ecore.runtime.WorkerHandle;
import dev.emcc.ecore.runtime.WorkerInfo;
import dev.emcc.ecore.runtime.WorkerOptions;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** SDK 1.14.0 (CR-0067 parts 2, 3 and 5; ADR-0071): the routing, the checks, the deadlines, STOPPED and watch. */
class ServiceHubTest {

  private static final Duration TIMEOUT = Duration.ofSeconds(2);

  private final ManualTime time = new ManualTime();
  private final AtomicReference<RuntimeListener> hears = new AtomicReference<>(RuntimeListener.NONE);
  private final WorkerRuntime runtime = WorkerRuntime.start(RuntimeConfig.defaults().time(time).listener(new RuntimeListener() {
    @Override
    public void workerRestarted(WorkerInfo worker, long restarts) {
      hears.get().workerRestarted(worker, restarts);
    }
  }));
  private final WallClock clock = new WallClock();
  private final ServiceHub hub = new ServiceHub(runtime, clock);
  private final CountDownLatch release = new CountDownLatch(1);

  private final BlockingQueue<Call> calls = new LinkedBlockingQueue<>();
  private final BlockingQueue<Object> got = new LinkedBlockingQueue<>(); // the asker's results and states

  ServiceHubTest() {
    hears.set(hub);
    hub.fix(List.of(
        ServerServicesTest.manifest("terrain", ServerServicesTest.HEIGHTS),
        ServerServicesTest.manifest("fmv", ServerServicesTest.using("terrain.heights", "^1.0.0")),
        ServerServicesTest.manifest("newer", ServerServicesTest.using("terrain.heights", "^2.0.0")),
        ServerServicesTest.manifest("lost", ServerServicesTest.using("gone.heights", "^1.0.0")),
        ServerServicesTest.manifest("other", null)));
  }

  @AfterEach
  void close() {
    release.countDown();
    runtime.close();
  }

  // ---- the workers -----------------------------------------------------------------------------

  /** The provider's worker: puts each call in {@link #calls}; a call whose request has {@code "block"} blocks it until {@link #release}. */
  private WorkerHandle<Object> provider(int mailbox, Overflow overflow, boolean restartable) {
    return runtime.owner("terrain").spawn(WorkerOptions.<Object>of("heights-" + providers.incrementAndGet(), () -> (message, ctx) -> {
      Call call = (Call) message;
      calls.add(call);
      if (call.request().json().has("block")) {
        try {
          release.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }).mailbox(mailbox, overflow).budget(Duration.ofSeconds(1)).restartable(restartable));
  }

  private final AtomicLong providers = new AtomicLong();

  private WorkerHandle<Object> provider() {
    return provider(100, Overflow.DROP_NEWEST, false);
  }

  private final Owner fmv = runtime.owner("fmv");
  /** The asker's worker: puts each result and state in {@link #got}; a {@code "hold"} string blocks it until {@link #release}. */
  private final WorkerHandle<Object> asker = fmv.spawn(WorkerOptions.<Object>of("asker", () -> (message, ctx) -> {
    if ("hold".equals(message)) {
      try {
        release.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return;
    }
    got.add(message);
  }));

  private Cancellable serve(WorkerHandle<Object> worker) {
    return hub.serve("terrain", "heights", worker, call -> call);
  }

  private void ask(String asker, String service, Data request) {
    hub.ask(asker, runtime.owner(asker), service, request, TIMEOUT, this.asker, r -> r);
  }

  private void ask(Data request) {
    ask("fmv", "terrain.heights", request);
  }

  private static Data points(int n) {
    return Data.of(JsonObject.of(Map.of("points", JsonArray.of(java.util.stream.IntStream.range(0, n).mapToObj(i -> (JsonValue) JsonNumber.of(i)).toArray(JsonValue[]::new)))));
  }

  private static Data blocking() {
    return Data.of(JsonObject.of(Map.of("points", JsonArray.of(), "block", JsonString.of("yes"))));
  }

  private static final Data HEIGHTS = Data.of(JsonObject.of(Map.of("heights", JsonArray.of(JsonNumber.of(12.5)))));

  private Call nextCall() throws InterruptedException {
    Call c = calls.poll(10, TimeUnit.SECONDS);
    assertThat(c).as("a call reached the provider").isNotNull();
    return c;
  }

  private Object next() throws InterruptedException {
    Object o = got.poll(10, TimeUnit.SECONDS);
    assertThat(o).as("something reached the asker").isNotNull();
    return o;
  }

  private Result.Failed failed() throws InterruptedException {
    return (Result.Failed) next();
  }

  private ServiceHub.ServiceStatus status(String id) {
    return hub.statuses().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
  }

  // ---- the tests -------------------------------------------------------------------------------

  @Test
  void anAnswerReachesTheAskerAndTheCallCarriesTheAskerAndTheDeadline() throws Exception {
    serve(provider());
    Instant asked = clock.instant();
    ask(points(2));

    Call call = nextCall();
    assertThat(call.service()).isEqualTo("terrain.heights");
    assertThat(call.asker()).isEqualTo("fmv");
    assertThat(call.request()).isEqualTo(points(2));
    assertThat(call.deadline()).isEqualTo(asked.plus(TIMEOUT));
    time.advance(Duration.ofMillis(30));
    call.reply().reply(new Data(HEIGHTS.json(), Bytes.of(new byte[16])));

    assertThat(next()).isEqualTo(new Result.Answered(new Data(HEIGHTS.json(), Bytes.of(new byte[16]))));
    ServiceHub.ServiceStatus s = status("terrain.heights");
    assertThat(s.asksLastMinute()).isEqualTo(1);
    assertThat(s.failures()).isEmpty();
    assertThat(s.medianMillis()).isEqualTo(30.0);
    assertThat(s.p95Millis()).isEqualTo(30.0);
    assertThat(s.up()).isTrue();
    assertThat(s.provider()).isEqualTo("terrain");
    assertThat(s.version()).isEqualTo("1.2.0");
    assertThat(s.title()).isEqualTo("Heights");
  }

  @Test
  void theChecksFailAtOnceAndTheProviderNeverSeesTheAsk() throws Exception {
    ask("other", "terrain.heights", points(1));
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.NOT_DECLARED, "not declared in serverServices.uses"));
    ask("lost", "gone.heights", points(1));
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.NO_PROVIDER, "not installed"));
    ask("newer", "terrain.heights", points(1));
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.VERSION, "version 1.2.0 outside ^2.0.0"));
    ask(points(1));
    assertThat(failed()).as("installed, not serving").isEqualTo(new Result.Failed(Failure.NO_PROVIDER, "not running"));

    serve(provider());
    ask(points(5));
    assertThat(failed().reason()).isEqualTo(Failure.INVALID_REQUEST);
    ask(Data.of(JsonObject.of(Map.of("dots", JsonArray.of()))));
    Result.Failed schema = failed();
    assertThat(schema.reason()).isEqualTo(Failure.INVALID_REQUEST);
    assertThat(schema.detail()).startsWith("/: ");
    ask(new Data(points(1).json(), Bytes.of(new byte[1])));
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.INVALID_REQUEST, "the request carries 1 bytes, at most 0"));
    ask(Data.of(JsonObject.of(Map.of("points", JsonArray.of(JsonString.of("x".repeat(ServerServices.MAX_JSON_BYTES)))))));
    assertThat(failed().detail()).matches("the request's JSON is \\d+ bytes, at most 65536");

    assertThat(calls).isEmpty();
    assertThat(status("terrain.heights").failures()).containsEntry("INVALID_REQUEST", 4L).containsEntry("VERSION", 1L)
        .containsEntry("NO_PROVIDER", 1L).containsEntry("NOT_DECLARED", 1L); // "not installed" counts under gone.heights
  }

  @Test
  void aWrongIdOrTimeoutIsABugAndThrows() {
    assertThatThrownBy(() -> hub.ask("fmv", fmv, "terrain", points(1), TIMEOUT, asker, r -> r))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a server service id");
    assertThatThrownBy(() -> hub.ask("fmv", fmv, "a.b.c", points(1), TIMEOUT, asker, r -> r)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> hub.ask("fmv", fmv, "terrain.heights", points(1), Duration.ZERO, asker, r -> r))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("a timeout is");
    assertThatThrownBy(() -> hub.ask("fmv", fmv, "terrain.heights", points(1), Duration.ofSeconds(61), asker, r -> r))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> hub.serve("terrain", "slopes", provider(), c -> c)).isInstanceOf(IllegalArgumentException.class)
        .hasMessage("the service slopes is not among terrain's serverServices.provides");
    serve(provider());
    assertThatThrownBy(() -> serve(provider())).isInstanceOf(IllegalArgumentException.class)
        .hasMessage("the service terrain.heights is served already");
  }

  @Test
  void noAnswerByTheDeadlineIsATimeoutAndALateAnswerIsDroppedAndCounted() throws Exception {
    serve(provider());
    ask(points(1));
    Call call = nextCall();
    time.advance(TIMEOUT.minusMillis(1));
    assertThat(got.poll(50, TimeUnit.MILLISECONDS)).as("not yet").isNull();
    time.advance(Duration.ofMillis(1));
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.TIMEOUT, "no answer within 2000 ms"));

    call.reply().reply(HEIGHTS);
    call.reply().fail("too late");
    assertThat(got.poll(100, TimeUnit.MILLISECONDS)).isNull();
    assertThat(status("terrain.heights").late()).isEqualTo(2);
    assertThat(status("terrain.heights").failures()).containsEntry("TIMEOUT", 1L);
  }

  @Test
  void theFirstAnswerCountsAndAnInvalidOrRefusedOneReachesTheAskerAsSuch() throws Exception {
    serve(provider());
    ask(points(1));
    Call first = nextCall();
    first.reply().reply(HEIGHTS);
    first.reply().reply(HEIGHTS);
    assertThat(next()).isInstanceOf(Result.Answered.class);
    assertThat(status("terrain.heights").late()).isEqualTo(1);

    ask(points(1));
    nextCall().reply().reply(Data.of(JsonObject.of(Map.of("depths", JsonArray.of()))));
    Result.Failed invalid = failed();
    assertThat(invalid.reason()).isEqualTo(Failure.INVALID_ANSWER);
    assertThat(invalid.detail()).startsWith("/: ");

    ask(points(1));
    nextCall().reply().reply(new Data(HEIGHTS.json(), Bytes.of(new byte[17])));
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.INVALID_ANSWER, "the answer carries 17 bytes, at most 16"));

    ask(points(1));
    nextCall().reply().fail("r".repeat(300));
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.REFUSED, "r".repeat(ServerServices.MAX_REASON)));
    assertThat(status("terrain.heights").failures()).containsEntry("INVALID_ANSWER", 2L).containsEntry("REFUSED", 1L);
  }

  @Test
  void overSixtyFourOutstandingOrThePluginsCapIsBusy() throws Exception {
    serve(provider());
    for (int i = 0; i < ServerServices.MAX_OUTSTANDING; i++) {
      ask(points(1));
    }
    for (int i = 0; i < ServerServices.MAX_OUTSTANDING; i++) {
      nextCall();
    }
    ask(points(1));
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.BUSY, "64 asks to terrain.heights are outstanding already"));
    time.advance(TIMEOUT); // all 64 time out; the slots are free again
    for (int i = 0; i < ServerServices.MAX_OUTSTANDING; i++) {
      assertThat(failed().reason()).isEqualTo(Failure.TIMEOUT);
    }

    fmv.limits(new OwnerLimits(1, 10));
    ask(points(1));
    nextCall();
    ask(points(1));
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.BUSY, "the plugin's cap of outstanding asks is reached"));
  }

  @Test
  void aFullOrDroppingMailboxIsBusyNeverASilentTimeout() throws Exception {
    WorkerHandle<Object> small = provider(1, Overflow.DROP_NEWEST, false);
    serve(small);
    ask(blocking());
    nextCall(); // held by the handler, which blocks
    ask(points(1)); // waits in the mailbox
    ask(points(1)); // refused
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.BUSY, "the provider's mailbox is full"));
    hub.release("terrain");
    assertThat(failed().reason()).isEqualTo(Failure.STOPPED);
    assertThat(failed().reason()).isEqualTo(Failure.STOPPED);

    WorkerHandle<Object> oldest = provider(1, Overflow.DROP_OLDEST, false);
    serve(oldest);
    ask(blocking());
    ask(points(1));
    ask(points(2)); // the first waiting one is dropped for it
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.BUSY, "the provider's mailbox dropped the call"));
  }

  @Test
  void aCancelOrAStopGivesTheOutstandingCallsStoppedAtOnceAndLaterAnswersAreDropped() throws Exception {
    Cancellable serving = serve(provider());
    ask(points(1));
    Call call = nextCall();
    serving.cancel();
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.STOPPED, "the provider cancelled its service"));
    call.reply().reply(HEIGHTS);
    assertThat(got.poll(100, TimeUnit.MILLISECONDS)).isNull();
    assertThat(status("terrain.heights").late()).isEqualTo(1);
    assertThat(status("terrain.heights").up()).isFalse();
    ask(points(1));
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.NO_PROVIDER, "not running"));

    serve(provider()); // served again after the cancel
    ask(points(1));
    nextCall();
    hub.release("terrain");
    assertThat(failed()).isEqualTo(new Result.Failed(Failure.STOPPED, "the provider stopped"));
  }

  @Test
  void aRestartOfTheProvidersWorkerStopsTheCallsItHeldAndTheServiceStaysUp() throws Exception { // SQ2 A
    serve(provider(100, Overflow.DROP_NEWEST, true));
    ask(blocking());
    nextCall(); // held by the handler, which hangs
    ask(points(1)); // waits in the mailbox: the new handler gets it
    time.advance(Duration.ofMillis(1_100)); // over the budget: the watchdog restarts the worker

    assertThat(failed()).isEqualTo(new Result.Failed(Failure.STOPPED, "the provider's worker restarted"));
    Call waiting = nextCall();
    assertThat(waiting.request()).isEqualTo(points(1));
    waiting.reply().reply(HEIGHTS);
    assertThat(next()).isInstanceOf(Result.Answered.class);
    assertThat(status("terrain.heights").up()).isTrue();
  }

  /** The review's F3: a provider's worker stopped for good (not a failed restart) is seen at the next ask, which takes it down. */
  @Test
  void aStoppedProviderWorkerTakesItsServiceDownAtTheNextAsk() throws Exception {
    WorkerHandle<Object> worker = provider();
    serve(worker);
    hub.watch("fmv", "terrain.heights", asker, s -> s);
    assertThat(next()).isEqualTo(new State.Up("terrain.heights", "1.2.0"));
    runtime.owner("terrain").stopWorker(worker);

    ask(points(1));
    assertThat(List.of(next(), next())).containsExactlyInAnyOrder(new Result.Failed(Failure.NO_PROVIDER, "not running"),
        new State.Down("terrain.heights", Failure.NO_PROVIDER, "not running"));
    assertThat(status("terrain.heights").up()).isFalse();
  }

  @Test
  void aStoppingAskerEndsItsAsksWithoutAResultAndFreesItsSlots() throws Exception {
    fmv.limits(new OwnerLimits(1, 10));
    serve(provider());
    ask(points(1));
    Call call = nextCall();
    hub.release("fmv");
    call.reply().reply(HEIGHTS);
    assertThat(got.poll(100, TimeUnit.MILLISECONDS)).isNull();
    ask(points(1)); // its one slot is free again
    assertThat(nextCall()).isNotNull();
    assertThat(status("terrain.heights").failures()).as("not the service's failure").isEmpty();
  }

  @Test
  void watchGivesTheStateAtOnceThenEachChange() throws Exception {
    Cancellable watching = hub.watch("fmv", "terrain.heights", asker, s -> s);
    assertThat(next()).isEqualTo(new State.Down("terrain.heights", Failure.NO_PROVIDER, "not running"));
    Cancellable serving = serve(provider());
    assertThat(next()).isEqualTo(new State.Up("terrain.heights", "1.2.0"));
    serving.cancel();
    assertThat(next()).isEqualTo(new State.Down("terrain.heights", Failure.NO_PROVIDER, "not running"));

    watching.cancel();
    serve(provider());
    assertThat(got.poll(100, TimeUnit.MILLISECONDS)).isNull();

    hub.watch("newer", "terrain.heights", asker, s -> s);
    assertThat(next()).isEqualTo(new State.Down("terrain.heights", Failure.VERSION, "version 1.2.0 outside ^2.0.0"));
    hub.watch("lost", "gone.heights", asker, s -> s);
    assertThat(next()).isEqualTo(new State.Down("gone.heights", Failure.NO_PROVIDER, "not installed"));
    hub.watch("other", "terrain.heights", asker, s -> s);
    assertThat(next()).isEqualTo(new State.Down("terrain.heights", Failure.NOT_DECLARED, "not declared in serverServices.uses"));
  }

  @Test
  void watchKeepsOnlyTheNewestStateWhileOneWaits() throws Exception {
    asker.send("hold");
    hub.watch("fmv", "terrain.heights", asker, s -> s); // Down waits
    Cancellable serving = serve(provider()); // Up: the one waiting message will carry it
    serving.cancel();
    serve(provider());
    release.countDown();

    assertThat(next()).isEqualTo(new State.Up("terrain.heights", "1.2.0"));
    assertThat(got.poll(100, TimeUnit.MILLISECONDS)).as("one message only").isNull();
  }

  @Test
  void theUnmetUsesAndTheMonitorsLines() throws Exception {
    assertThat(hub.unmet("fmv")).containsExactly("terrain.heights: not running");
    assertThat(hub.unmet("newer")).containsExactly("terrain.heights: version 1.2.0 outside ^2.0.0");
    assertThat(hub.unmet("lost")).containsExactly("gone.heights: not installed");
    assertThat(hub.unmet("other")).isEmpty();
    serve(provider());
    assertThat(hub.unmet("fmv")).isEmpty();

    assertThat(hub.statuses()).extracting(ServiceHub.ServiceStatus::id).containsExactly("gone.heights", "terrain.heights");
    ServiceHub.ServiceStatus gone = status("gone.heights");
    assertThat(gone.provider()).isNull();
    assertThat(gone.up()).isFalse();
    assertThat(gone.askers()).containsExactly(new ServiceHub.Asker("lost", "^1.0.0", "Ground under the video.", "not installed"));
    assertThat(status("terrain.heights").askers()).containsExactly(
        new ServiceHub.Asker("fmv", "^1.0.0", "Ground under the video.", null),
        new ServiceHub.Asker("newer", "^2.0.0", "Ground under the video.", "version 1.2.0 outside ^2.0.0"));
    assertThat(status("terrain.heights").medianMillis()).as("no answer yet").isNull();

    ask(points(1));
    clock.add(Duration.ofSeconds(61));
    assertThat(status("terrain.heights").asksLastMinute()).as("a minute later").isZero();
  }

  @Test
  void theMedianAndThe95thPercentileOfTheLastAnswers() throws Exception {
    serve(provider());
    for (int ms = 1; ms <= 20; ms++) {
      ask(points(1));
      Call call = nextCall();
      time.advance(Duration.ofMillis(ms));
      call.reply().reply(HEIGHTS);
      next();
    }
    ServiceHub.ServiceStatus s = status("terrain.heights");
    assertThat(s.medianMillis()).isEqualTo(10.0);
    assertThat(s.p95Millis()).isEqualTo(19.0);
    assertThat(s.asksLastMinute()).isEqualTo(20);
    assertThat(s.failures()).isEqualTo(Map.of());
  }

  /** A wall clock the test moves. */
  private static final class WallClock extends Clock {
    private final AtomicLong millis = new AtomicLong(Instant.parse("2026-12-12T10:00:00Z").toEpochMilli());

    void add(Duration d) {
      millis.addAndGet(d.toMillis());
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis.get());
    }
  }
}

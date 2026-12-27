package dev.emcc.ecore.layers;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.runtime.ReplyHandle;
import dev.emcc.ecore.runtime.RuntimeConfig;
import dev.emcc.ecore.runtime.WorkerHandle;
import dev.emcc.ecore.runtime.WorkerOptions;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.ecore.store.ImportOutcome;
import dev.emcc.ecore.store.Requester;
import dev.emcc.ecore.store.StoreMsg;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.ChangeRejection;
import dev.emcc.sdk.model.ChangeRequest;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.Operation;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** ADR-0074 points 6 and 9 (M12 C4): the imports' jobs, their batches and their limits, against a store held by the test. */
class LayerImportsTest {

  private final WorkerRuntime runtime = WorkerRuntime.start(RuntimeConfig.defaults());
  /** The batches the store got, unanswered until the test answers them. */
  private final List<StoreMsg.ImportBatch> batches = new CopyOnWriteArrayList<>();
  private final WorkerHandle<StoreMsg> store = runtime.owner("core-store").spawn(WorkerOptions.<StoreMsg>of("store", () -> (m, ctx) -> {
    if (m instanceof StoreMsg.ImportBatch b) {
      batches.add(b);
    }
  }));
  private final WorkerHandle<LayerImports.Msg> imports = runtime.owner("core-layer-files").spawn(
      WorkerOptions.<LayerImports.Msg>of("layer-imports", () -> new LayerImports(store, 1, 2)));

  @AfterEach
  void close() {
    runtime.close();
  }

  private static Requester.User user(String id) {
    return Requester.user(id, Set.of(Requester.LAYERS_EDIT, Requester.OBJECTS_EDIT));
  }

  private static LayerImportPlan.Plan plan(int requests) {
    List<ChangeRequest> all = new ArrayList<>();
    for (int i = 0; i < requests; i++) {
      all.add(ChangeRequest.delete(UUID.randomUUID(), EntityType.OBJECT, UUID.randomUUID(), null, Actor.plugin("core")));
    }
    return new LayerImportPlan.Plan(UUID.randomUUID(), all, 0, 0, requests);
  }

  /** The job id, or the failure's reason prefixed with "failed: ". */
  private String start(Requester.User user, LayerImportPlan.Plan plan) throws Exception {
    CompletableFuture<String> answer = new CompletableFuture<>();
    imports.send(new LayerImports.Start(user, "Patrol", LayerImportPlan.Mode.KEEP_IDS, plan, handle(answer), () -> {}));
    return answer.get(5, TimeUnit.SECONDS);
  }

  private LayerImports.JobStatus status(String job, String userId) throws Exception {
    CompletableFuture<List<LayerImports.JobStatus>> answer = new CompletableFuture<>();
    imports.send(new LayerImports.Get(job, userId, handle(answer)));
    List<LayerImports.JobStatus> status = answer.get(5, TimeUnit.SECONDS);
    return status.isEmpty() ? null : status.getFirst();
  }

  private static <R> ReplyHandle<R> handle(CompletableFuture<R> answer) {
    return new ReplyHandle<>() {
      @Override
      public String id() {
        return "test";
      }

      @Override
      public void reply(R value) {
        answer.complete(value);
      }

      @Override
      @SuppressWarnings("unchecked")
      public void fail(String reason) {
        answer.complete((R) ("failed: " + reason));
      }
    };
  }

  private StoreMsg.ImportBatch batch(int n) throws InterruptedException {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (batches.size() < n && System.nanoTime() < until) {
      Thread.sleep(5);
    }
    assertThat(batches).hasSizeGreaterThanOrEqualTo(n);
    return batches.get(n - 1);
  }

  @Test
  void oneImportPerUserAndTwoOnTheServer() throws Exception {
    String a = start(user("u-a"), plan(1));
    assertThat(a).doesNotStartWith("failed");

    assertThat(start(user("u-a"), plan(1))).isEqualTo("failed: " + LayerImports.BUSY_USER);
    assertThat(start(user("u-b"), plan(1))).doesNotStartWith("failed");
    assertThat(start(user("u-c"), plan(1))).isEqualTo("failed: " + LayerImports.BUSY_SERVER);
  }

  @Test
  void aJobSendsItsPlanInBatchesOneAtATimeAndEnds() throws Exception {
    String job = start(user("u-a"), plan(LayerImports.BATCH + 50));

    StoreMsg.ImportBatch first = batch(1);
    assertThat(first.requests()).hasSize(LayerImports.BATCH);
    assertThat(first.user().id()).isEqualTo("u-a");
    Thread.sleep(50);
    assertThat(batches).as("the next waits for the answer").hasSize(1);
    assertThat(status(job, "u-a").applied()).isZero();
    first.replyTo().reply(new ImportOutcome(LayerImports.BATCH, null));

    StoreMsg.ImportBatch second = batch(2);
    assertThat(second.requests()).hasSize(50);
    second.replyTo().reply(new ImportOutcome(50, null));

    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    LayerImports.JobStatus status = status(job, "u-a");
    while (status.state() == LayerImports.State.RUNNING && System.nanoTime() < until) {
      Thread.sleep(5);
      status = status(job, "u-a");
    }
    assertThat(status.state()).isEqualTo(LayerImports.State.DONE);
    assertThat(status.applied()).isEqualTo(LayerImports.BATCH + 50);
    assertThat(status(job, "u-b")).as("another user's job is not found").isNull();
    assertThat(start(user("u-a"), plan(1))).as("the user may start again").doesNotStartWith("failed");
  }

  @Test
  void aRejectionStopsTheJobWithHowFarItGot() throws Exception {
    String job = start(user("u-a"), plan(3));
    StoreMsg.ImportBatch first = batch(1);
    first.replyTo().reply(new ImportOutcome(1, new ChangeRejection(UUID.randomUUID(), EntityType.OBJECT, Operation.DELETE,
        UUID.randomUUID(), ChangeRejection.Code.STORE_UNAVAILABLE, "away", List.of(), Instant.now())));

    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    LayerImports.JobStatus status = status(job, "u-a");
    while (status.state() == LayerImports.State.RUNNING && System.nanoTime() < until) {
      Thread.sleep(5);
      status = status(job, "u-a");
    }
    assertThat(status.state()).isEqualTo(LayerImports.State.FAILED);
    assertThat(status.applied()).isEqualTo(1);
    assertThat(status.message()).isEqualTo("the store refused a change (STORE_UNAVAILABLE): away");
  }
}

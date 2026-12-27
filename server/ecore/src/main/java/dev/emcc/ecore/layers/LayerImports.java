package dev.emcc.ecore.layers;

import dev.emcc.ecore.runtime.Answer;
import dev.emcc.ecore.runtime.HandlerContext;
import dev.emcc.ecore.runtime.MessageHandler;
import dev.emcc.ecore.runtime.ReplyHandle;
import dev.emcc.ecore.runtime.WorkerHandle;
import dev.emcc.ecore.store.ImportOutcome;
import dev.emcc.ecore.store.Requester;
import dev.emcc.ecore.store.StoreMsg;
import dev.emcc.sdk.model.ChangeRequest;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The layer imports' jobs (ADR-0074 points 3, 6 and 9; M12 C4), in one worker: at most {@code perUser}
 * running for one user and {@code onServer} in all. A job sends its plan to the object store in batches
 * of {@value #BATCH} ({@link StoreMsg.ImportBatch}), one at a time, so that live traffic goes on between
 * them. A rejection or a store that does not answer stops the job, which then reports how far it got.
 * The last {@value #KEPT} finished jobs are kept for their users to read.
 */
public final class LayerImports implements MessageHandler<LayerImports.Msg> {

  /** Requests per batch. */
  static final int BATCH = 200;
  /** How long one batch may take in the store. */
  static final Duration BATCH_TIMEOUT = Duration.ofSeconds(30);
  /** Finished jobs kept for reading. */
  static final int KEPT = 32;

  private static final Logger LOG = LoggerFactory.getLogger(LayerImports.class);

  /** The worker's messages. */
  public sealed interface Msg {}

  /**
   * Starts a job; the answer is its id, or it fails with {@link #BUSY_USER} or {@link #BUSY_SERVER}.
   *
   * @param layerName for the log
   * @param ended called once when the job ends (SEC-062: its place in the {@link ImportGate} is given back); not called
   *     when the start fails
   */
  public record Start(Requester.User user, String layerName, LayerImportPlan.Mode mode, LayerImportPlan.Plan plan,
      ReplyHandle<String> replyTo, Runnable ended) implements Msg {}

  /** A job's status for its user; an empty answer is no such job of that user's. */
  public record Get(String jobId, String userId, ReplyHandle<List<JobStatus>> replyTo) implements Msg {}

  record Batched(String jobId, Answer<ImportOutcome> answer) implements Msg {}

  /** Why a start fails: the user has an import running. */
  public static final String BUSY_USER = "busy-user";
  /** Why a start fails: the server runs as many imports as it allows. */
  public static final String BUSY_SERVER = "busy-server";

  /** A job's state. */
  public enum State {
    RUNNING, DONE, FAILED;

    public String json() {
      return name().toLowerCase(java.util.Locale.ROOT);
    }
  }

  /**
   * What a job's user reads.
   *
   * @param applied how many of its {@code total} changes are applied
   * @param message why it stopped, for {@link State#FAILED}
   */
  public record JobStatus(String id, State state, LayerImportPlan.Mode mode, UUID layerId, int total, int applied, int created,
      int updated, int deleted, @Nullable String message) {}

  private static final class Job {
    final String id = UUID.randomUUID().toString();
    final Requester.User user;
    final String layerName;
    final LayerImportPlan.Mode mode;
    final LayerImportPlan.Plan plan;
    final Runnable ended;
    State state = State.RUNNING;
    int applied;
    @Nullable String message;

    Job(Requester.User user, String layerName, LayerImportPlan.Mode mode, LayerImportPlan.Plan plan, Runnable ended) {
      this.user = user;
      this.layerName = layerName;
      this.mode = mode;
      this.plan = plan;
      this.ended = ended;
    }

    JobStatus status() {
      return new JobStatus(id, state, mode, plan.layerId(), plan.requests().size(), applied, plan.created(), plan.updated(),
          plan.deleted(), message);
    }
  }

  private final WorkerHandle<StoreMsg> store;
  private final int perUser;
  private final int onServer;
  private final Map<String, Job> running = new LinkedHashMap<>();
  private final Deque<Job> finished = new ArrayDeque<>();

  public LayerImports(WorkerHandle<StoreMsg> store, int perUser, int onServer) {
    this.store = store;
    this.perUser = perUser;
    this.onServer = onServer;
  }

  @Override
  public void handle(Msg message, HandlerContext<Msg> context) {
    switch (message) {
      case Start start -> start(start, context);
      case Get get -> get.replyTo().reply(status(get.jobId(), get.userId()));
      case Batched batched -> batched(batched, context);
    }
  }

  private void start(Start start, HandlerContext<Msg> context) {
    long mine = running.values().stream().filter(j -> j.user.id().equals(start.user().id())).count();
    if (mine >= perUser) {
      start.replyTo().fail(BUSY_USER);
      return;
    }
    if (running.size() >= onServer) {
      start.replyTo().fail(BUSY_SERVER);
      return;
    }
    Job job = new Job(start.user(), start.layerName(), start.mode(), start.plan(), start.ended());
    running.put(job.id, job);
    LOG.info("Layer import {} by {}: the layer {} ({}) as {}, {} changes", job.id, job.user.id(), job.layerName, job.plan.layerId(),
        job.mode.json(), job.plan.requests().size());
    start.replyTo().reply(job.id);
    next(job, context);
  }

  private void next(Job job, HandlerContext<Msg> context) {
    List<ChangeRequest> all = job.plan.requests();
    if (job.applied >= all.size()) {
      finish(job, State.DONE, null);
      return;
    }
    List<ChangeRequest> batch = all.subList(job.applied, Math.min(all.size(), job.applied + BATCH));
    String id = job.id;
    context.<StoreMsg, ImportOutcome>ask(store, reply -> new StoreMsg.ImportBatch(batch, job.user, reply), BATCH_TIMEOUT,
        answer -> new Batched(id, answer));
  }

  private void batched(Batched batched, HandlerContext<Msg> context) {
    Job job = running.get(batched.jobId());
    if (job == null) {
      return;
    }
    switch (batched.answer()) {
      case Answer.Ok<ImportOutcome> ok -> {
        job.applied += ok.value().applied();
        var rejection = ok.value().rejection();
        if (rejection != null) {
          finish(job, State.FAILED, "the store refused a change (" + rejection.code() + "): " + rejection.message());
        } else {
          next(job, context);
        }
      }
      case Answer.Failed<ImportOutcome> failed -> finish(job, State.FAILED, "the store did not take the changes: " + failed.reason());
      case Answer.TimedOut<ImportOutcome> timedOut -> finish(job, State.FAILED, "the store did not answer in time");
    }
  }

  private void finish(Job job, State state, @Nullable String message) {
    job.state = state;
    job.message = message;
    running.remove(job.id);
    job.ended.run();
    finished.addFirst(job);
    while (finished.size() > KEPT) {
      finished.removeLast();
    }
    if (state == State.DONE) {
      LOG.info("Layer import {} by {} done: {} changes ({} created, {} updated, {} deleted)", job.id, job.user.id(), job.applied,
          job.plan.created(), job.plan.updated(), job.plan.deleted());
    } else {
      // With the ids kept, importing again completes it (ADR-0074 point 6); a copy's ids are new each time.
      LOG.warn("Layer import {} by {} ({}) stopped after {} of {} changes: {}", job.id, job.user.id(), job.mode.json(), job.applied,
          job.plan.requests().size(), message);
    }
  }

  private List<JobStatus> status(String jobId, String userId) {
    Job job = running.get(jobId);
    if (job == null) {
      job = finished.stream().filter(j -> j.id.equals(jobId)).findFirst().orElse(null);
    }
    return job == null || !job.user.id().equals(userId) ? List.of() : List.of(job.status());
  }
}

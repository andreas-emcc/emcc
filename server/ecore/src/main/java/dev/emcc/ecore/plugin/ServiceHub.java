package dev.emcc.ecore.plugin;

import dev.emcc.ecore.runtime.Cancellable;
import dev.emcc.ecore.runtime.Owner;
import dev.emcc.ecore.runtime.RuntimeListener;
import dev.emcc.ecore.runtime.SendOutcome;
import dev.emcc.ecore.runtime.WorkerHandle;
import dev.emcc.ecore.runtime.WorkerInfo;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.json.JsonObject;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Server services between plugins (SDK 1.14.0, CR-0067 part 5, ADR-0071): the routing of every
 * plugin's {@code serve}, {@code ask} and {@code watch}, with the checks, the deadlines and the
 * failures, and the Monitor's counts. One per plugin host.
 *
 * <p><b>The types</b> mirror the SDK's {@code dev.emcc.sdk.service} (CR-0067 parts 2 and 3) one to one:
 * {@link Data}, {@link Call}, {@link Reply}, {@link Result}, {@link Failure} and {@link State}.
 * {@code PluginContext.services()} maps them once the SDK gives its own.
 *
 * <p><b>Threads.</b> {@code serve}, {@code ask} and {@code watch} run in the calling plugin's worker; a
 * call's {@code toMessage} runs in the provider's worker when the call is taken from its mailbox, never
 * in the asker's; a result's and a state's in the asker's worker. The provider's {@code reply} and
 * {@code fail} run in whatever worker holds the call. The deadlines run on the runtime's scheduler.
 *
 * <p><b>Locks</b> (rule C4): {@link #lock} guards the routing table and is a leaf lock. It is never
 * held while plugin code runs, a message is delivered, a timer is set or an answer is checked; so
 * no lock is held across a call. Each service's {@link Stats} has its own leaf lock.
 */
public final class ServiceHub implements RuntimeListener {

  private static final Logger LOG = LoggerFactory.getLogger(ServiceHub.class);

  /** The answer times kept per service, for the median and the 95th percentile. */
  static final int TIMES_KEPT = 256;
  /** How often at most an invalid answer of one service reaches its provider's log. */
  static final Duration INVALID_LOG_EVERY = Duration.ofMinutes(1);

  /** ADR-0071 point 7's reasons, in its order (the SDK's {@code ServiceFailure}). */
  enum Failure { NO_PROVIDER, STOPPED, TIMEOUT, BUSY, INVALID_REQUEST, INVALID_ANSWER, NOT_DECLARED, VERSION, REFUSED }

  /** A request or an answer: its JSON and the bytes beside it (the SDK's {@code ServiceData}). */
  record Data(JsonObject json, Bytes bytes) {
    Data {
      Objects.requireNonNull(json, "json");
      Objects.requireNonNull(bytes, "bytes");
    }

    static Data of(JsonObject json) {
      return new Data(json, Bytes.empty());
    }
  }

  /** How the provider answers a call (the SDK's {@code ReplyTo<ServiceData>}): the first answer counts. */
  interface Reply {
    /** The ask's number, unique in the hub: the SDK's {@code ReplyTo.id()}. */
    long id();

    void reply(Data answer);

    void fail(String reason);
  }

  /** What the provider's worker gets (the SDK's {@code ServiceCall}); {@code asker} carries no user. */
  record Call(String service, String asker, Data request, Instant deadline, Reply reply) {}

  /** What the asker gets, exactly once (the SDK's {@code ServiceResult}). */
  sealed interface Result {
    record Answered(Data answer) implements Result {}

    record Failed(Failure reason, String detail) implements Result {}
  }

  /** A service's state as an asker sees it (the SDK's {@code ServiceState}). */
  sealed interface State {
    record Up(String service, String version) implements State {}

    /** {@code reason} is {@link Failure#NO_PROVIDER}, {@link Failure#VERSION} or {@link Failure#NOT_DECLARED}. */
    record Down(String service, Failure reason, String detail) implements State {}
  }

  /** An installed provider: its plugin and its declaration. */
  private record Provider(String plugin, ServerServices.Provided declaration) {}

  private final WorkerRuntime runtime;
  private final Clock clock;
  private final ReentrantLock lock = new ReentrantLock();
  private final AtomicLong ids = new AtomicLong();

  /** Every readable manifest's declaration, by plugin id; fixed by {@link #fix} at the start. */
  private volatile Map<String, ServerServices> declarations = Map.of();
  /** The installed providers, by service id; fixed by {@link #fix}. */
  private volatile Map<String, Provider> installed = Map.of();

  // Guarded by lock.
  private final Map<String, Serving> serving = new HashMap<>();
  private final Map<String, Integer> outstanding = new HashMap<>(); // "asker service" -> asks not ended
  private final Map<String, List<Pending<?>>> asksOf = new HashMap<>(); // asker plugin -> its asks not ended

  private final Map<String, List<Watch<?>>> watches = new java.util.concurrent.ConcurrentHashMap<>();
  private final Map<String, Stats> stats = new java.util.concurrent.ConcurrentHashMap<>();

  ServiceHub(WorkerRuntime runtime, Clock clock) {
    this.runtime = Objects.requireNonNull(runtime, "runtime");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * Fixes the declarations at the start: every readable manifest, those left out included (their
   * services are installed but not running). A provider's service id comes once, since it starts
   * with its plugin's id.
   */
  void fix(List<PluginManifest> manifests) {
    Map<String, ServerServices> byPlugin = new LinkedHashMap<>();
    Map<String, Provider> providers = new TreeMap<>();
    for (PluginManifest m : manifests) {
      byPlugin.put(m.id(), m.serverServices());
      m.serverServices().provides().forEach(p -> providers.put(p.id(), new Provider(m.id(), p)));
    }
    declarations = Map.copyOf(byPlugin);
    installed = Map.copyOf(providers);
    providers.keySet().forEach(id -> stats.computeIfAbsent(id, k -> new Stats()));
    byPlugin.values().forEach(s -> s.uses().forEach(u -> stats.computeIfAbsent(u.service(), k -> new Stats())));
  }

  // ---- serve ---------------------------------------------------------------------------------

  /**
   * Serves {@code plugin}'s declared service {@code name} through {@code worker}: up from now on, until
   * the returned handle is cancelled, the plugin stops or the worker stops for good.
   *
   * @throws IllegalArgumentException if the plugin does not declare it, or serves it already
   */
  <M> Cancellable serve(String plugin, String name, WorkerHandle<M> worker, Function<Call, ? extends M> toMessage) {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(worker, "worker");
    Objects.requireNonNull(toMessage, "toMessage");
    ServerServices declared = declarations.getOrDefault(plugin, ServerServices.NONE);
    ServerServices.Provided provided = declared.provided(name).orElseThrow(() ->
        new IllegalArgumentException("the service " + name + " is not among " + plugin + "'s serverServices.provides"));
    Serving s = new Serving(plugin, provided, worker, toMessage);
    lock.lock();
    try {
      if (serving.containsKey(provided.id())) {
        throw new IllegalArgumentException("the service " + provided.id() + " is served already");
      }
      serving.put(provided.id(), s);
    } finally {
      lock.unlock();
    }
    LOG.info("Server service {} {} is up", provided.id(), provided.version());
    changed(provided.id());
    return () -> down(s, "the provider cancelled its service");
  }

  /** Takes {@code s} down if it is still the service's: its calls get {@code STOPPED}. */
  private void down(Serving s, String why) {
    List<Pending<?>> calls;
    lock.lock();
    try {
      if (serving.get(s.provided.id()) != s) {
        return;
      }
      serving.remove(s.provided.id());
      calls = new ArrayList<>(s.calls);
    } finally {
      lock.unlock();
    }
    LOG.info("Server service {} is down: {}", s.provided.id(), why);
    calls.forEach(p -> p.finish(new Result.Failed(Failure.STOPPED, why), true));
    changed(s.provided.id());
  }

  // ---- ask -----------------------------------------------------------------------------------

  /**
   * Asks {@code service} for {@code asker}: exactly one result reaches {@code target}, through
   * {@code toMessage} in its worker, always delivered. It counts among the asker's outstanding asks
   * (CR-0005) until then.
   *
   * @throws IllegalArgumentException for a service id that is not well formed, or a timeout outside
   *     {@link ServerServices#MIN_TIMEOUT} to {@link ServerServices#MAX_TIMEOUT}
   */
  <M> void ask(String asker, Owner owner, String service, Data request, Duration timeout, WorkerHandle<M> target,
      Function<Result, ? extends M> toMessage) {
    Objects.requireNonNull(service, "service");
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(timeout, "timeout");
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(toMessage, "toMessage");
    if (!ServerServices.ID.matcher(service).matches()) {
      throw new IllegalArgumentException("not a server service id (<plugin-id>.<name>): " + service);
    }
    if (timeout.compareTo(ServerServices.MIN_TIMEOUT) < 0 || timeout.compareTo(ServerServices.MAX_TIMEOUT) > 0) {
      throw new IllegalArgumentException("a timeout is " + ServerServices.MIN_TIMEOUT + " to " + ServerServices.MAX_TIMEOUT + ": " + timeout);
    }
    Stats known = stats.get(service); // every installed or used id has its counts since fix(); others are NOT_DECLARED
    Stats st = known == null ? new Stats() : known;
    st.asked(clock.millis());
    State state = state(asker, service);
    if (state instanceof State.Down down) {
      failAtOnce(st, target, toMessage, down.reason(), down.detail());
      return;
    }
    ServerServices.Provided provided = Objects.requireNonNull(installed.get(service)).declaration();
    String invalid = problem(provided.requestSchema(), request, provided.requestBytes(), "request");
    if (invalid != null) {
      failAtOnce(st, target, toMessage, Failure.INVALID_REQUEST, invalid);
      return;
    }
    String key = asker + " " + service;
    Serving s;
    boolean overCap = false;
    lock.lock();
    try {
      s = serving.get(service);
      if (s != null) {
        overCap = outstanding.getOrDefault(key, 0) >= ServerServices.MAX_OUTSTANDING;
        if (!overCap) {
          outstanding.merge(key, 1, Integer::sum);
        }
      }
    } finally {
      lock.unlock();
    }
    if (s == null) {
      failAtOnce(st, target, toMessage, Failure.NO_PROVIDER, "not running");
      return;
    }
    if (overCap) {
      failAtOnce(st, target, toMessage, Failure.BUSY,
          ServerServices.MAX_OUTSTANDING + " asks to " + service + " are outstanding already");
      return;
    }
    if (!owner.acquireAsk()) {
      releaseSlot(key);
      failAtOnce(st, target, toMessage, Failure.BUSY, "the plugin's cap of outstanding asks is reached");
      return;
    }
    // ECore's clock (system UTC in production), as EndpointRequest.deadline(); the TIMEOUT timer runs on the runtime's
    // time, which is the same in production and a ManualTime in the tests
    Instant deadline = clock.instant().plus(timeout);
    Pending<M> p = new Pending<>(ids.incrementAndGet(), asker, owner, key, s, request, deadline, st, target, toMessage);
    lock.lock();
    try {
      if (serving.get(service) == s) {
        s.calls.add(p);
        asksOf.computeIfAbsent(asker, k -> new ArrayList<>()).add(p);
        p.registered = true;
      }
    } finally {
      lock.unlock();
    }
    if (!p.registered) { // taken down meanwhile
      p.finish(new Result.Failed(Failure.NO_PROVIDER, "not running"), true);
      return;
    }
    Cancellable timer = runtime.schedule(timeout,
        () -> p.finish(new Result.Failed(Failure.TIMEOUT, "no answer within " + timeout.toMillis() + " ms"), true));
    p.timer = timer;
    if (p.done.get()) { // taken down between the registration and the timer: STOPPED was sent
      timer.cancel();
      return;
    }
    deliver(p);
  }

  private <M> void deliver(Pending<M> p) {
    Serving s = p.serving;
    if (p.done.get()) {
      return; // ended meanwhile (taken down, or a very short timeout): the provider never gets a dead call
    }
    Call call = new Call(s.provided.id(), p.asker, p.request, p.deadline, p);
    SendOutcome outcome = runtime.deliver(s.worker, () -> {
      p.handedOver = true;
      return s.make(call); // a call that ended while it waited still arrives; its deadline tells, and its answer counts as late
    }, null, () -> p.finish(dropped(s), true));
    switch (outcome) {
      case ACCEPTED -> {}
      case DROPPED -> p.finish(new Result.Failed(Failure.BUSY, "the provider's mailbox is full"), true);
      case CLOSED -> {
        p.finish(new Result.Failed(Failure.NO_PROVIDER, "not running"), true);
        down(s, "its worker has stopped");
      }
    }
  }

  /** A call the mailbox dropped: {@code BUSY}, or {@code STOPPED} when the service is no longer {@code s} (dropped at its stop). */
  private Result dropped(Serving s) {
    lock.lock();
    try {
      if (serving.get(s.provided.id()) != s) {
        return new Result.Failed(Failure.STOPPED, "the provider stopped");
      }
    } finally {
      lock.unlock();
    }
    return new Result.Failed(Failure.BUSY, "the provider's mailbox dropped the call");
  }

  private <M> void failAtOnce(Stats st, WorkerHandle<M> target, Function<Result, ? extends M> toMessage, Failure reason, String detail) {
    st.failed(reason);
    Result r = new Result.Failed(reason, detail);
    runtime.deliverAlways(target, () -> toMessage.apply(r));
  }

  private void releaseSlot(String key) {
    lock.lock();
    try {
      outstanding.computeIfPresent(key, (k, n) -> n <= 1 ? null : n - 1);
    } finally {
      lock.unlock();
    }
  }

  /**
   * The first problem of {@code data} as a request or answer of a service, or null: its JSON over
   * {@link ServerServices#MAX_JSON_BYTES}, its bytes over {@code maxBytes}, then the schema, as
   * "{@code <JSON pointer>: <problem>}". Run outside any lock.
   */
  static @Nullable String problem(PayloadSchema schema, Data data, int maxBytes, String what) {
    tools.jackson.databind.JsonNode node = PayloadSchema.toNode(data.json());
    int size = node.toString().getBytes(StandardCharsets.UTF_8).length;
    if (size > ServerServices.MAX_JSON_BYTES) {
      return "the " + what + "'s JSON is " + size + " bytes, at most " + ServerServices.MAX_JSON_BYTES;
    }
    if (data.bytes().size() > maxBytes) {
      return "the " + what + " carries " + data.bytes().size() + " bytes, at most " + maxBytes;
    }
    return schema.problem(node);
  }

  // ---- watch ---------------------------------------------------------------------------------

  /** Delivers {@code service}'s state to {@code target} at once, then each change, until cancelled; the newest only. */
  <M> Cancellable watch(String asker, String service, WorkerHandle<M> target, Function<State, ? extends M> toMessage) {
    Objects.requireNonNull(service, "service");
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(toMessage, "toMessage");
    if (!ServerServices.ID.matcher(service).matches()) {
      throw new IllegalArgumentException("not a server service id (<plugin-id>.<name>): " + service);
    }
    Watch<M> w = new Watch<>(asker, service, target, toMessage);
    watches.computeIfAbsent(service, k -> new CopyOnWriteArrayList<>()).add(w);
    w.changed();
    return () -> {
      w.cancelled = true;
      List<Watch<?>> list = watches.get(service);
      if (list != null) {
        list.remove(w);
      }
    };
  }

  private void changed(String service) {
    List<Watch<?>> list = watches.get(service);
    if (list != null) {
      list.forEach(Watch::changed);
    }
  }

  /** {@code service}'s state as {@code asker} sees it now. */
  State state(String asker, String service) {
    ServerServices.Used use = declarations.getOrDefault(asker, ServerServices.NONE).use(service).orElse(null);
    if (use == null) {
      return new State.Down(service, Failure.NOT_DECLARED, "not declared in serverServices.uses");
    }
    Provider provider = installed.get(service);
    if (provider == null) {
      return new State.Down(service, Failure.NO_PROVIDER, "not installed");
    }
    String version = provider.declaration().version();
    if (!SdkVersions.compatible(use.version(), version)) {
      return new State.Down(service, Failure.VERSION, "version " + version + " outside " + use.version());
    }
    lock.lock();
    try {
      if (!serving.containsKey(service)) {
        return new State.Down(service, Failure.NO_PROVIDER, "not running");
      }
    } finally {
      lock.unlock();
    }
    return new State.Up(service, version);
  }

  /** The plugin's unmet uses, as its status names them: {@code <service>: <why>}, in its manifest's order. */
  List<String> unmet(String plugin) {
    List<String> lines = new ArrayList<>();
    for (ServerServices.Used use : declarations.getOrDefault(plugin, ServerServices.NONE).uses()) {
      if (state(plugin, use.service()) instanceof State.Down d) {
        lines.add(use.service() + ": " + d.detail());
      }
    }
    return lines;
  }

  // ---- stops ---------------------------------------------------------------------------------

  /**
   * The plugin stops: its services go down (their calls get {@code STOPPED}), its watches end, and its
   * own asks end without a result (nobody is left to get it). Called before its workers stop.
   */
  void release(String plugin) {
    List<Serving> its = new ArrayList<>();
    List<Pending<?>> asks;
    lock.lock();
    try {
      serving.values().stream().filter(s -> s.plugin.equals(plugin)).forEach(its::add);
      asks = asksOf.getOrDefault(plugin, List.of());
      asks = new ArrayList<>(asks);
    } finally {
      lock.unlock();
    }
    its.forEach(s -> down(s, "the provider stopped"));
    asks.forEach(p -> p.finish(new Result.Failed(Failure.STOPPED, "the asker stopped"), false));
    watches.values().forEach(list -> list.removeIf(w -> {
      if (w.asker.equals(plugin)) {
        w.cancelled = true;
        return true;
      }
      return false;
    }));
  }

  /** SQ2 A: a provider's worker restarted; the calls its old handler held get {@code STOPPED} at once, the service stays up. */
  @Override
  public void workerRestarted(WorkerInfo worker, long restarts) {
    List<Pending<?>> held = new ArrayList<>();
    lock.lock();
    try {
      for (Serving s : serving.values()) {
        if (s.worker.id().equals(worker.id())) {
          s.calls.stream().filter(p -> p.handedOver).forEach(held::add);
        }
      }
    } finally {
      lock.unlock();
    }
    held.forEach(p -> p.finish(new Result.Failed(Failure.STOPPED, "the provider's worker restarted"), true));
  }

  /** The provider's worker could not be restarted and is closed: its services are down. */
  @Override
  public void workerFailed(WorkerInfo worker, Throwable error) {
    List<Serving> its = new ArrayList<>();
    lock.lock();
    try {
      serving.values().stream().filter(s -> s.worker.id().equals(worker.id())).forEach(its::add);
    } finally {
      lock.unlock();
    }
    its.forEach(s -> down(s, "its worker has stopped"));
  }

  // ---- the Monitor ---------------------------------------------------------------------------

  /**
   * A service as the Monitor shows it (ADR-0071 point 9).
   *
   * @param provider the providing plugin, or null when none is installed
   * @param version its declared version, or null
   * @param title its declared title, or null
   * @param up whether it is served now
   * @param askers the plugins that declare a use of it, in id order
   * @param asksLastMinute asks in the last 60 seconds
   * @param failures failures since the start, by reason, only those that happened
   * @param late answers and refusals that came after the call had ended
   * @param medianMillis the median answer time over the last {@link #TIMES_KEPT} answers, or null
   * @param p95Millis their 95th percentile, or null
   */
  public record ServiceStatus(String id, @Nullable String provider, @Nullable String version, @Nullable String title, boolean up,
      List<Asker> askers, long asksLastMinute, Map<String, Long> failures, long late, @Nullable Double medianMillis,
      @Nullable Double p95Millis) {
    public ServiceStatus {
      askers = List.copyOf(askers);
      failures = Map.copyOf(failures);
    }
  }

  /** An asker of a service: its range, why it uses it (the manifest's words), and what is unmet, or null. */
  public record Asker(String plugin, String range, String reason, @Nullable String unmet) {}

  /** Every service that is installed or used, by id. */
  List<ServiceStatus> statuses() {
    Set<String> ids = new TreeSet<>(installed.keySet());
    declarations.values().forEach(s -> s.uses().forEach(u -> ids.add(u.service())));
    Set<String> up;
    lock.lock();
    try {
      up = Set.copyOf(serving.keySet());
    } finally {
      lock.unlock();
    }
    long now = clock.millis();
    List<ServiceStatus> all = new ArrayList<>();
    for (String id : ids) {
      Provider p = installed.get(id);
      List<Asker> askers = new ArrayList<>();
      new TreeMap<>(declarations).forEach((plugin, s) -> s.use(id).ifPresent(u -> {
        State state = state(plugin, id);
        askers.add(new Asker(plugin, u.version(), u.reason(), state instanceof State.Down d ? d.detail() : null));
      }));
      Stats.Read r = stats.getOrDefault(id, new Stats()).read(now);
      all.add(new ServiceStatus(id, p == null ? null : p.plugin(), p == null ? null : p.declaration().version(),
          p == null ? null : p.declaration().title(), up.contains(id), askers, r.asksLastMinute(), r.failures(), r.late(),
          r.median(), r.p95()));
    }
    return all;
  }

  // ---- the parts -----------------------------------------------------------------------------

  /** One {@code serve}: the provider's worker and its {@code toMessage}, and the calls handed to it that have not ended. */
  private static final class Serving {
    final String plugin;
    final ServerServices.Provided provided;
    final WorkerHandle<?> worker;
    final Function<Call, ?> toMessage;
    final List<Pending<?>> calls = new ArrayList<>(); // guarded by the hub's lock

    Serving(String plugin, ServerServices.Provided provided, WorkerHandle<?> worker, Function<Call, ?> toMessage) {
      this.plugin = plugin;
      this.provided = provided;
      this.worker = worker;
      this.toMessage = toMessage;
    }

    @SuppressWarnings("unchecked")
    <M> M make(Call call) {
      return (M) toMessage.apply(call); // plugin code, in the provider's worker
    }
  }

  /** One ask: ends exactly once, by the answer, a failure or the deadline. */
  private final class Pending<M> implements Reply {
    final long id;
    final String asker;
    final Owner owner;
    final String key;
    final Serving serving;
    final Data request;
    final Instant deadline;
    final Stats stats;
    final WorkerHandle<M> target;
    final Function<Result, ? extends M> toMessage;
    final long startedNanos;
    final AtomicBoolean done = new AtomicBoolean();
    volatile boolean handedOver;
    volatile boolean registered;
    volatile @Nullable Cancellable timer;

    Pending(long id, String asker, Owner owner, String key, Serving serving, Data request, Instant deadline, Stats stats,
        WorkerHandle<M> target, Function<Result, ? extends M> toMessage) {
      this.id = id;
      this.asker = asker;
      this.owner = owner;
      this.key = key;
      this.serving = serving;
      this.request = request;
      this.deadline = deadline;
      this.stats = stats;
      this.target = target;
      this.toMessage = toMessage;
      this.startedNanos = runtime.nanoTime();
    }

    /** Ends the ask with {@code result}, delivered when {@code deliver}; false if it had ended already. */
    boolean finish(Result result, boolean deliver) {
      if (!done.compareAndSet(false, true)) {
        return false;
      }
      Cancellable t = timer;
      if (t != null) {
        t.cancel();
      }
      lock.lock();
      try {
        serving.calls.remove(this);
        List<Pending<?>> mine = asksOf.get(asker);
        if (mine != null) {
          mine.remove(this);
          if (mine.isEmpty()) {
            asksOf.remove(asker);
          }
        }
        outstanding.computeIfPresent(key, (k, n) -> n <= 1 ? null : n - 1);
      } finally {
        lock.unlock();
      }
      owner.releaseAsk();
      if (deliver) {
        switch (result) {
          case Result.Answered a -> stats.answered(runtime.nanoTime() - startedNanos);
          case Result.Failed f -> stats.failed(f.reason());
        }
        runtime.deliverAlways(target, () -> toMessage.apply(result));
      }
      return true;
    }

    @Override
    public long id() {
      return id;
    }

    @Override
    public void reply(Data answer) {
      Objects.requireNonNull(answer, "answer");
      if (done.get()) {
        stats.late();
        return;
      }
      ServerServices.Provided provided = serving.provided;
      String invalid = problem(provided.answerSchema(), answer, provided.answerBytes(), "answer");
      Result result = invalid == null ? new Result.Answered(answer) : new Result.Failed(Failure.INVALID_ANSWER, invalid);
      if (!finish(result, true)) {
        stats.late();
      } else if (invalid != null && stats.mayLogInvalid(clock.millis())) {
        LOG.warn("Plugin {}: an answer of its server service {} to {} is invalid: {}", serving.plugin, provided.id(), asker, invalid);
      }
    }

    @Override
    public void fail(String reason) {
      Objects.requireNonNull(reason, "reason");
      String cut = dev.emcc.sdk.service.Services.cut(reason); // at most 256, never inside a surrogate pair
      if (!finish(new Result.Failed(Failure.REFUSED, cut), true)) {
        stats.late();
      }
    }

    @Override
    public String toString() {
      return "ask " + id + " from " + asker + " to " + serving.provided.id();
    }
  }

  /** One {@code watch}: at most one message waits, and it carries the state current when it is handled. */
  private final class Watch<M> {
    final String asker;
    final String service;
    final WorkerHandle<M> target;
    final Function<State, ? extends M> toMessage;
    final AtomicBoolean waiting = new AtomicBoolean();
    volatile boolean cancelled;

    Watch(String asker, String service, WorkerHandle<M> target, Function<State, ? extends M> toMessage) {
      this.asker = asker;
      this.service = service;
      this.target = target;
      this.toMessage = toMessage;
    }

    void changed() {
      if (!cancelled && waiting.compareAndSet(false, true)) {
        boolean queued = runtime.deliverAlways(target, () -> {
          waiting.set(false); // a change from now on queues another message
          return toMessage.apply(state(asker, service));
        });
        if (!queued) {
          waiting.set(false); // the worker has stopped
        }
      }
    }
  }

  /** A service's counts for the Monitor; its own leaf lock. */
  private static final class Stats {
    private final long[] asksPerSecond = new long[60];
    private final long[] secondOf = new long[60];
    private final EnumMap<Failure, Long> failures = new EnumMap<>(Failure.class);
    private final long[] times = new long[TIMES_KEPT];
    private int timesCount;
    private int timesNext;
    private long late;
    private long lastInvalidLog = Long.MIN_VALUE;

    record Read(long asksLastMinute, Map<String, Long> failures, long late, @Nullable Double median, @Nullable Double p95) {}

    synchronized void asked(long nowMillis) {
      long second = Math.floorDiv(nowMillis, 1000);
      int i = (int) Math.floorMod(second, 60);
      if (secondOf[i] != second) {
        secondOf[i] = second;
        asksPerSecond[i] = 0;
      }
      asksPerSecond[i]++;
    }

    synchronized void failed(Failure reason) {
      failures.merge(reason, 1L, Long::sum);
    }

    synchronized void answered(long nanos) {
      times[timesNext] = nanos;
      timesNext = (timesNext + 1) % TIMES_KEPT;
      timesCount = Math.min(timesCount + 1, TIMES_KEPT);
    }

    synchronized void late() {
      late++;
    }

    synchronized boolean mayLogInvalid(long nowMillis) {
      if (lastInvalidLog != Long.MIN_VALUE && nowMillis - lastInvalidLog < INVALID_LOG_EVERY.toMillis()) {
        return false;
      }
      lastInvalidLog = nowMillis;
      return true;
    }

    synchronized Read read(long nowMillis) {
      long second = Math.floorDiv(nowMillis, 1000);
      long asks = 0;
      for (int i = 0; i < 60; i++) {
        if (second - secondOf[i] < 60 && secondOf[i] <= second) {
          asks += asksPerSecond[i];
        }
      }
      Map<String, Long> named = new LinkedHashMap<>();
      failures.forEach((reason, n) -> named.put(reason.name(), n));
      Double median = null;
      Double p95 = null;
      if (timesCount > 0) {
        long[] sorted = Arrays.copyOf(times, timesCount);
        Arrays.sort(sorted);
        median = percentile(sorted, 50) / 1e6;
        p95 = percentile(sorted, 95) / 1e6;
      }
      return new Read(asks, named, late, median, p95);
    }

    /** The nearest-rank percentile of sorted values. */
    private static long percentile(long[] sorted, int pct) {
      int rank = (int) Math.ceil(pct / 100.0 * sorted.length);
      return sorted[Math.max(0, rank - 1)];
    }
  }
}

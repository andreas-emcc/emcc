package dev.emcc.sdk.testkit;

import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.service.ServiceCall;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.ServiceFailure;
import dev.emcc.sdk.service.ServiceResult;
import dev.emcc.sdk.service.ServiceState;
import dev.emcc.sdk.service.Services;
import dev.emcc.sdk.worker.HandleId;
import dev.emcc.sdk.worker.ReplyTo;
import dev.emcc.sdk.worker.SendResult;
import dev.emcc.sdk.worker.WorkerRef;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.14.0 (CR-0067 part 4; ADR-0071 point 10): the test kit's server services, which {@link
 * FakePluginContext#services()} gives. It runs the same checks as ECore and gives every failure of
 * {@link ServiceFailure}, in virtual time.
 *
 * <p><b>The plugin's own declaration</b> comes from {@link
 * FakePluginContext.Builder#serverServices}, its manifest's {@code serverServices}, read from its
 * own {@code plugin.json} as ECore reads it:
 *
 * <pre>{@code
 * JsonObject manifest = (JsonObject) TestJson.parse(Files.readString(Path.of("../plugin.json")));
 * FakePluginContext ctx = FakePluginContext.builder("fmv").serverServices(manifest.getObject("serverServices")).build();
 * }</pre>
 *
 * <p><b>The asker's side</b> (the plugin under test asks another plugin's service):
 *
 * <pre>{@code
 * ServiceContract heights = ServiceContract.read(Path.of("../../terrain/plugin.json"), "heights");
 * ctx.services().provider("terrain.heights", "1.0.0", heights.declaration());   // or none: NO_PROVIDER
 * ctx.runUntilIdle();                                                          // the plugin asks
 * FakeServices.Call call = ctx.services().calls("terrain.heights").getFirst();
 * call.answer(new ServiceData(header, Bytes.of(posts)));                       // or refuse("…"), or let it time out
 * ctx.runUntilIdle();                                                          // the plugin gets its result
 * ctx.services().stop("terrain.heights");                                      // STOPPED, and watch's Down
 * }</pre>
 *
 * <p><b>The provider's side</b> (the plugin under test serves; the test asks as another plugin
 * would, as the asker {@link #TEST_ASKER}):
 *
 * <pre>{@code
 * FakeServices.Asked asked = ctx.services().ask("terrain.heights", ServiceData.of(box), Duration.ofSeconds(2));
 * ctx.runUntilIdle();
 * assertThat(asked.result()).isInstanceOf(ServiceResult.Answered.class);
 * }</pre>
 *
 * <p><b>The checks</b>, at once and in this order (ECore's order is its own): {@code NOT_DECLARED},
 * {@code NO_PROVIDER}, {@code VERSION} (with {@link SdkVersionRange}), {@code INVALID_REQUEST},
 * {@code BUSY} at {@link Services#MAX_OUTSTANDING} and at the plugin's cap of outstanding asks.
 * Then {@code TIMEOUT} at the deadline, {@code STOPPED} when the provider stops, and {@code
 * REFUSED} and {@code INVALID_ANSWER} when it answers. Requests and answers are checked with {@link
 * ServiceContract}, {@link PayloadCheck}'s subset of JSON Schema (owner SQ1 A); ECore checks the
 * whole schema. <b>Left to ECore:</b> the load checks of model rule 25 across plugins, the start
 * order and the cycle check.
 *
 * <p>The fake runs a provider's {@code toMessage} when the call is made, so that the worker's
 * mailbox sees the message as ECore's does (a {@code COALESCE_BY_KEY} mailbox replaces by its key).
 */
public final class FakeServices implements Services {

  /** The id the test asks as, in {@link ServiceCall#asker()}, when it asks the plugin's own services. */
  public static final String TEST_ASKER = "test";

  private static final Duration LOG_EVERY = Duration.ofMinutes(1);

  private final FakePluginContext ctx;
  private final String pluginId;
  private final Map<String, ServiceContract> own = new LinkedHashMap<>();
  private final Map<String, String> uses = new LinkedHashMap<>();
  private final Map<String, Served<?>> served = new LinkedHashMap<>();
  private final Map<String, Provider> providers = new LinkedHashMap<>();
  private final List<Watch<?>> watches = new ArrayList<>();
  private final Map<String, Integer> outstanding = new HashMap<>();
  private final Map<String, Duration> lastInvalidLog = new HashMap<>();
  private final Map<String, Integer> invalidAnswers = new HashMap<>();
  private final Map<String, Integer> lateAnswers = new HashMap<>();

  FakeServices(FakePluginContext ctx, String pluginId, JsonObject serverServices) {
    this.ctx = ctx;
    this.pluginId = pluginId;
    for (JsonObject entry : ServiceContract.provides(serverServices)) {
      ServiceContract contract = ServiceContract.of(pluginId, entry);
      if (own.put(contract.name(), contract) != null) {
        throw new IllegalArgumentException("serverServices.provides names " + contract.name() + " twice (model rule 25)");
      }
    }
    if (own.size() > Services.MAX_PROVIDED) {
      throw new IllegalArgumentException("serverServices.provides has more than " + Services.MAX_PROVIDED + " services");
    }
    for (JsonObject entry : ServiceContract.uses(serverServices)) {
      String service = Services.checkId(text(entry, "service"));
      String range = text(entry, "version");
      SdkVersionRange.accepts(range, "0.0.0"); // throws for a malformed range
      if (service.substring(0, service.indexOf('.')).equals(pluginId)) {
        throw new IllegalArgumentException("serverServices.uses names the plugin's own service " + service + " (model rule 25)");
      }
      if (uses.put(service, range) != null) {
        throw new IllegalArgumentException("serverServices.uses names " + service + " twice (model rule 25)");
      }
    }
    if (uses.size() > Services.MAX_USED) {
      throw new IllegalArgumentException("serverServices.uses has more than " + Services.MAX_USED + " services");
    }
  }

  private static String text(JsonObject o, String key) {
    if (o.get(key) instanceof JsonString s) {
      return s.value();
    }
    throw new IllegalArgumentException("a serverServices.uses entry without " + key);
  }

  // ---------------------------------------------------------------- Services: the provider's calls

  @Override
  public <M extends Message> Cancellable serve(String name, WorkerRef<M> worker, Function<ServiceCall, ? extends M> toMessage) {
    Objects.requireNonNull(worker, "worker");
    Objects.requireNonNull(toMessage, "toMessage");
    ServiceContract contract = own.get(name);
    if (contract == null) {
      throw new IllegalArgumentException(name + " is not in the plugin's serverServices.provides");
    }
    if (served.containsKey(name)) {
      throw new IllegalArgumentException(name + " is served already");
    }
    if (ctx.workerStopped(worker)) {
      throw new IllegalArgumentException("the worker " + worker.name() + " has stopped");
    }
    Served<M> s = new Served<>(contract, worker, toMessage);
    served.put(name, s);
    return () -> takeDown(s, "the provider cancelled its serve");
  }

  // ---------------------------------------------------------------- Services: the asker's calls

  @Override
  public <M extends Message> void ask(String service, ServiceData request, Duration timeout, WorkerRef<M> target, Function<ServiceResult, ? extends M> toMessage) {
    Services.checkId(service);
    Services.checkTimeout(timeout);
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(toMessage, "toMessage");
    ServiceResult.Failed atOnce = failsAtOnce(service, request);
    if (atOnce != null) {
      ctx.deliverAlways(target, () -> toMessage.apply(atOnce));
      return;
    }
    if (!ctx.takeAsk()) {
      ServiceResult.Failed busy = new ServiceResult.Failed(ServiceFailure.BUSY, FakePluginContext.TOO_MANY_ASKS);
      ctx.deliverAlways(target, () -> toMessage.apply(busy));
      return;
    }
    Provider provider = Objects.requireNonNull(providers.get(service));
    outstanding.merge(service, 1, Integer::sum);
    Call call = new Call(provider, request, ctx.clock().plus(timeout), result -> {
      ctx.returnAsk();
      outstanding.merge(service, -1, Integer::sum);
      ctx.deliverAlways(target, () -> toMessage.apply(result));
    });
    provider.calls.add(call);
    ctx.after(timeout, () -> call.finish(new ServiceResult.Failed(ServiceFailure.TIMEOUT, "no answer within " + timeout)));
  }

  private ServiceResult.@Nullable Failed failsAtOnce(String service, ServiceData request) {
    ServiceState state = stateOf(service);
    if (state instanceof ServiceState.Down down) {
      return new ServiceResult.Failed(down.reason(), down.detail());
    }
    Provider provider = Objects.requireNonNull(providers.get(service));
    String problem = provider.contract.requestProblem(request);
    if (problem != null) {
      return new ServiceResult.Failed(ServiceFailure.INVALID_REQUEST, problem);
    }
    if (outstanding.getOrDefault(service, 0) >= Services.MAX_OUTSTANDING) {
      return new ServiceResult.Failed(ServiceFailure.BUSY, Services.MAX_OUTSTANDING + " asks outstanding to " + service);
    }
    return null;
  }

  @Override
  public <M extends Message> Cancellable watch(String service, WorkerRef<M> target, Function<ServiceState, ? extends M> toMessage) {
    Services.checkId(service);
    Watch<M> w = new Watch<>(service, target, toMessage);
    watches.add(w);
    w.push(stateOf(service));
    return () -> {
      w.cancelled = true;
      watches.remove(w);
    };
  }

  /** The state an asker of this plugin sees of {@code service}, with the asker's status words. */
  private ServiceState stateOf(String service) {
    String range = uses.get(service);
    if (range == null) {
      return new ServiceState.Down(service, ServiceFailure.NOT_DECLARED, "not declared in serverServices.uses");
    }
    Provider provider = providers.get(service);
    if (provider == null) {
      return new ServiceState.Down(service, ServiceFailure.NO_PROVIDER, "not installed");
    }
    if (!SdkVersionRange.accepts(range, provider.version)) {
      return new ServiceState.Down(service, ServiceFailure.VERSION, "version " + provider.version + " outside " + range);
    }
    if (!provider.up) {
      return new ServiceState.Down(service, ServiceFailure.NO_PROVIDER, "not running");
    }
    return new ServiceState.Up(service, provider.version);
  }

  private void changed(String service) {
    for (Watch<?> w : List.copyOf(watches)) {
      if (w.service.equals(service)) {
        w.push(stateOf(service));
      }
    }
  }

  // ---------------------------------------------------------------- test controls: other plugins' providers

  /**
   * Registers another plugin's provider of {@code service}, up and serving in {@code version}, with
   * its {@code provides} entry as {@code declaration} (e.g. {@link ServiceContract#declaration()}),
   * replacing one registered before. Watchers get its state.
   *
   * @throws IllegalArgumentException if {@code service} is the plugin's own, or {@code declaration}
   *     is not a well-formed entry whose name is {@code service}'s
   */
  public FakeServices provider(String service, String version, JsonObject declaration) {
    Services.checkId(service);
    Objects.requireNonNull(version, "version");
    String providerId = service.substring(0, service.indexOf('.'));
    if (providerId.equals(pluginId)) {
      throw new IllegalArgumentException(service + " is the plugin's own; serve it, and ask it with ask(service, request, timeout)");
    }
    ServiceContract contract = ServiceContract.of(providerId, declaration);
    if (!contract.id().equals(service)) {
      throw new IllegalArgumentException("the declaration is of " + contract.id() + ", not " + service);
    }
    Provider old = providers.put(service, new Provider(contract, version));
    if (old != null) {
      old.stopAll("the provider was replaced");
    }
    changed(service);
    return this;
  }

  /** Stops {@code service}'s provider: its open calls get {@code STOPPED}, and it is down ("not running") until {@link #start}. */
  public void stop(String service) {
    Provider p = registered(service);
    p.up = false;
    p.stopAll("the provider stopped");
    changed(service);
  }

  /** Starts {@code service}'s stopped provider again. */
  public void start(String service) {
    registered(service).up = true;
    changed(service);
  }

  /** Removes {@code service}'s provider, as if its plugin were uninstalled: its open calls get {@code STOPPED}, and it is "not installed". */
  public void remove(String service) {
    Provider p = registered(service);
    providers.remove(service);
    p.stopAll("the provider was removed");
    changed(service);
  }

  /** Every call the plugin made to {@code service}'s registered provider, in order, answered or not. */
  public List<Call> calls(String service) {
    Provider p = providers.get(service);
    return p == null ? List.of() : List.copyOf(p.calls);
  }

  private Provider registered(String service) {
    Provider p = providers.get(service);
    if (p == null) {
      throw new IllegalArgumentException("no provider of " + service + " is registered");
    }
    return p;
  }

  // ---------------------------------------------------------------- test controls: the plugin's own services

  /**
   * Asks the plugin's own served {@code service} as another plugin would (as {@link #TEST_ASKER}),
   * with ECore's checks: {@code NO_PROVIDER} if the plugin does not serve it, {@code
   * INVALID_REQUEST}, {@code BUSY} at {@link Services#MAX_OUTSTANDING} or when the worker's mailbox
   * does not take the call, {@code TIMEOUT}, {@code STOPPED}, {@code REFUSED} and {@code
   * INVALID_ANSWER}. The handle's {@link Asked#result()} is set when the result is given: at once
   * for a check that fails at once, else once {@code ctx.runUntilIdle()} or {@code ctx.advance}
   * has let the provider answer or the deadline pass.
   */
  public Asked ask(String service, ServiceData request, Duration timeout) {
    Services.checkId(service);
    Services.checkTimeout(timeout);
    Objects.requireNonNull(request, "request");
    Asked asked = new Asked(service);
    String providerId = service.substring(0, service.indexOf('.'));
    String name = service.substring(service.indexOf('.') + 1);
    if (!providerId.equals(pluginId) || !own.containsKey(name)) {
      asked.finish(new ServiceResult.Failed(ServiceFailure.NO_PROVIDER, "not installed"));
      return asked;
    }
    Served<?> s = served.get(name);
    if (s == null) {
      asked.finish(new ServiceResult.Failed(ServiceFailure.NO_PROVIDER, "not running"));
      return asked;
    }
    String problem = s.contract.requestProblem(request);
    if (problem != null) {
      asked.finish(new ServiceResult.Failed(ServiceFailure.INVALID_REQUEST, problem));
      return asked;
    }
    if (s.open.size() >= Services.MAX_OUTSTANDING) {
      asked.finish(new ServiceResult.Failed(ServiceFailure.BUSY, Services.MAX_OUTSTANDING + " asks outstanding to " + service));
      return asked;
    }
    s.call(asked, request, timeout);
    return asked;
  }

  /** Whether the plugin serves its {@code name} now. */
  public boolean serving(String name) {
    return served.containsKey(name);
  }

  /** How many answers to the plugin's own {@code name} broke its schema or sizes, as the Monitor counts them. */
  public int invalidAnswers(String name) {
    return invalidAnswers.getOrDefault(name, 0);
  }

  /** How many answers to the plugin's own {@code name} came after the call had its result (late, or a second answer): dropped, and counted as slow. */
  public int lateAnswers(String name) {
    return lateAnswers.getOrDefault(name, 0);
  }

  // ---------------------------------------------------------------- the workers' lifecycle (from FakePluginContext)

  /** SQ2 A: a provider worker's restart gives the calls its old handler held {@code STOPPED} at once; the service stays up. */
  void workerRestarted(WorkerRef<?> worker) {
    for (Served<?> s : List.copyOf(served.values())) {
      if (s.worker.equals(worker)) {
        for (OwnCall c : List.copyOf(s.open)) {
          if (c.held) {
            c.finish(new ServiceResult.Failed(ServiceFailure.STOPPED, "the provider's worker restarted"));
          }
        }
      }
    }
  }

  /** A provider worker that stops for good takes its services down. */
  void workerStopped(WorkerRef<?> worker) {
    for (Served<?> s : List.copyOf(served.values())) {
      if (s.worker.equals(worker)) {
        takeDown(s, "the provider's worker stopped");
      }
    }
  }

  private void takeDown(Served<?> s, String why) {
    if (served.get(s.contract.name()) != s) {
      return; // cancelled already
    }
    served.remove(s.contract.name());
    for (OwnCall c : List.copyOf(s.open)) {
      c.finish(new ServiceResult.Failed(ServiceFailure.STOPPED, why));
    }
  }

  // ---------------------------------------------------------------- the handles

  /** One call of the plugin to another plugin's registered provider; the test answers, refuses or lets it time out. */
  public final class Call {
    private final Provider provider;
    private final ServiceData request;
    private final Instant deadline;
    private final Consumer<ServiceResult> deliver;
    private @Nullable ServiceResult result;

    private Call(Provider provider, ServiceData request, Instant deadline, Consumer<ServiceResult> deliver) {
      this.provider = provider;
      this.request = request;
      this.deadline = deadline;
      this.deliver = deliver;
    }

    /** The service's id. */
    public String service() {
      return provider.contract.id();
    }

    /** The asker: the plugin under test. */
    public String asker() {
      return pluginId;
    }

    public ServiceData request() {
      return request;
    }

    /** The ask's time plus its timeout, on the fake's clock. */
    public Instant deadline() {
      return deadline;
    }

    /** The result the plugin got, or {@code null} while the call is open. */
    public @Nullable ServiceResult result() {
      return result;
    }

    /**
     * Answers, checked against the provider's declaration: the plugin gets {@code Answered}, or
     * {@code INVALID_ANSWER} with the problem.
     *
     * @return false, and nothing happens, if the call had its result already (late, as ECore drops it)
     */
    public boolean answer(ServiceData answer) {
      Objects.requireNonNull(answer, "answer");
      if (result != null) {
        return false;
      }
      String problem = provider.contract.answerProblem(answer);
      finish(problem == null ? new ServiceResult.Answered(answer) : new ServiceResult.Failed(ServiceFailure.INVALID_ANSWER, problem));
      return true;
    }

    /**
     * Refuses with {@code reason}: the plugin gets {@code REFUSED}, the reason cut to {@link
     * Services#MAX_REASON} characters.
     *
     * @return false, and nothing happens, if the call had its result already
     */
    public boolean refuse(String reason) {
      Objects.requireNonNull(reason, "reason");
      if (result != null) {
        return false;
      }
      finish(new ServiceResult.Failed(ServiceFailure.REFUSED, reason));
      return true;
    }

    private void finish(ServiceResult r) {
      if (result != null) {
        return;
      }
      result = r;
      deliver.accept(r);
    }
  }

  /** The test's ask of the plugin's own service: its result once given. */
  public static final class Asked {
    private final String service;
    private @Nullable ServiceResult result;

    private Asked(String service) {
      this.service = service;
    }

    public String service() {
      return service;
    }

    /** The result, or {@code null} while none is given yet. */
    public @Nullable ServiceResult result() {
      return result;
    }

    private boolean finish(ServiceResult r) {
      if (result != null) {
        return false;
      }
      result = r;
      return true;
    }
  }

  // ---------------------------------------------------------------- internals

  private final class Provider {
    final ServiceContract contract;
    final String version;
    final List<Call> calls = new ArrayList<>();
    boolean up = true;

    Provider(ServiceContract contract, String version) {
      this.contract = contract;
      this.version = version;
    }

    void stopAll(String why) {
      for (Call c : List.copyOf(calls)) {
        c.finish(new ServiceResult.Failed(ServiceFailure.STOPPED, why));
      }
    }
  }

  private final class Served<M extends Message> {
    final ServiceContract contract;
    final WorkerRef<M> worker;
    final Function<ServiceCall, ? extends M> toMessage;
    final List<OwnCall> open = new ArrayList<>();

    Served(ServiceContract contract, WorkerRef<M> worker, Function<ServiceCall, ? extends M> toMessage) {
      this.contract = contract;
      this.worker = worker;
      this.toMessage = toMessage;
    }

    void call(Asked asked, ServiceData request, Duration timeout) {
      OwnCall c = new OwnCall(this, asked);
      ServiceReply reply = new ServiceReply(new HandleId(ctx.nextId("service-reply")), c);
      ServiceCall call = new ServiceCall(contract.id(), TEST_ASKER, request, ctx.clock().plus(timeout), reply);
      M message = toMessage.apply(call);
      open.add(c);
      SendResult sent = ctx.deliverCall(worker, message, () -> c.held = true, () -> c.finish(new ServiceResult.Failed(ServiceFailure.BUSY, "the provider's mailbox dropped the call")));
      if (sent != SendResult.ACCEPTED) {
        c.finish(new ServiceResult.Failed(ServiceFailure.BUSY, "the provider's mailbox did not take the call: " + sent));
      }
      ctx.after(timeout, () -> c.finish(new ServiceResult.Failed(ServiceFailure.TIMEOUT, "no answer within " + timeout)));
    }

    void answered(OwnCall c, ServiceData answer) {
      String problem = contract.answerProblem(answer);
      if (problem == null) {
        c.finish(new ServiceResult.Answered(answer));
        return;
      }
      invalidAnswers.merge(contract.name(), 1, Integer::sum);
      Duration last = lastInvalidLog.get(contract.name());
      if (last == null || ctx.now().compareTo(last.plus(LOG_EVERY)) >= 0) {
        lastInvalidLog.put(contract.name(), ctx.now());
        ctx.log().warn("server service {}: an answer breaks its declaration: {}", contract.id(), problem);
      }
      c.finish(new ServiceResult.Failed(ServiceFailure.INVALID_ANSWER, problem));
    }
  }

  private final class OwnCall {
    final Served<?> served;
    final Asked asked;
    boolean held;
    boolean done;

    OwnCall(Served<?> served, Asked asked) {
      this.served = served;
      this.asked = asked;
    }

    void finish(ServiceResult r) {
      if (done) {
        return;
      }
      done = true;
      served.open.remove(this);
      asked.finish(r);
    }

    void late() {
      lateAnswers.merge(served.contract.name(), 1, Integer::sum);
    }
  }

  /** The provider's reply handle: the first answer counts; a later one is dropped and counted as slow. Equal by id. */
  private static final class ServiceReply implements ReplyTo<ServiceData> {
    private final HandleId id;
    private final OwnCall call;

    ServiceReply(HandleId id, OwnCall call) {
      this.id = id;
      this.call = call;
    }

    @Override
    public HandleId id() {
      return id;
    }

    @Override
    public void reply(ServiceData value) {
      Objects.requireNonNull(value, "value");
      if (call.done) {
        call.late();
        return;
      }
      call.served.answered(call, value);
    }

    @Override
    public void fail(String reason) {
      Objects.requireNonNull(reason, "reason");
      if (call.done) {
        call.late();
        return;
      }
      call.finish(new ServiceResult.Failed(ServiceFailure.REFUSED, reason));
    }

    @Override
    public boolean equals(@Nullable Object other) {
      return other instanceof ServiceReply r && r.id.equals(id);
    }

    @Override
    public int hashCode() {
      return id.hashCode();
    }

    @Override
    public String toString() {
      return "ReplyTo[" + id.value() + "]";
    }
  }

  private final class Watch<M extends Message> {
    final String service;
    final WorkerRef<M> target;
    final Function<ServiceState, ? extends M> toMessage;
    @Nullable ServiceState last;
    @Nullable ServiceState pending;
    boolean cancelled;

    Watch(String service, WorkerRef<M> target, Function<ServiceState, ? extends M> toMessage) {
      this.service = service;
      this.target = target;
      this.toMessage = toMessage;
    }

    /** Never lost, never piled up: while one state waits in the mailbox, a newer one replaces it. */
    void push(ServiceState state) {
      if (cancelled || state.equals(last)) {
        return;
      }
      last = state;
      boolean queued = pending != null;
      pending = state;
      if (!queued) {
        ctx.deliverUnlessGone(target, () -> {
          ServiceState s = pending;
          pending = null;
          return cancelled || s == null ? null : toMessage.apply(s);
        });
      }
    }
  }

  @Override
  public String toString() {
    return "FakeServices[" + pluginId + ", provides " + own.keySet() + ", uses " + uses.keySet() + "]";
  }
}

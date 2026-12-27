package dev.emcc.ecore.monitor;

import dev.emcc.ecore.history.HistoryStatus;
import dev.emcc.ecore.plugin.PluginComputes;
import dev.emcc.ecore.plugin.PluginHost;
import dev.emcc.ecore.runtime.Cancellable;
import dev.emcc.ecore.runtime.WorkerRuntime;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * M10 C6 (ADR-0013; {@code server/docs/otlp-export.md}): ECore's monitor numbers sent to an
 * OpenTelemetry collector as OTLP metrics over HTTP, JSON encoded, every interval. Off unless an
 * endpoint is set. A failed send is not retried: the next interval sends the numbers then. At most
 * one send is in flight; an interval that finds one is skipped. No lock is held: the state is in
 * atomics and volatiles.
 *
 * <p>Sent are counts, states and the plugins', workers' and tasks' own names; never object or layer
 * data, labels, users, settings values, task details or status texts.
 */
public final class OtlpExport implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(OtlpExport.class);

  public static final Duration DEFAULT_INTERVAL = Duration.ofSeconds(30);
  public static final Duration MIN_INTERVAL = Duration.ofSeconds(5);
  public static final Duration MAX_INTERVAL = Duration.ofHours(1);
  /** The connect and the request timeout of each send. */
  public static final Duration TIMEOUT = Duration.ofSeconds(10);
  /** OTLP's path for metrics, added to the base endpoint. */
  public static final String METRICS_PATH = "/v1/metrics";
  /** The instrumentation scope's name. */
  public static final String SCOPE = "dev.emcc.ecore";
  /** The attribute value that names ECore's own workers' plugin. */
  public static final String CORE = "core";

  /** OTLP's AGGREGATION_TEMPORALITY_CUMULATIVE. */
  private static final int CUMULATIVE = 2;
  private static final long NANOS_PER_MILLI = 1_000_000L;

  /**
   * The export's settings ({@code emc2.telemetry.otlp.*}).
   *
   * @param endpoint the collector's base URL, {@code http} or {@code https}, without user info, query or fragment
   * @param interval how often to send, {@link #MIN_INTERVAL} to {@link #MAX_INTERVAL}
   * @param serviceVersion the release's name, sent as {@code service.version}
   */
  public record Settings(URI endpoint, Duration interval, String serviceVersion) {
    public Settings {
      Objects.requireNonNull(endpoint, "endpoint");
      Objects.requireNonNull(interval, "interval");
      Objects.requireNonNull(serviceVersion, "serviceVersion");
      String scheme = endpoint.getScheme();
      if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
        throw new IllegalArgumentException("the endpoint must start with http:// or https://" + (scheme == null ? "" : ", not " + scheme + "://"));
      }
      if (endpoint.getHost() == null || endpoint.getHost().isEmpty()) {
        throw new IllegalArgumentException("the endpoint has no host");
      }
      if (endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null) {
        throw new IllegalArgumentException("the endpoint may have no user, query or fragment: " + endpoint.getScheme() + "://"
            + endpoint.getHost());
      }
      if (interval.compareTo(MIN_INTERVAL) < 0 || interval.compareTo(MAX_INTERVAL) > 0) {
        throw new IllegalArgumentException("the interval must be 5 s to 1 h: " + interval);
      }
    }

    /** Where the metrics go: the base endpoint and {@link #METRICS_PATH}, as OTLP's base endpoint rule says. */
    public URI metricsUri() {
      String base = endpoint.toString();
      while (base.endsWith("/")) {
        base = base.substring(0, base.length() - 1);
      }
      return URI.create(base + METRICS_PATH);
    }
  }

  private final Settings settings;
  private final URI uri;
  private final Supplier<MonitorSnapshot> snapshots;
  private final WorkerRuntime runtime;
  private final HttpClient client;
  private final Clock clock;
  private final Map<String, String> resource;
  private final long startNanos;

  private final AtomicBoolean inFlight = new AtomicBoolean();
  private final AtomicLong sent = new AtomicLong();
  private final AtomicLong failed = new AtomicLong();
  private final AtomicLong skipped = new AtomicLong();
  private volatile @Nullable Long lastSentMillis;
  private volatile @Nullable String lastError;
  /** Null before the first send ends, then whether the last one failed. */
  private volatile @Nullable Boolean failing;
  private volatile @Nullable Cancellable timer;
  private volatile boolean closed;

  public OtlpExport(Settings settings, Supplier<MonitorSnapshot> snapshots, WorkerRuntime runtime, Clock clock, Instant startedAt) {
    this.settings = Objects.requireNonNull(settings, "settings");
    this.uri = settings.metricsUri();
    this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
    this.runtime = Objects.requireNonNull(runtime, "runtime");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.startNanos = startedAt.toEpochMilli() * NANOS_PER_MILLI;
    Map<String, String> r = new LinkedHashMap<>();
    r.put("service.name", "emcc");
    r.put("service.version", settings.serviceVersion());
    r.put("service.instance.id", UUID.randomUUID().toString());
    this.resource = Map.copyOf(r);
    this.client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(TIMEOUT)
        .executor(runtime.ioExecutor())
        .build();
  }

  /** Starts sending, the first time one interval from now. */
  public void start() {
    LOG.info("OTLP export: ECore's metrics to {} every {} s", uri, settings.interval().toSeconds());
    timer = runtime.schedule(settings.interval(), this::tick);
  }

  /** On the runtime's scheduler: the next tick is planned, and the send runs on the I/O executor. */
  void tick() {
    if (closed) {
      return;
    }
    timer = runtime.schedule(settings.interval(), this::tick);
    if (!inFlight.compareAndSet(false, true)) {
      skipped.incrementAndGet();
      return;
    }
    try {
      runtime.ioExecutor().execute(this::send);
    } catch (RuntimeException e) { // the runtime is closing
      inFlight.set(false);
    }
  }

  /** Sends the numbers now; for the ticks and for tests. Ends in {@link #done}. */
  void send() {
    try {
      String body = encode(snapshots.get(), resource, startNanos).toString();
      HttpRequest request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(body)).build();
      client.sendAsync(request, HttpResponse.BodyHandlers.discarding())
          .whenComplete((response, error) -> done(response == null ? -1 : response.statusCode(), error));
    } catch (RuntimeException e) {
      done(-1, e);
    }
  }

  private void done(int status, @Nullable Throwable error) {
    try {
      boolean ok = error == null && status >= 200 && status < 300;
      Boolean was = failing;
      if (ok) {
        sent.incrementAndGet();
        lastSentMillis = clock.millis();
        lastError = null;
        failing = false;
        if (Boolean.TRUE.equals(was)) {
          LOG.info("OTLP export to {} works again", uri);
        }
      } else {
        failed.incrementAndGet();
        String why = error == null ? "HTTP " + status : describe(error);
        lastError = why;
        failing = true;
        if (!Boolean.TRUE.equals(was)) {
          LOG.warn("OTLP export to {} failed: {}; it tries again every {} s and says so once it works", uri, why,
              settings.interval().toSeconds());
        }
      }
    } finally {
      inFlight.set(false);
    }
  }

  private static String describe(Throwable error) {
    Throwable e = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
    String message = e.getMessage();
    return message == null || message.isBlank() ? e.getClass().getSimpleName() : e.getClass().getSimpleName() + ": " + message;
  }

  /** Whether a send is in flight; for tests. */
  boolean inFlight() {
    return inFlight.get();
  }

  /** The export's state for the Monitor. */
  public MonitorSnapshot.Telemetry status() {
    Boolean f = failing;
    String state = f == null ? "waiting" : f ? "failing" : "ok";
    return new MonitorSnapshot.Telemetry(state, uri.toString(), settings.interval().toSeconds(), lastSentMillis, lastError,
        sent.get(), failed.get(), skipped.get());
  }

  @Override
  public void close() {
    closed = true;
    Cancellable t = timer;
    if (t != null) {
      t.cancel();
    }
    client.shutdownNow();
  }

  // ---- The encoding: OTLP's ExportMetricsServiceRequest in the protobuf JSON mapping ----------

  /**
   * One snapshot as an OTLP metrics request: gauges for values now, cumulative sums for counts since
   * {@code startNanos}. 64-bit integers are strings, as the protobuf JSON mapping writes them.
   */
  static ObjectNode encode(MonitorSnapshot s, Map<String, String> resource, long startNanos) {
    Points m = new Points(s.atMillis() * NANOS_PER_MILLI, startNanos);
    MonitorSnapshot.Core core = s.core();
    m.gauge("emcc.uptime", "s", core.uptimeSeconds());
    MonitorSnapshot.Jvm jvm = core.jvm();
    m.gauge("jvm.memory.used", "By", jvm.heapUsed(), "jvm.memory.type", "heap");
    m.gauge("jvm.memory.committed", "By", jvm.heapCommitted(), "jvm.memory.type", "heap");
    if (jvm.heapMax() >= 0) {
      m.gauge("jvm.memory.limit", "By", jvm.heapMax(), "jvm.memory.type", "heap");
    }
    m.gauge("jvm.thread.count", "{thread}", jvm.platformThreads());
    m.gauge("jvm.cpu.count", "{cpu}", jvm.processors());
    Allocation.Reading allocation = jvm.allocation();
    if (allocation.totalBytes() >= 0) {
      m.sum("emcc.jvm.allocation", "By", allocation.totalBytes());
    }
    if (allocation.sampling()) {
      m.sum("emcc.jvm.allocation.sampled", "By", allocation.sampledBytes());
      m.sum("emcc.jvm.allocation.sampled.ecore", "By", allocation.ecoreBytes());
    }
    m.gauge("emcc.live.sessions", "{session}", core.liveSessions());
    m.gauge("emcc.store.layers", "{layer}", core.layers());
    m.gauge("emcc.store.objects", "{object}", core.objects());
    m.gauge("emcc.store.sequence", "1", core.sequenceNo());
    m.gauge("emcc.compute.threads.cap", "{thread}", core.compute().cap());
    m.gauge("emcc.compute.threads.held", "{thread}", core.compute().held());
    HistoryStatus history = core.history();
    if (!HistoryStatus.NONE.equals(history.state())) { // ADR-0073 point 11: with PostgreSQL only, where history is kept
      m.gauge("emcc.history.thinning.running", "1", HistoryStatus.RUNNING.equals(history.state()) ? 1 : 0,
          "emcc.history.thinning.state", history.state());
      m.gauge("emcc.history.thinning.partitions", "{partition}", history.partitionsThinned());
      m.gauge("emcc.history.thinning.events.removed", "{event}", history.rowsRemoved());
      m.gauge("emcc.history.thinning.freed", "By", history.bytesFreed());
    }

    for (MonitorSnapshot.Worker w : s.coreWorkers()) {
      worker(m, w, CORE);
    }
    for (MonitorSnapshot.Plugin p : s.plugins()) {
      String id = p.id();
      m.gauge("emcc.plugin.running", "1", p.active() ? 1 : 0, "emcc.plugin.id", id, "emcc.plugin.state", p.state());
      MonitorSnapshot.Caps caps = p.caps();
      m.gauge("emcc.plugin.asks.outstanding", "{ask}", caps.outstandingAsks(), "emcc.plugin.id", id);
      m.sum("emcc.plugin.asks.refused", "{ask}", caps.refusedAsks(), "emcc.plugin.id", id);
      m.gauge("emcc.plugin.timers.active", "{timer}", caps.activeTimers(), "emcc.plugin.id", id);
      m.sum("emcc.plugin.timers.refused", "{timer}", caps.refusedTimers(), "emcc.plugin.id", id);
      for (MonitorSnapshot.Worker w : p.workers()) {
        worker(m, w, id);
      }
      for (PluginHost.TaskStatus t : p.tasks()) {
        String[] a = {"emcc.plugin.id", id, "emcc.task.kind", "connection", "emcc.task.name", t.name(), "emcc.task.state", t.state()};
        task(m, a, t.restarts(), t.queued(), t.lost(), t.coalesced(), t.counters());
      }
      PluginComputes.Status compute = p.compute();
      if (compute != null) {
        m.gauge("emcc.compute.declared", "{thread}", compute.declared(), "emcc.plugin.id", id);
        m.gauge("emcc.compute.allowed", "{thread}", compute.allowed(), "emcc.plugin.id", id);
        m.gauge("emcc.compute.running", "{thread}", compute.running(), "emcc.plugin.id", id);
        compute.refusals().forEach((reason, n) ->
            m.sum("emcc.compute.refusals", "{task}", n, "emcc.plugin.id", id, "emcc.refusal.reason", reason));
        for (PluginComputes.TaskStatus t : compute.tasks()) {
          String[] a = {"emcc.plugin.id", id, "emcc.task.kind", "compute", "emcc.task.name", t.name(), "emcc.task.state", t.state()};
          task(m, a, t.restarts(), t.inbox().queued(), t.inbox().dropped() + t.inbox().evicted(), t.inbox().coalesced(), t.counters());
        }
      }
    }

    JsonNodeFactory nodes = JsonNodeFactory.instance;
    ObjectNode root = nodes.objectNode();
    ObjectNode rm = root.putArray("resourceMetrics").addObject();
    ArrayNode resourceAttributes = rm.putObject("resource").putArray("attributes");
    resource.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> attribute(resourceAttributes, e.getKey(), e.getValue()));
    ObjectNode sm = rm.putArray("scopeMetrics").addObject();
    sm.putObject("scope").put("name", SCOPE);
    ArrayNode metrics = sm.putArray("metrics");
    m.byName.values().forEach(metrics::add);
    return root;
  }

  private static void worker(Points m, MonitorSnapshot.Worker w, String plugin) {
    String[] a = CORE.equals(plugin)
        ? new String[] {"emcc.plugin.id", plugin, "emcc.worker.owner", w.owner(), "emcc.worker.name", w.name(), "emcc.worker.state", w.state()}
        : new String[] {"emcc.plugin.id", plugin, "emcc.worker.name", w.name(), "emcc.worker.state", w.state()};
    m.gauge("emcc.worker.queued", "{message}", w.queued(), a);
    m.gauge("emcc.worker.capacity", "{message}", w.capacity(), a);
    m.sum("emcc.worker.messages.accepted", "{message}", w.accepted(), a);
    m.sum("emcc.worker.messages.dropped", "{message}", w.dropped(), a);
    m.sum("emcc.worker.messages.evicted", "{message}", w.evicted(), a);
    m.sum("emcc.worker.messages.coalesced", "{message}", w.coalesced(), a);
    m.sum("emcc.worker.messages.processed", "{message}", w.processed(), a);
    m.sum("emcc.worker.failures", "{call}", w.failures(), a);
    m.sum("emcc.worker.hung", "{call}", w.hung(), a);
    m.sum("emcc.worker.restarts", "{restart}", w.restarts(), a);
    m.sumSeconds("emcc.worker.handler.duration", w.totalHandlerMicros() / 1e6, a);
    m.gaugeSeconds("emcc.worker.handler.max", w.maxHandlerMicros() / 1e6, a);
  }

  private static void task(Points m, String[] a, long restarts, int queued, long lost, long coalesced, Map<String, Long> counters) {
    m.sum("emcc.task.restarts", "{restart}", restarts, a);
    m.gauge("emcc.task.queued", "{item}", queued, a);
    m.sum("emcc.task.lost", "{item}", lost, a);
    m.sum("emcc.task.coalesced", "{item}", coalesced, a);
    counters.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(c -> {
      String[] withName = Arrays.copyOf(a, a.length + 2);
      withName[a.length] = "emcc.counter.name";
      withName[a.length + 1] = c.getKey();
      m.sum("emcc.task.counter", "1", c.getValue(), withName);
    });
  }

  private static void attribute(ArrayNode attributes, String key, String value) {
    ObjectNode a = attributes.addObject();
    a.put("key", key);
    a.putObject("value").put("stringValue", value);
  }

  /** The metrics of one request, by name, each with its points. */
  private static final class Points {
    final Map<String, ObjectNode> byName = new LinkedHashMap<>();
    private final String now;
    private final String start;

    Points(long nowNanos, long startNanos) {
      this.now = Long.toString(nowNanos);
      this.start = Long.toString(startNanos);
    }

    void gauge(String name, String unit, long value, String... attributes) {
      point(name, unit, false, attributes).put("asInt", Long.toString(value));
    }

    void gaugeSeconds(String name, double value, String... attributes) {
      point(name, "s", false, attributes).put("asDouble", value);
    }

    void sum(String name, String unit, long value, String... attributes) {
      point(name, unit, true, attributes).put("asInt", Long.toString(value));
    }

    void sumSeconds(String name, double value, String... attributes) {
      point(name, "s", true, attributes).put("asDouble", value);
    }

    private ObjectNode point(String name, String unit, boolean sum, String... attributes) {
      ObjectNode metric = byName.computeIfAbsent(name, n -> {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("name", n);
        node.put("unit", unit);
        if (sum) {
          ObjectNode s = node.putObject("sum");
          s.put("aggregationTemporality", CUMULATIVE);
          s.put("isMonotonic", true);
          s.putArray("dataPoints");
        } else {
          node.putObject("gauge").putArray("dataPoints");
        }
        return node;
      });
      ArrayNode points = (ArrayNode) metric.get(sum ? "sum" : "gauge").get("dataPoints");
      ObjectNode p = points.addObject();
      ArrayNode attrs = p.putArray("attributes");
      for (int i = 0; i + 1 < attributes.length; i += 2) {
        attribute(attrs, attributes[i], attributes[i + 1]);
      }
      if (sum) {
        p.put("startTimeUnixNano", start);
      }
      p.put("timeUnixNano", now);
      return p;
    }
  }
}

package dev.emcc.ecore.monitor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import dev.emcc.ecore.ECore;
import dev.emcc.ecore.ECoreConfig;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** M10 C6: the OTLP export's settings, its encoding and its sending, against a small HTTP server here. */
class OtlpExportTest {

  private static final Duration WAIT = Duration.ofSeconds(10);

  private final List<String> bodies = new CopyOnWriteArrayList<>();
  private final List<String> types = new CopyOnWriteArrayList<>();
  private final AtomicInteger status = new AtomicInteger(200);
  private volatile CountDownLatch hold = new CountDownLatch(0);
  private HttpServer collector;
  private ECore core;

  @AfterEach
  void stop() {
    if (collector != null) {
      collector.stop(0);
    }
    if (core != null) {
      core.close();
    }
  }

  private URI collector() throws IOException {
    collector = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    collector.createContext("/otel/v1/metrics", exchange -> {
      try {
        hold.await(WAIT.toSeconds(), TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      types.add(exchange.getRequestHeaders().getFirst("Content-Type"));
      exchange.sendResponseHeaders(status.get(), -1);
      exchange.close();
    });
    collector.start();
    return URI.create("http://127.0.0.1:" + collector.getAddress().getPort() + "/otel/");
  }

  private OtlpExport export(URI endpoint) {
    core = new ECore(ECoreConfig.defaults());
    core.start();
    return new OtlpExport(new OtlpExport.Settings(endpoint, Duration.ofSeconds(5), "M10-RC1"), core.monitor()::snapshot,
        core.runtime(), Clock.systemUTC(), Instant.now());
  }

  private static void waitUntil(BooleanSupplier done) throws InterruptedException {
    long until = System.nanoTime() + WAIT.toNanos();
    while (!done.getAsBoolean() && System.nanoTime() < until) {
      Thread.sleep(10);
    }
    assertThat(done.getAsBoolean()).as("within " + WAIT).isTrue();
  }

  @Test
  void theSettingsTakeAnHttpOrHttpsBaseUrlWithoutUserQueryOrFragmentAndAnIntervalOf5sTo1h() {
    Duration ok = Duration.ofSeconds(30);
    assertThat(new OtlpExport.Settings(URI.create("http://127.0.0.1:4318"), ok, "dev").metricsUri())
        .hasToString("http://127.0.0.1:4318/v1/metrics");
    assertThat(new OtlpExport.Settings(URI.create("https://otel.example/base/"), ok, "dev").metricsUri())
        .hasToString("https://otel.example/base/v1/metrics");
    for (String wrong : List.of("ftp://h", "ftp://u:p@h", "http://u:p@", "127.0.0.1:4318", "http:///x", "http://u:p@h", "http://h?x=1", "http://h#f")) {
      assertThatThrownBy(() -> new OtlpExport.Settings(URI.create(wrong), ok, "dev")).as(wrong)
          .isInstanceOf(IllegalArgumentException.class).message().doesNotContain("u:p");
    }
    assertThatThrownBy(() -> new OtlpExport.Settings(URI.create("http://h"), Duration.ofSeconds(4), "dev"))
        .hasMessageContaining("5 s to 1 h");
    assertThatThrownBy(() -> new OtlpExport.Settings(URI.create("http://h"), Duration.ofMinutes(61), "dev"))
        .hasMessageContaining("5 s to 1 h");
  }

  @Test
  void encodesTheMonitorsNumbersAsOtlpMetricsAndNothingLabelled() {
    core = new ECore(ECoreConfig.defaults());
    core.start();
    MonitorSnapshot snapshot = core.monitor().snapshot();
    long start = Instant.now().minusSeconds(60).toEpochMilli() * 1_000_000L;
    JsonNode request = OtlpExport.encode(snapshot, Map.of("service.name", "emcc", "service.version", "M10-RC1"), start);

    JsonNode rm = request.at("/resourceMetrics/0");
    assertThat(rm.at("/resource/attributes/0/key").stringValue()).isEqualTo("service.name");
    assertThat(rm.at("/resource/attributes/0/value/stringValue").stringValue()).isEqualTo("emcc");
    assertThat(rm.at("/resource/attributes/1/value/stringValue").stringValue()).isEqualTo("M10-RC1");
    assertThat(rm.at("/scopeMetrics/0/scope/name").stringValue()).isEqualTo("dev.emcc.ecore");
    Map<String, JsonNode> metrics = new java.util.HashMap<>();
    rm.at("/scopeMetrics/0/metrics").forEach(m -> metrics.put(m.get("name").stringValue(), m));

    JsonNode layers = metrics.get("emcc.store.layers");
    assertThat(layers.get("unit").stringValue()).isEqualTo("{layer}");
    assertThat(layers.at("/gauge/dataPoints/0/asInt").stringValue()).as("the seeded layer; int64 as a string").isEqualTo("1");
    assertThat(layers.at("/gauge/dataPoints/0/timeUnixNano").stringValue()).isEqualTo(Long.toString(snapshot.atMillis() * 1_000_000L));
    assertThat(metrics.get("jvm.memory.used").at("/gauge/dataPoints/0/attributes/0/value/stringValue").stringValue()).isEqualTo("heap");

    JsonNode processed = metrics.get("emcc.worker.messages.processed");
    assertThat(processed.at("/sum/aggregationTemporality").intValue()).as("cumulative").isEqualTo(2);
    assertThat(processed.at("/sum/isMonotonic").booleanValue()).isTrue();
    JsonNode point = processed.at("/sum/dataPoints/0");
    assertThat(point.get("startTimeUnixNano").stringValue()).isEqualTo(Long.toString(start));
    assertThat(point.at("/attributes/0/key").stringValue()).isEqualTo("emcc.plugin.id");
    assertThat(point.at("/attributes/0/value/stringValue").stringValue()).as("ECore's own workers").isEqualTo("core");
    assertThat(processed.at("/sum/dataPoints").size()).isEqualTo(snapshot.coreWorkers().size());
    assertThat(metrics.get("emcc.worker.handler.duration").at("/sum/dataPoints/0/asDouble").isNumber()).isTrue();

    assertThat(request.toString()).as("no layer name, no label").doesNotContain("Drawing").doesNotContain("UNCLASSIFIED")
        .doesNotContain("NATO");
  }

  @Test
  void sendsToTheCollectorSaysWhenItFailsAndWhenItWorksAgain() throws Exception {
    OtlpExport export = export(collector());
    assertThat(export.status().state()).isEqualTo("waiting");
    assertThat(export.status().endpoint()).endsWith("/otel/v1/metrics");

    export.send();
    waitUntil(() -> export.status().sent() == 1);
    assertThat(export.status().state()).isEqualTo("ok");
    assertThat(export.status().lastSentMillis()).isNotNull();
    assertThat(types).containsExactly("application/json");
    JsonNode body = JsonMapper.builder().build().readTree(bodies.getFirst());
    assertThat(body.at("/resourceMetrics/0/resource/attributes").toString()).contains("service.instance.id");

    status.set(503);
    export.send();
    waitUntil(() -> export.status().failed() == 1);
    assertThat(export.status().state()).isEqualTo("failing");
    assertThat(export.status().lastError()).isEqualTo("HTTP 503");

    status.set(200);
    export.send();
    waitUntil(() -> export.status().sent() == 2);
    assertThat(export.status().state()).isEqualTo("ok");
    assertThat(export.status().lastError()).isNull();

    collector.stop(0);
    collector = null;
    export.send();
    waitUntil(() -> export.status().failed() == 2);
    assertThat(export.status().lastError()).as("no connection").isNotBlank().doesNotStartWith("HTTP");
    export.close();
  }

  @Test
  void skipsAnIntervalWhileASendIsInFlight() throws Exception {
    OtlpExport export = export(collector());
    hold = new CountDownLatch(1);
    export.tick(); // starts a send that the collector holds
    waitUntil(() -> collector != null && export.status().sent() == 0 && bodies.isEmpty() && inFlight(export));
    export.tick();
    assertThat(export.status().skipped()).isEqualTo(1);
    hold.countDown();
    waitUntil(() -> export.status().sent() == 1);
    export.close();
  }

  private static boolean inFlight(OtlpExport export) {
    return export.inFlight();
  }

  @Test
  void ecoreRunsTheExportWhenItsSettingsAreGivenAndTheMonitorShowsIt() throws Exception {
    core = new ECore(ECoreConfig.defaults());
    core.start();
    assertThat(core.monitor().snapshot().core().telemetry()).isEqualTo(MonitorSnapshot.Telemetry.OFF);
    core.close();

    URI endpoint = collector();
    core = new ECore(ECoreConfig.defaults().otlp(new OtlpExport.Settings(endpoint, Duration.ofSeconds(5), "dev")));
    core.start();
    MonitorSnapshot.Telemetry t = core.monitor().snapshot().core().telemetry();
    assertThat(t.state()).isEqualTo("waiting");
    assertThat(t.intervalSeconds()).isEqualTo(5);
    assertThat(t.endpoint()).isEqualTo(endpoint + "v1/metrics");
  }
}

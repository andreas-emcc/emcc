package dev.emcc.ecore.monitor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.ECore;
import dev.emcc.ecore.history.HistoryStatus;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Thinning's gauges in the OTLP export (ADR-0073 point 11 and its consequences, M12 C2). */
class OtlpHistoryTest {

  /** A real snapshot, with another state of thinning. */
  private static MonitorSnapshot with(MonitorSnapshot s, HistoryStatus history) {
    MonitorSnapshot.Core c = s.core();
    return new MonitorSnapshot(s.atMillis(), new MonitorSnapshot.Core(c.state(), c.uptimeSeconds(), c.jvm(), c.liveSessions(), c.layers(),
        c.objects(), c.sequenceNo(), c.compute(), c.tls(), c.telemetry(), c.picture(), c.models(), history, c.converter()), s.plugins(), s.coreWorkers(),
        s.services());
  }

  /** Each metric whose name starts with {@code emcc.history.}, as "value unit [attribute=value]". */
  private static Map<String, String> historyMetrics(MonitorSnapshot s) {
    Map<String, String> found = new LinkedHashMap<>();
    JsonNode metrics = OtlpExport.encode(s, Map.of("service.name", "emcc"), 0).get("resourceMetrics").get(0).get("scopeMetrics").get(0)
        .get("metrics");
    for (JsonNode metric : metrics) {
      String name = metric.get("name").asString();
      if (name.startsWith("emcc.history.")) {
        assertThat(metric.has("gauge")).as("%s is a gauge", name).isTrue();
        JsonNode point = metric.get("gauge").get("dataPoints").get(0);
        StringBuilder text = new StringBuilder(point.get("asInt").asString()).append(' ').append(metric.get("unit").asString());
        for (JsonNode attribute : point.get("attributes")) {
          text.append(' ').append(attribute.get("key").asString()).append('=').append(attribute.get("value").get("stringValue").asString());
        }
        found.put(name, text.toString());
      }
    }
    return found;
  }

  @Test
  void withTheFileStoreNothingAboutThinningIsSent() {
    try (ECore core = new ECore()) {
      core.start();

      assertThat(historyMetrics(core.monitor().snapshot())).isEmpty();
    }
  }

  @Test
  void withPostgresqlTheStateAndTheLastRunsFiguresAreGauges() {
    try (ECore core = new ECore()) {
      core.start();
      MonitorSnapshot snapshot = core.monitor().snapshot();

      assertThat(historyMetrics(with(snapshot, new HistoryStatus(HistoryStatus.IDLE, 1L, 2L, 3, 86_300, 536_870_912, "2026-12-01", 4L, null,
          null)))).containsExactly(
              Map.entry("emcc.history.thinning.running", "0 1 emcc.history.thinning.state=idle"),
              Map.entry("emcc.history.thinning.partitions", "3 {partition}"),
              Map.entry("emcc.history.thinning.events.removed", "86300 {event}"),
              Map.entry("emcc.history.thinning.freed", "536870912 By"));
      assertThat(historyMetrics(with(snapshot, new HistoryStatus(HistoryStatus.RUNNING, 1L, null, 1, 10, 20, null, 4L, null, "2026-12-10"))))
          .containsEntry("emcc.history.thinning.running", "1 1 emcc.history.thinning.state=running");
      assertThat(historyMetrics(with(snapshot, HistoryStatus.TURNED_OFF)))
          .containsEntry("emcc.history.thinning.running", "0 1 emcc.history.thinning.state=off").hasSize(4);
      // the error's text is never sent: only the state
      assertThat(historyMetrics(with(snapshot, new HistoryStatus(HistoryStatus.FAILED, 1L, 2L, 0, 0, 0, null, 4L, "PSQLException: away", null)))
          .toString()).contains("state=failed").doesNotContain("PSQLException");
    }
  }
}

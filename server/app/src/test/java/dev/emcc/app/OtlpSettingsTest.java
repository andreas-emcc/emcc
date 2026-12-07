package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.monitor.OtlpExport;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M10 C6: {@code emc2.telemetry.otlp.*} as the server reads them at start. */
class OtlpSettingsTest {

  @TempDir Path release;

  @Test
  void anEmptyEndpointIsOffAndAWrongValueStopsTheStartNamingTheKey() {
    ReleaseInfo info = new ReleaseInfo(release.toString());
    assertThat(ECoreLifecycle.otlp("", "30s", info)).isNull();
    assertThat(ECoreLifecycle.otlp("  ", "nonsense", info)).as("off: the interval is not read").isNull();

    OtlpExport.Settings on = ECoreLifecycle.otlp(" http://127.0.0.1:4318 ", "1m", info);
    assertThat(on).isNotNull();
    assertThat(on.metricsUri()).hasToString("http://127.0.0.1:4318/v1/metrics");
    assertThat(on.interval()).isEqualTo(Duration.ofMinutes(1));
    assertThat(on.serviceVersion()).as("no version.properties: a developer run").isEqualTo("dev");

    assertThatThrownBy(() -> ECoreLifecycle.otlp("http://h", "often", info)).hasMessageContaining("emc2.telemetry.otlp.interval");
    assertThatThrownBy(() -> ECoreLifecycle.otlp("http://h", "1s", info)).hasMessageContaining("emc2.telemetry.otlp.*")
        .hasMessageContaining("5 s to 1 h");
    assertThatThrownBy(() -> ECoreLifecycle.otlp("tcp://h:4317", "30s", info)).hasMessageContaining("http:// or https://");
    assertThatThrownBy(() -> ECoreLifecycle.otlp("http://h x", "30s", info)).hasMessageContaining("emc2.telemetry.otlp.endpoint");
  }
}

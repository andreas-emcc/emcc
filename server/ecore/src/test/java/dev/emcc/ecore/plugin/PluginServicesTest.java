package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.runtime.RuntimeConfig;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.ServiceFailure;
import dev.emcc.sdk.service.ServiceResult;
import dev.emcc.sdk.service.ServiceState;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** SDK 1.14.0 (CR-0067 parts 2 and 3): {@code PluginContext.services()}'s mapping onto ECore's hub and its argument checks. */
class PluginServicesTest {

  private final WorkerRuntime runtime = WorkerRuntime.start(RuntimeConfig.defaults());
  private final ServiceHub hub = new ServiceHub(runtime, Clock.systemUTC());
  private final PluginServices services = new PluginServices("fmv", runtime.owner("fmv"), hub);

  @AfterEach
  void close() {
    runtime.close();
  }

  @Test
  void theFailuresHaveTheSdksNamesInItsOrder() {
    assertThat(Arrays.stream(ServiceHub.Failure.values()).map(Enum::name).toList())
        .isEqualTo(Arrays.stream(ServiceFailure.values()).map(Enum::name).toList());
    for (ServiceHub.Failure f : ServiceHub.Failure.values()) {
      assertThat(PluginServices.sdk(f).name()).isEqualTo(f.name());
    }
  }

  @Test
  void resultsAndStatesMapOneToOne() {
    ServiceHub.Data data = new ServiceHub.Data(JsonObject.empty(), Bytes.utf8("x"));
    assertThat(PluginServices.sdk(new ServiceHub.Result.Answered(data)))
        .isEqualTo(new ServiceResult.Answered(new ServiceData(JsonObject.empty(), Bytes.utf8("x"))));
    assertThat(PluginServices.sdk(new ServiceHub.Result.Failed(ServiceHub.Failure.TIMEOUT, "no answer within 5 ms")))
        .isEqualTo(new ServiceResult.Failed(ServiceFailure.TIMEOUT, "no answer within 5 ms"));
    assertThat(PluginServices.sdk(new ServiceHub.State.Up("t.h", "1.0.0"))).isEqualTo(new ServiceState.Up("t.h", "1.0.0"));
    assertThat(PluginServices.sdk(new ServiceHub.State.Down("t.h", ServiceHub.Failure.VERSION, "version 1.0.0 outside ^2.0.0")))
        .isEqualTo(new ServiceState.Down("t.h", ServiceFailure.VERSION, "version 1.0.0 outside ^2.0.0"));
  }

  @Test
  void aCallsReplyIsEqualByItsIdServiceAndAskNumber() {
    ServiceHub.Reply hubReply = new ServiceHub.Reply() {
      @Override
      public long id() {
        return 7;
      }

      @Override
      public void reply(ServiceHub.Data answer) {}

      @Override
      public void fail(String reason) {}
    };
    PluginServices.Reply a = new PluginServices.Reply(new dev.emcc.sdk.worker.HandleId("t.h#7"), hubReply);
    PluginServices.Reply b = new PluginServices.Reply(new dev.emcc.sdk.worker.HandleId("t.h#7"), hubReply);
    assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
    assertThat(a.id().value()).isEqualTo("t.h#7");
  }

  @Test
  void wrongArgumentsThrowAsTheSdkSays() {
    hub.fix(List.of());
    ServiceData request = ServiceData.of(JsonObject.empty());
    dev.emcc.sdk.worker.WorkerRef<ServiceData> self = new PluginWorkers("fmv", runtime.owner("fmv"), getClass().getClassLoader())
        .spawn(dev.emcc.sdk.worker.WorkerSpec.of("w", ServiceData.class, () -> (m, c) -> {}));
    assertThatThrownBy(() -> services.ask("terrain", request, Duration.ofSeconds(1), self, r -> null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> services.ask("terrain.heights", request, Duration.ZERO, self, r -> null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> services.watch("a.b.c", self, s -> null)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> services.serve("Heights", self, c -> ServiceData.of(JsonObject.empty()))).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> services.serve("heights", self, c -> ServiceData.of(JsonObject.empty()))).isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("not among fmv's serverServices.provides");
  }
}

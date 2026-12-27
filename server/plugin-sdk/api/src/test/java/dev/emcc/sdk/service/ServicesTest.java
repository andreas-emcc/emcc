package dev.emcc.sdk.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.worker.HandleId;
import dev.emcc.sdk.worker.ReplyTo;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** SDK 1.14.0 (CR-0067 parts 2 and 3; ADR-0071): the server services' constants, checks and values. */
class ServicesTest {

  @Test
  void theConstantsAreTheCrs() {
    assertThat(Services.MIN_TIMEOUT).isEqualTo(Duration.ofMillis(1));
    assertThat(Services.MAX_TIMEOUT).isEqualTo(Duration.ofSeconds(60));
    assertThat(Services.MAX_JSON_BYTES).isEqualTo(65_536);
    assertThat(Services.MAX_OUTSTANDING).isEqualTo(64);
    assertThat(Services.MAX_REQUEST_BYTES).isEqualTo(4_194_304);
    assertThat(Services.MAX_ANSWER_BYTES).isEqualTo(16_777_216);
    assertThat(Services.MAX_PROVIDED).isEqualTo(16);
    assertThat(Services.MAX_USED).isEqualTo(32);
    assertThat(Services.MAX_REASON).isEqualTo(256);
  }

  @Test
  void theFailuresAreAdr0071sInItsOrder() {
    assertThat(List.of(ServiceFailure.values()))
        .containsExactly(
            ServiceFailure.NO_PROVIDER,
            ServiceFailure.STOPPED,
            ServiceFailure.TIMEOUT,
            ServiceFailure.BUSY,
            ServiceFailure.INVALID_REQUEST,
            ServiceFailure.INVALID_ANSWER,
            ServiceFailure.NOT_DECLARED,
            ServiceFailure.VERSION,
            ServiceFailure.REFUSED);
  }

  @Test
  void idsArePluginIdDotName() {
    assertThat(Services.checkId("terrain.heights")).isEqualTo("terrain.heights");
    assertThat(Services.checkId("place-names.look-up2")).isEqualTo("place-names.look-up2");
    assertThat(Services.checkId("a".repeat(64) + "." + "b".repeat(64))).hasSize(129);
    for (String bad : List.of("terrain", "terrain.heights.v2", "Terrain.heights", ".heights", "terrain.", "emc2.map-view", "terrain-.heights", "terrain.heights-", "a".repeat(65) + ".b", "a." + "b".repeat(65))) {
      assertThatThrownBy(() -> Services.checkId(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void namesAreChannelKindNames() {
    assertThat(Services.checkName("heights")).isEqualTo("heights");
    assertThat(Services.checkName("a".repeat(64))).hasSize(64);
    for (String bad : List.of("", "Heights", "heights.v2", "-heights", "a".repeat(65))) {
      assertThatThrownBy(() -> Services.checkName(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void anAsksTimeoutIsOneMillisecondToSixtySeconds() {
    assertThat(Services.checkTimeout(Duration.ofMillis(1))).isEqualTo(Duration.ofMillis(1));
    assertThat(Services.checkTimeout(Duration.ofSeconds(60))).isEqualTo(Duration.ofSeconds(60));
    assertThatThrownBy(() -> Services.checkTimeout(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Services.checkTimeout(Duration.ofSeconds(60).plusNanos(1))).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Services.checkTimeout(Duration.ofMillis(-5))).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void detailsAreCutTo256Characters() {
    assertThat(new ServiceResult.Failed(ServiceFailure.REFUSED, "x".repeat(300)).detail()).hasSize(256);
    assertThat(new ServiceResult.Failed(ServiceFailure.REFUSED, "short").detail()).isEqualTo("short");
    String pairAtTheCut = "x".repeat(255) + "😀" + "y";
    assertThat(Services.cut(pairAtTheCut)).hasSize(255);
    assertThat(new ServiceState.Down("terrain.heights", ServiceFailure.NO_PROVIDER, "y".repeat(400)).detail()).hasSize(256);
  }

  @Test
  void aServiceIsDownOnlyForNoProviderVersionOrNotDeclared() {
    assertThat(new ServiceState.Down("terrain.heights", ServiceFailure.VERSION, "version 2.0.0 outside ^1.0.0").service()).isEqualTo("terrain.heights");
    new ServiceState.Down("terrain.heights", ServiceFailure.NOT_DECLARED, "not declared");
    for (ServiceFailure other : List.of(ServiceFailure.STOPPED, ServiceFailure.TIMEOUT, ServiceFailure.BUSY, ServiceFailure.REFUSED)) {
      assertThatThrownBy(() -> new ServiceState.Down("terrain.heights", other, "x")).isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(() -> new ServiceState.Up("heights", "1.0.0")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void dataIsJsonWithOptionalBytes() {
    JsonObject json = JsonObject.empty();
    assertThat(ServiceData.of(json).bytes().isEmpty()).isTrue();
    assertThat(new ServiceData(json, Bytes.utf8("abc")).bytes().size()).isEqualTo(3);
    assertThatThrownBy(() -> new ServiceData(json, null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> ServiceData.of(null)).isInstanceOf(NullPointerException.class);
  }

  @Test
  void aCallCarriesTheIdTheAskerTheDeadlineAndTheReply() {
    ReplyTo<ServiceData> reply = new ReplyTo<>() {
      @Override
      public HandleId id() {
        return new HandleId("reply-1");
      }

      @Override
      public void reply(ServiceData value) {}

      @Override
      public void fail(String reason) {}
    };
    Instant deadline = Instant.parse("2026-12-12T12:00:02Z");
    ServiceCall call = new ServiceCall("terrain.heights", "fmv", ServiceData.of(JsonObject.empty()), deadline, reply);
    assertThat(call.asker()).isEqualTo("fmv");
    assertThat(call.deadline()).isEqualTo(deadline);
    assertThatThrownBy(() -> new ServiceCall("heights", "fmv", ServiceData.of(JsonObject.empty()), deadline, reply)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theContextsServicesAreAbstractSinceECoreGivesThem() throws Exception {
    Method services = PluginContext.class.getMethod("services");
    assertThat(services.isDefault()).isFalse(); // ECore gives it since C1
    assertThat(services.getReturnType()).isEqualTo(Services.class);
  }
}

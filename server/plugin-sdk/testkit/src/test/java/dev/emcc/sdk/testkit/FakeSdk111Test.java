package dev.emcc.sdk.testkit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.http.Endpoint;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.http.HttpReply;
import dev.emcc.sdk.worker.WorkerSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** SDK 1.11.0 (CR-0059) in the test kit. */
class FakeSdk111Test {

  record Request(EndpointRequest request) implements Message {}

  @Test
  void pluginVersionIsZeroUnlessATestSetsIt() {
    assertThat(FakePluginContext.builder("demo").build().pluginVersion()).isEqualTo("0.0.0").isEqualTo(FakePluginContext.DEFAULT_PLUGIN_VERSION);
    assertThat(FakePluginContext.builder("demo").pluginVersion("1.4.0").build().pluginVersion()).isEqualTo("1.4.0");
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> FakePluginContext.builder("demo").pluginVersion(" ")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aCallsDeadlineIsItsFiveOhFourOnTheFakeClock() {
    var ctx = FakePluginContext.builder("demo").build();
    var pending = new ArrayList<EndpointRequest>();
    var w = ctx.workers().spawn(WorkerSpec.<Request>of("cameras", Request.class, () -> (m, c) -> pending.add(m.request())));
    ctx.endpoints().register(Endpoint.get("/cameras").timeout(Duration.ofSeconds(3)), w, Request::new);
    ctx.advance(Duration.ofSeconds(5));

    Instant called = ctx.clock();
    FakeHttpExchange exchange = ctx.call("/cameras");
    ctx.runUntilIdle();
    Instant deadline = pending.getFirst().deadline();
    assertThat(deadline).as("the call's moment plus the endpoint's timeout").isEqualTo(called.plus(Duration.ofSeconds(3)));

    ctx.advance(Duration.ofMillis(2_999));
    assertThat(exchange.isAnswered()).as("before the deadline").isFalse();
    ctx.advance(Duration.ofMillis(1));
    assertThat(ctx.clock()).isEqualTo(deadline);
    assertThat(exchange.reply().status()).isEqualTo(504);
    pending.getFirst().response().respond(HttpReply.status(200));
    assertThat(exchange.reply().status()).as("the late answer is ignored").isEqualTo(504);
  }

  @Test
  void aWorkerAnswersInTimeWithTheTimeLeftOnAnInstantSource() {
    var ctx = FakePluginContext.builder("demo").build();
    java.time.InstantSource clock = ctx::clock;
    var left = new ArrayList<Duration>();
    var w = ctx.workers().spawn(WorkerSpec.<Request>of("cameras", Request.class, () -> (m, c) -> {
      var deadline = m.request().deadline();
      left.add(Duration.between(clock.instant(), deadline == null ? clock.instant() : deadline));
      m.request().response().respond(HttpReply.status(204));
    }));
    ctx.endpoints().register(Endpoint.get("/cameras").timeout(Duration.ofSeconds(10)), w, Request::new);
    FakeHttpExchange exchange = ctx.call("/cameras");
    ctx.runUntilIdle();
    assertThat(left).containsExactly(Duration.ofSeconds(10));
    assertThat(exchange.reply().status()).isEqualTo(204);
  }
}

package dev.emcc.sdk.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.service.ServiceCall;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.ServiceFailure;
import dev.emcc.sdk.service.ServiceResult;
import dev.emcc.sdk.service.ServiceState;
import dev.emcc.sdk.service.Services;
import dev.emcc.sdk.worker.Coalescing;
import dev.emcc.sdk.worker.Overflow;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** SDK 1.14.0 (CR-0067 part 4; ADR-0071 point 10; owner AUG A, SQ1 A, SQ2 A) in the test kit: server services. */
class FakeSdk114ServicesTest {

  static final Path VALID = TestJsonTest.MODEL.resolve("examples/valid/manifest-server-services.json");
  static final Path BY_RULE = TestJsonTest.MODEL.resolve("examples/invalid-by-rule");
  static final Duration TWO_SECONDS = Duration.ofSeconds(2);

  record Result(ServiceResult result) implements Message {}

  record State(ServiceState state) implements Message {}

  record Other(String text) implements Message {}

  record Served(ServiceCall call) implements Message, Coalescing {
    @Override
    public Object coalesceKey() {
      return "heights"; // every call has the same key: a COALESCE_BY_KEY mailbox replaces the waiting one
    }
  }

  private final List<Object> got = new ArrayList<>();
  private final List<ServiceCall> held = new ArrayList<>();
  private Consumer<ServiceCall> onCall = held::add;

  private static JsonObject manifest(Path path) throws Exception {
    return (JsonObject) TestJson.parse(Files.readString(path));
  }

  private static JsonObject heightsDeclaration() throws Exception {
    return ServiceContract.read(VALID, "heights").declaration();
  }

  /** A request box; latitude differs from longitude. */
  private static ServiceData box(int columns) {
    return ServiceData.of(JsonObject.builder()
        .put("west", JsonNumber.of(17.25)).put("south", JsonNumber.of(62.38))
        .put("east", JsonNumber.of(17.30)).put("north", JsonNumber.of(62.40))
        .put("columns", JsonNumber.of(columns)).put("rows", JsonNumber.of(2)).build());
  }

  private static ServiceData heights(int posts, Object spacing) {
    JsonObject json = JsonObject.builder()
        .put("columns", JsonNumber.of(2)).put("rows", JsonNumber.of(2))
        .put("spacingMetres", spacing == null ? JsonNull.INSTANCE : JsonNumber.of((Integer) spacing))
        .put("incomplete", JsonBoolean.FALSE).put("partlyWithoutData", JsonBoolean.FALSE).build();
    return new ServiceData(json, Bytes.of(new byte[posts * 4]));
  }

  private static JsonObject uses(String service, String range) {
    return JsonObject.builder().put("uses", JsonArray.of(JsonObject.builder()
        .put("service", JsonString.of(service)).put("version", JsonString.of(range)).put("reason", JsonString.of("the camera's ground")).build())).build();
  }

  private FakePluginContext asker() {
    return FakePluginContext.builder("fmv").serverServices(uses("terrain.heights", "^1.0.0")).build();
  }

  private WorkerRef<Result> results(FakePluginContext ctx) {
    return ctx.workers().spawn(WorkerSpec.of("ground", Result.class, () -> (m, c) -> got.add(m.result())));
  }

  private WorkerRef<State> states(FakePluginContext ctx) {
    return ctx.workers().spawn(WorkerSpec.of("watch", State.class, () -> (m, c) -> got.add(m.state())));
  }

  private FakePluginContext provider() throws Exception {
    return FakePluginContext.builder("terrain").serverServices(manifest(VALID).getObject("serverServices")).build();
  }

  private WorkerRef<Served> heightsWorker(FakePluginContext ctx, WorkerSpec<Served> spec) {
    return ctx.workers().spawn(spec);
  }

  private WorkerSpec<Served> spec() {
    return WorkerSpec.of("heights", Served.class, () -> (m, c) -> onCall.accept(m.call()));
  }

  // ---------------------------------------------------------------- the contract check

  @Test
  void theContractIsReadFromTheProvidersManifest() throws Exception {
    ServiceContract heights = ServiceContract.read(VALID, "heights");
    assertThat(heights.id()).isEqualTo("terrain.heights");
    assertThat(heights.version()).isEqualTo("1.0.0");
    assertThat(heights.requestBytes()).isZero();
    assertThat(heights.answerBytes()).isEqualTo(4_194_304);
    assertThatThrownBy(() -> ServiceContract.read(VALID, "slopes")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("slopes");
    assertThatThrownBy(() -> ServiceContract.read(BY_RULE.resolve("rule-25-manifest-server-service-remote-ref.json"), "heights"))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("model rule 25");
  }

  @Test
  void theContractChecksTheSchemaAndTheSizes() throws Exception {
    ServiceContract heights = ServiceContract.read(VALID, "heights");
    assertThat(heights.requestProblem(box(2))).isNull();
    assertThat(heights.requestProblem(box(1))).startsWith("/columns:");
    assertThat(heights.requestProblem(ServiceData.of(box(2).json().without("rows")))).contains("rows");
    assertThat(heights.requestProblem(ServiceData.of(box(2).json().with("height", JsonNumber.of(1))))).contains("height");
    assertThat(heights.requestProblem(new ServiceData(box(2).json(), Bytes.of(new byte[1])))).isEqualTo("/: 1 bytes beside the JSON, over requestBytes 0");
    assertThat(heights.answerProblem(heights(4, 10))).isNull();
    assertThat(heights.answerProblem(heights(4, null))).as("a type list: number or null").isNull();
    assertThat(heights.answerProblem(heights(4, 0))).as("exclusiveMinimum 0").startsWith("/spacingMetres:");
    assertThat(heights.answerProblem(heights(1_048_576, 10))).as("exactly answerBytes").isNull();
    assertThat(heights.answerProblem(new ServiceData(heights(4, 10).json(), Bytes.of(new byte[4_194_305])))).contains("over answerBytes 4194304");
    String big = "x".repeat(Services.MAX_JSON_BYTES);
    assertThat(heights.answerProblem(new ServiceData(heights(4, 10).json().with("note", JsonString.of(big)), Bytes.empty()))).startsWith("/: the JSON is");
  }

  // ---------------------------------------------------------------- the plugin's own declaration

  @Test
  void theDeclarationKeepsRule25WithinThePlugin() throws Exception {
    assertThatThrownBy(() -> FakePluginContext.builder("terrain").serverServices(manifest(BY_RULE.resolve("rule-25-manifest-server-service-name-twice.json")).getObject("serverServices")).build())
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("twice");
    assertThatThrownBy(() -> FakePluginContext.builder("terrain").serverServices(manifest(BY_RULE.resolve("rule-25-manifest-server-service-own-use.json")).getObject("serverServices")).build())
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("own");
    assertThatThrownBy(() -> FakePluginContext.builder("terrain").serverServices(manifest(BY_RULE.resolve("rule-25-manifest-server-service-remote-ref.json")).getObject("serverServices")).build())
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("rule 25");
    assertThatThrownBy(() -> FakePluginContext.builder("fmv").serverServices(uses("terrain.heights", "1.x")).build()).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theCallsCheckTheirArguments() {
    var ctx = asker();
    var ground = results(ctx);
    assertThatThrownBy(() -> ctx.services().ask("heights", box(2), TWO_SECONDS, ground, Result::new)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ctx.services().ask("terrain.heights", box(2), Duration.ofSeconds(61), ground, Result::new)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ctx.services().ask("terrain.heights", box(2), Duration.ZERO, ground, Result::new)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ctx.services().watch("emc2.heights", ground, s -> new Result(null))).isInstanceOf(IllegalArgumentException.class);
  }

  // ---------------------------------------------------------------- the asker's side

  @Test
  void anAskIsAnsweredOnceThroughTheTestsProvider() throws Exception {
    var ctx = asker();
    var ground = results(ctx);
    ctx.services().provider("terrain.heights", "1.0.0", heightsDeclaration());
    ctx.services().ask("terrain.heights", box(2), TWO_SECONDS, ground, Result::new);
    assertThat(ctx.outstandingAsks()).isEqualTo(1);
    FakeServices.Call call = ctx.services().calls("terrain.heights").getFirst();
    assertThat(call.request()).isEqualTo(box(2));
    assertThat(call.asker()).isEqualTo("fmv");
    assertThat(call.deadline()).isEqualTo(ctx.clock().plus(TWO_SECONDS));
    assertThat(call.answer(heights(4, 10))).isTrue();
    assertThat(call.answer(heights(4, 10))).as("the first answer counts").isFalse();
    ctx.runUntilIdle();
    assertThat(got).containsExactly(new ServiceResult.Answered(heights(4, 10)));
    assertThat(ctx.outstandingAsks()).isZero();
  }

  @Test
  void aMissingUndeclaredOrWrongVersionProviderFailsAtOnce() throws Exception {
    var ctx = asker();
    var ground = results(ctx);
    ctx.services().ask("terrain.heights", box(2), TWO_SECONDS, ground, Result::new);
    ctx.services().ask("place-names.lookup", box(2), TWO_SECONDS, ground, Result::new);
    ctx.services().provider("terrain.heights", "2.0.0", heightsDeclaration());
    ctx.services().ask("terrain.heights", box(2), TWO_SECONDS, ground, Result::new);
    ctx.services().provider("terrain.heights", "1.4.2", heightsDeclaration());
    ctx.services().stop("terrain.heights");
    ctx.services().ask("terrain.heights", box(2), TWO_SECONDS, ground, Result::new);
    ctx.runUntilIdle();
    assertThat(got).containsExactly(
        new ServiceResult.Failed(ServiceFailure.NO_PROVIDER, "not installed"),
        new ServiceResult.Failed(ServiceFailure.NOT_DECLARED, "not declared in serverServices.uses"),
        new ServiceResult.Failed(ServiceFailure.VERSION, "version 2.0.0 outside ^1.0.0"),
        new ServiceResult.Failed(ServiceFailure.NO_PROVIDER, "not running"));
    assertThat(ctx.services().calls("terrain.heights")).isEmpty();
    assertThat(ctx.outstandingAsks()).isZero();
  }

  @Test
  void anInvalidRequestNeverReachesTheProvider() throws Exception {
    var ctx = asker();
    var ground = results(ctx);
    ctx.services().provider("terrain.heights", "1.0.0", heightsDeclaration());
    ctx.services().ask("terrain.heights", box(1025), TWO_SECONDS, ground, Result::new);
    ctx.runUntilIdle();
    assertThat(got).hasSize(1);
    assertThat(((ServiceResult.Failed) got.getFirst()).reason()).isEqualTo(ServiceFailure.INVALID_REQUEST);
    assertThat(((ServiceResult.Failed) got.getFirst()).detail()).startsWith("/columns:");
    assertThat(ctx.services().calls("terrain.heights")).isEmpty();
  }

  @Test
  void anUnansweredAskTimesOutAndALateAnswerIsDropped() throws Exception {
    var ctx = asker();
    var ground = results(ctx);
    ctx.services().provider("terrain.heights", "1.0.0", heightsDeclaration());
    ctx.services().ask("terrain.heights", box(2), TWO_SECONDS, ground, Result::new);
    ctx.advance(Duration.ofMillis(1_999));
    assertThat(got).isEmpty();
    ctx.advance(Duration.ofMillis(1));
    assertThat(got).containsExactly(new ServiceResult.Failed(ServiceFailure.TIMEOUT, "no answer within PT2S"));
    assertThat(ctx.services().calls("terrain.heights").getFirst().answer(heights(4, 10))).isFalse();
    ctx.runUntilIdle();
    assertThat(got).hasSize(1);
    assertThat(ctx.outstandingAsks()).isZero();
  }

  @Test
  void aRefusalAnInvalidAnswerAndAStopReachTheAsker() throws Exception {
    var ctx = asker();
    var ground = results(ctx);
    ctx.services().provider("terrain.heights", "1.0.0", heightsDeclaration());
    for (int i = 0; i < 3; i++) {
      ctx.services().ask("terrain.heights", box(2), TWO_SECONDS, ground, Result::new);
    }
    List<FakeServices.Call> calls = ctx.services().calls("terrain.heights");
    calls.get(0).refuse("r".repeat(300));
    calls.get(1).answer(new ServiceData(heights(4, 10).json(), Bytes.of(new byte[4_194_305])));
    ctx.services().stop("terrain.heights");
    ctx.runUntilIdle();
    assertThat(got).hasSize(3);
    assertThat(got.get(0)).isEqualTo(new ServiceResult.Failed(ServiceFailure.REFUSED, "r".repeat(256)));
    assertThat(((ServiceResult.Failed) got.get(1)).reason()).isEqualTo(ServiceFailure.INVALID_ANSWER);
    assertThat(got.get(2)).isEqualTo(new ServiceResult.Failed(ServiceFailure.STOPPED, "the provider stopped"));
  }

  @Test
  void busyAtSixtyFourPerServiceAndAtThePluginsCap() throws Exception {
    var ctx = asker();
    var ground = results(ctx);
    ctx.services().provider("terrain.heights", "1.0.0", heightsDeclaration());
    for (int i = 0; i < Services.MAX_OUTSTANDING + 1; i++) {
      ctx.services().ask("terrain.heights", box(2), TWO_SECONDS, ground, Result::new);
    }
    ctx.runUntilIdle();
    assertThat(got).containsExactly(new ServiceResult.Failed(ServiceFailure.BUSY, "64 asks outstanding to terrain.heights"));
    assertThat(ctx.services().calls("terrain.heights")).hasSize(64);

    got.clear();
    var capped = FakePluginContext.builder("fmv").serverServices(uses("terrain.heights", "^1.0.0")).caps(2, 10).build();
    var g = results(capped);
    capped.services().provider("terrain.heights", "1.0.0", heightsDeclaration());
    for (int i = 0; i < 3; i++) {
      capped.services().ask("terrain.heights", box(2), TWO_SECONDS, g, Result::new);
    }
    capped.runUntilIdle();
    assertThat(got).containsExactly(new ServiceResult.Failed(ServiceFailure.BUSY, "too many outstanding asks"));
  }

  @Test
  void aResultIsAlwaysDeliveredWhateverTheOverflowPolicy() {
    var ctx = asker();
    WorkerRef<Message> full = ctx.workers().spawn(WorkerSpec.of("full", Message.class, () -> (m, c) -> got.add(m)).mailbox(1, Overflow.dropNewest()));
    full.send(new Other("fills the mailbox"));
    ctx.services().ask("terrain.heights", box(2), TWO_SECONDS, full, Result::new);
    ctx.runUntilIdle();
    assertThat(got).containsExactly(new Other("fills the mailbox"), new Result(new ServiceResult.Failed(ServiceFailure.NO_PROVIDER, "not installed")));
  }

  @Test
  void watchGivesTheStateAtOnceThenTheNewestChange() throws Exception {
    var ctx = asker();
    var watch = states(ctx);
    var cancel = ctx.services().watch("terrain.heights", watch, State::new);
    ctx.runUntilIdle();
    assertThat(got).containsExactly(new ServiceState.Down("terrain.heights", ServiceFailure.NO_PROVIDER, "not installed"));
    ctx.services().provider("terrain.heights", "1.0.0", heightsDeclaration());
    ctx.runUntilIdle();
    ctx.services().stop("terrain.heights");
    ctx.services().start("terrain.heights");
    ctx.services().provider("terrain.heights", "2.1.0", heightsDeclaration());
    ctx.runUntilIdle();
    assertThat(got).containsExactly(
        new ServiceState.Down("terrain.heights", ServiceFailure.NO_PROVIDER, "not installed"),
        new ServiceState.Up("terrain.heights", "1.0.0"),
        new ServiceState.Down("terrain.heights", ServiceFailure.VERSION, "version 2.1.0 outside ^1.0.0"));
    ctx.services().provider("terrain.heights", "1.0.0", heightsDeclaration());
    ctx.services().remove("terrain.heights");
    ctx.runUntilIdle();
    assertThat(got.getLast()).as("the newest state, not the one between").isEqualTo(new ServiceState.Down("terrain.heights", ServiceFailure.NO_PROVIDER, "not installed"));
    assertThat(got).hasSize(4);
    cancel.cancel();
    ctx.services().provider("terrain.heights", "1.0.0", heightsDeclaration());
    ctx.runUntilIdle();
    assertThat(got).hasSize(4);
    ctx.services().watch("place-names.lookup", watch, State::new);
    ctx.runUntilIdle();
    assertThat(got.getLast()).isEqualTo(new ServiceState.Down("place-names.lookup", ServiceFailure.NOT_DECLARED, "not declared in serverServices.uses"));
  }

  // ---------------------------------------------------------------- the provider's side

  @Test
  void aServedServiceGetsEachCallWithItsDeadlineAndAnswersOnce() throws Exception {
    var ctx = provider();
    var worker = heightsWorker(ctx, spec());
    FakeServices.Asked before = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    assertThat(before.result()).isEqualTo(new ServiceResult.Failed(ServiceFailure.NO_PROVIDER, "not running"));
    assertThat(ctx.services().ask("other.heights", box(2), TWO_SECONDS).result()).isEqualTo(new ServiceResult.Failed(ServiceFailure.NO_PROVIDER, "not installed"));
    ctx.services().serve("heights", worker, Served::new);
    assertThat(ctx.services().serving("heights")).isTrue();
    onCall = call -> call.reply().reply(heights(4, 10));
    FakeServices.Asked asked = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    assertThat(asked.result()).isNull();
    ctx.runUntilIdle();
    assertThat(asked.result()).isEqualTo(new ServiceResult.Answered(heights(4, 10)));

    onCall = held::add;
    ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    ctx.runUntilIdle();
    ServiceCall call = held.getFirst();
    assertThat(call.service()).isEqualTo("terrain.heights");
    assertThat(call.asker()).isEqualTo(FakeServices.TEST_ASKER);
    assertThat(call.deadline()).isEqualTo(ctx.clock().plus(TWO_SECONDS));
    assertThat(call.request()).isEqualTo(box(2));
  }

  @Test
  void serveTakesOnlyADeclaredNameOnce() throws Exception {
    var ctx = provider();
    var worker = heightsWorker(ctx, spec());
    assertThatThrownBy(() -> ctx.services().serve("slopes", worker, Served::new)).isInstanceOf(IllegalArgumentException.class);
    ctx.services().serve("heights", worker, Served::new);
    assertThatThrownBy(() -> ctx.services().serve("heights", worker, Served::new)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("already");
  }

  @Test
  void theProvidersAnswerIsCheckedAndLoggedAtMostOnceAMinute() throws Exception {
    var ctx = provider();
    ctx.services().serve("heights", heightsWorker(ctx, spec()), Served::new);
    onCall = call -> call.reply().reply(heights(4, 0));
    FakeServices.Asked first = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    FakeServices.Asked second = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    ctx.runUntilIdle();
    assertThat(((ServiceResult.Failed) first.result()).reason()).isEqualTo(ServiceFailure.INVALID_ANSWER);
    assertThat(((ServiceResult.Failed) second.result()).detail()).startsWith("/spacingMetres:");
    assertThat(ctx.services().invalidAnswers("heights")).isEqualTo(2);
    assertThat(ctx.logEntries().stream().filter(e -> e.message().contains("breaks its declaration"))).hasSize(1);
    ctx.advance(Duration.ofMinutes(1));
    ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    ctx.runUntilIdle();
    assertThat(ctx.logEntries().stream().filter(e -> e.message().contains("breaks its declaration"))).hasSize(2);
  }

  @Test
  void aRefusalATimeoutAndALateAnswer() throws Exception {
    var ctx = provider();
    ctx.services().serve("heights", heightsWorker(ctx, spec()), Served::new);
    onCall = call -> call.reply().fail("outside the data");
    FakeServices.Asked refused = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    ctx.runUntilIdle();
    assertThat(refused.result()).isEqualTo(new ServiceResult.Failed(ServiceFailure.REFUSED, "outside the data"));
    onCall = held::add;
    FakeServices.Asked slow = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    ctx.advance(TWO_SECONDS);
    assertThat(slow.result()).isEqualTo(new ServiceResult.Failed(ServiceFailure.TIMEOUT, "no answer within PT2S"));
    held.getFirst().reply().reply(heights(4, 10));
    assertThat(slow.result()).isInstanceOf(ServiceResult.Failed.class);
    assertThat(ctx.services().lateAnswers("heights")).isEqualTo(1);
  }

  @Test
  void anInvalidRequestNeverReachesTheServingWorker() throws Exception {
    var ctx = provider();
    ctx.services().serve("heights", heightsWorker(ctx, spec()), Served::new);
    FakeServices.Asked asked = ctx.services().ask("terrain.heights", box(0), TWO_SECONDS);
    ctx.runUntilIdle();
    assertThat(((ServiceResult.Failed) asked.result()).reason()).isEqualTo(ServiceFailure.INVALID_REQUEST);
    assertThat(held).isEmpty();
  }

  @Test
  void aRestartStopsTheCallsTheOldHandlerHeldAndTheServiceStaysUp() throws Exception {
    var ctx = provider();
    var worker = heightsWorker(ctx, spec().restartable(true));
    ctx.services().serve("heights", worker, Served::new);
    FakeServices.Asked asked = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    ctx.runUntilIdle();
    assertThat(held).hasSize(1);
    ctx.restart(worker);
    assertThat(asked.result()).isEqualTo(new ServiceResult.Failed(ServiceFailure.STOPPED, "the provider's worker restarted"));
    assertThat(ctx.services().serving("heights")).isTrue();
    held.getFirst().reply().reply(heights(4, 10));
    assertThat(ctx.services().lateAnswers("heights")).isEqualTo(1);
    onCall = call -> call.reply().reply(heights(4, 10));
    FakeServices.Asked again = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    ctx.runUntilIdle();
    assertThat(again.result()).isInstanceOf(ServiceResult.Answered.class);
  }

  @Test
  void cancellingOrAStoppedWorkerTakesTheServiceDown() throws Exception {
    var ctx = provider();
    var worker = heightsWorker(ctx, spec());
    var serving = ctx.services().serve("heights", worker, Served::new);
    FakeServices.Asked open = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    ctx.runUntilIdle();
    serving.cancel();
    assertThat(open.result()).isEqualTo(new ServiceResult.Failed(ServiceFailure.STOPPED, "the provider cancelled its serve"));
    assertThat(ctx.services().ask("terrain.heights", box(2), TWO_SECONDS).result()).isEqualTo(new ServiceResult.Failed(ServiceFailure.NO_PROVIDER, "not running"));

    ctx.services().serve("heights", worker, Served::new);
    FakeServices.Asked queued = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    ctx.stop(worker);
    assertThat(queued.result()).as("STOPPED, not BUSY, for a call still in the mailbox").isEqualTo(new ServiceResult.Failed(ServiceFailure.STOPPED, "the provider's worker stopped"));
    assertThat(ctx.services().serving("heights")).isFalse();
    assertThatThrownBy(() -> ctx.services().serve("heights", worker, Served::new)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aCallTheMailboxDropsOrReplacesIsBusy() throws Exception {
    var ctx = provider();
    ctx.services().serve("heights", heightsWorker(ctx, spec().mailbox(1, Overflow.dropNewest())), Served::new);
    FakeServices.Asked kept = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    FakeServices.Asked dropped = ctx.services().ask("terrain.heights", box(2), TWO_SECONDS);
    assertThat(((ServiceResult.Failed) dropped.result()).reason()).isEqualTo(ServiceFailure.BUSY);
    assertThat(kept.result()).isNull();

    var coalescing = provider();
    coalescing.services().serve("heights", heightsWorker(coalescing, spec().mailbox(8, Overflow.coalesceByKey())), Served::new);
    FakeServices.Asked replaced = coalescing.services().ask("terrain.heights", box(2), TWO_SECONDS);
    FakeServices.Asked newer = coalescing.services().ask("terrain.heights", box(3), TWO_SECONDS);
    assertThat(replaced.result()).isEqualTo(new ServiceResult.Failed(ServiceFailure.BUSY, "the provider's mailbox dropped the call"));
    assertThat(newer.result()).isNull();
  }

  @Test
  void busyAtSixtyFourOpenCallsToTheOwnService() throws Exception {
    var ctx = provider();
    ctx.services().serve("heights", heightsWorker(ctx, spec()), Served::new);
    for (int i = 0; i < Services.MAX_OUTSTANDING; i++) {
      assertThat(ctx.services().ask("terrain.heights", box(2), TWO_SECONDS).result()).isNull();
    }
    assertThat(ctx.services().ask("terrain.heights", box(2), TWO_SECONDS).result())
        .isEqualTo(new ServiceResult.Failed(ServiceFailure.BUSY, "64 asks outstanding to terrain.heights"));
  }

  @Test
  void computeTasksMayNotUseTheServices() {
    assertThat(PluginRules.SDK_SERVICES).contains("dev.emcc.sdk.service.Services");
  }
}

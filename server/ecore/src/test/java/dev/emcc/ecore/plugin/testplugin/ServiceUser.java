package dev.emcc.ecore.plugin.testplugin;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.http.Endpoint;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.http.Headers;
import dev.emcc.sdk.http.HttpReply;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.service.ServiceCall;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.ServiceResult;
import dev.emcc.sdk.service.ServiceState;
import dev.emcc.sdk.worker.Handler;
import dev.emcc.sdk.worker.WorkerContext;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.time.Duration;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * SDK 1.14.0 (CR-0067): the test plugin's server services through real manifests. Mode {@code serve}: it serves {@code
 * heights}, answering a request of {@code n} points with {@code n} heights (refusing {@code n} = 0, and never answering
 * {@code n} = 9, so the asker meets its timeout). Mode {@code ask}: {@code GET /ask/{n}} asks {@link #SERVICE} for {@code n}
 * points and answers with the result as text; {@code GET /state} answers the last state its watch got.
 */
final class ServiceUser {

  /** The provider's service: the provider's plugin id must be {@code provider}. */
  static final String SERVICE = "provider.heights";

  private ServiceUser() {}

  static void serve(PluginContext ctx) {
    WorkerRef<ServiceCall> heights = ctx.workers().spawn(WorkerSpec.of("heights", ServiceCall.class, () -> (call, c) -> {
      int n = (int) call.request().json().getNumber("points").longValueExact();
      if (n == 0) {
        call.reply().fail("no points asked");
      } else if (n != 9) {
        call.reply().reply(ServiceData.of(JsonObject.of(Map.of("heights",
            JsonArray.of(IntStream.range(0, n).mapToObj(i -> (JsonValue) JsonNumber.of(100 + i)).toArray(JsonValue[]::new))))));
      }
    }));
    ctx.services().serve("heights", heights, call -> call);
  }

  sealed interface Step extends Message {
    record Ask(EndpointRequest request) implements Step {}

    record Got(EndpointRequest request, ServiceResult result) implements Step {}

    record Watched(ServiceState state) implements Step {}
  }

  static void ask(PluginContext ctx) {
    WorkerRef<Step> asker = ctx.workers().spawn(WorkerSpec.of("asker", Step.class, () -> new Asker(ctx)));
    ctx.endpoints().register(Endpoint.get("/ask/{n}"), asker, Step.Ask::new);
    ctx.endpoints().register(Endpoint.get("/state"), asker, Step.Ask::new);
    ctx.services().watch(SERVICE, asker, Step.Watched::new);
  }

  private static final class Asker implements Handler<Step> {
    private final PluginContext plugin;
    private String state = "none";

    Asker(PluginContext plugin) {
      this.plugin = plugin;
    }

    @Override
    public void handle(Step step, WorkerContext<Step> ctx) {
      switch (step) {
        case Step.Ask a when a.request().path().endsWith("/state") -> text(a.request(), state);
        case Step.Ask a -> {
          int n = Integer.parseInt(a.request().pathParameter("n"));
          plugin.services().ask(SERVICE, ServiceData.of(JsonObject.of(Map.of("points", JsonNumber.of(n)))),
              Duration.ofMillis(500), ctx.self(), result -> new Step.Got(a.request(), result));
        }
        case Step.Got g -> text(g.request(), switch (g.result()) {
          case ServiceResult.Answered answered -> "answered " + answered.answer().json();
          case ServiceResult.Failed failed -> failed.reason() + ": " + failed.detail();
        });
        case Step.Watched w -> state = switch (w.state()) {
          case ServiceState.Up up -> "up " + up.version();
          case ServiceState.Down down -> down.reason() + ": " + down.detail();
        };
      }
    }
  }

  private static void text(EndpointRequest request, String text) {
    request.response().respond(HttpReply.of(200, Headers.of("Content-Type", "text/plain"), Bytes.utf8(text)));
  }
}

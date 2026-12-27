package dev.emcc.ecore.plugin;

import dev.emcc.ecore.runtime.Owner;
import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.service.ServiceCall;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.ServiceFailure;
import dev.emcc.sdk.service.ServiceResult;
import dev.emcc.sdk.service.ServiceState;
import dev.emcc.sdk.service.Services;
import dev.emcc.sdk.worker.HandleId;
import dev.emcc.sdk.worker.ReplyTo;
import dev.emcc.sdk.worker.WorkerRef;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;

/**
 * One plugin's {@code PluginContext.services()} (SDK 1.14.0, CR-0067 parts 2 and 3; ADR-0071): the SDK's {@link Services}
 * over ECore's {@link ServiceHub}, whose types it maps one to one. The arguments are checked with the SDK's own {@code
 * Services.checkName}, {@code checkId} and {@code checkTimeout}, so ECore and the test kit's {@code FakeServices} throw
 * alike. The plugin's serves, watches and asks end when it stops ({@link ServiceHub#release}).
 */
final class PluginServices implements Services {

  private final String plugin;
  private final Owner owner;
  private final ServiceHub hub;

  PluginServices(String plugin, Owner owner, ServiceHub hub) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    this.owner = Objects.requireNonNull(owner, "owner");
    this.hub = Objects.requireNonNull(hub, "hub");
  }

  @Override
  public <M extends Message> Cancellable serve(String name, WorkerRef<M> worker, Function<ServiceCall, ? extends M> toMessage) {
    Services.checkName(name);
    Objects.requireNonNull(worker, "worker");
    Objects.requireNonNull(toMessage, "toMessage");
    dev.emcc.ecore.runtime.Cancellable c = hub.serve(plugin, name, PluginWorkers.handleOf(worker),
        call -> toMessage.apply(new ServiceCall(call.service(), call.asker(), sdk(call.request()), call.deadline(),
            reply(call.service(), call.reply()))));
    return c::cancel;
  }

  @Override
  public <M extends Message> void ask(String service, ServiceData request, Duration timeout, WorkerRef<M> target,
      Function<ServiceResult, ? extends M> toMessage) {
    Services.checkId(service);
    Objects.requireNonNull(request, "request");
    Services.checkTimeout(timeout);
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(toMessage, "toMessage");
    hub.ask(plugin, owner, service, new ServiceHub.Data(request.json(), request.bytes()), timeout, PluginWorkers.handleOf(target),
        result -> toMessage.apply(sdk(result)));
  }

  @Override
  public <M extends Message> Cancellable watch(String service, WorkerRef<M> target, Function<ServiceState, ? extends M> toMessage) {
    Services.checkId(service);
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(toMessage, "toMessage");
    dev.emcc.ecore.runtime.Cancellable c = hub.watch(plugin, service, PluginWorkers.handleOf(target), state -> toMessage.apply(sdk(state)));
    return c::cancel;
  }

  private static ServiceData sdk(ServiceHub.Data data) {
    return new ServiceData(data.json(), data.bytes());
  }

  private static ReplyTo<ServiceData> reply(String service, ServiceHub.Reply reply) {
    return new Reply(new HandleId(service + "#" + reply.id()), reply);
  }

  /** A call's {@code ReplyTo}: equal by its {@code id()}, as the SDK's {@code ReplyTo} says. */
  record Reply(HandleId id, ServiceHub.Reply hub) implements ReplyTo<ServiceData> {
    @Override
    public void reply(ServiceData value) {
      Objects.requireNonNull(value, "value");
      hub.reply(new ServiceHub.Data(value.json(), value.bytes()));
    }

    @Override
    public void fail(String reason) {
      hub.fail(Objects.requireNonNull(reason, "reason"));
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof Reply r && r.id.equals(id);
    }

    @Override
    public int hashCode() {
      return id.hashCode();
    }
  }
  static ServiceResult sdk(ServiceHub.Result result) {
    return switch (result) {
      case ServiceHub.Result.Answered a -> new ServiceResult.Answered(sdk(a.answer()));
      case ServiceHub.Result.Failed f -> new ServiceResult.Failed(sdk(f.reason()), f.detail());
    };
  }

  static ServiceState sdk(ServiceHub.State state) {
    return switch (state) {
      case ServiceHub.State.Up u -> new ServiceState.Up(u.service(), u.version());
      case ServiceHub.State.Down d -> new ServiceState.Down(d.service(), sdk(d.reason()), d.detail());
    };
  }

  /** The same reasons, the same names (CR-0067 part 3). */
  static ServiceFailure sdk(ServiceHub.Failure failure) {
    return ServiceFailure.valueOf(failure.name());
  }
}

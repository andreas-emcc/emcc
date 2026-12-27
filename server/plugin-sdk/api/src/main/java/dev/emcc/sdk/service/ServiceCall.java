package dev.emcc.sdk.service;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.worker.ReplyTo;
import java.time.Instant;
import java.util.Objects;

/**
 * SDK 1.14.0 (CR-0067 part 2; ADR-0071 point 6): one call of a served service, as the provider's
 * worker gets it (through the {@code toMessage} of {@link Services#serve}).
 *
 * <p><b>Answer once</b> through {@link #reply()}: {@code reply(answer)} answers, and {@code
 * fail(reason)} refuses with a short reason in English, which reaches the asker as {@link
 * ServiceFailure#REFUSED}, cut to {@link Services#MAX_REASON} characters. The first answer counts;
 * a later one, or one past the {@link #deadline()}, is dropped, and ECore counts it as slow. Heavy
 * work goes to a compute task, which posts its result back to this worker; the worker answers.
 *
 * <pre>{@code
 * case HeightsMsg.Call(ServiceCall call) -> {
 *   Duration left = Duration.between(clock.instant(), call.deadline());   // clock: an InstantSource
 *   call.reply().reply(new ServiceData(header, Bytes.of(posts)));
 * }
 * }</pre>
 *
 * <p>Plugins do not build calls; ECore and the test kit do.
 *
 * @param service the service's full id, {@code <plugin-id>.<name>}
 * @param asker the asking plugin's id, for the provider's log and counts. A call carries no user
 *     (ADR-0071 point 8): a provider grants nothing it would refuse a user at its endpoints
 * @param request the request, already checked by ECore
 * @param deadline the ask's time plus its timeout, on ECore's clock (the JVM's system clock; the
 *     test kit's {@code ctx::clock} in tests), as {@code EndpointRequest.deadline()}. Give any ask
 *     of your own the time left
 * @param reply where the answer goes
 */
public record ServiceCall(String service, String asker, ServiceData request, Instant deadline, ReplyTo<ServiceData> reply) implements Message {

  public ServiceCall {
    Services.checkId(service);
    Objects.requireNonNull(asker, "asker");
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(deadline, "deadline");
    Objects.requireNonNull(reply, "reply");
  }
}

package dev.emcc.sdk.service;

import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.worker.WorkerRef;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;

/**
 * SDK 1.14.0 (CR-0067 part 2; ADR-0071): the plugin's server services, from {@code
 * PluginContext.services()}. Called from the plugin's workers; not from connection or compute
 * tasks (a compute task posts its result to a worker, which answers).
 *
 * <p><b>Declared first.</b> A plugin serves only a {@code name} in its own manifest's {@code
 * serverServices.provides}, and asks only a {@code service} in its {@code serverServices.uses}
 * (else {@link ServiceFailure#NOT_DECLARED}). A use is soft: the plugin loads and starts without
 * the provider, and its asks fail until the provider serves. A plugin that provides or uses a
 * service declares {@code sdkVersion} {@code ^1.14.0}.
 *
 * <p><b>Every ask has one result.</b> Exactly one {@link ServiceResult} reaches the ask's target,
 * always delivered as an ask's answer is, whatever the target's overflow policy. ECore checks the
 * request before the provider sees it and the answer before the asker does, and sets the deadline.
 * No one waits on another plugin (ADR-0004).
 *
 * <pre>{@code
 * // the provider: its worker gets each call and answers once
 * context.services().serve("heights", heightsWorker, HeightsMsg.Call::new);
 * case HeightsMsg.Call(ServiceCall call) -> call.reply().reply(answerFor(call.request()));
 *
 * // an asker
 * context.services().watch("terrain.heights", self, GroundMsg.TerrainState::new);
 * context.services().ask("terrain.heights", ServiceData.of(box), Duration.ofSeconds(2), self, GroundMsg.Heights::new);
 * case GroundMsg.Heights(ServiceResult.Answered a) -> ground.take(a.answer());
 * case GroundMsg.Heights(ServiceResult.Failed f) -> ground.flat(f.reason());
 * }</pre>
 */
public interface Services {

  /** The shortest timeout of an ask (1 ms). */
  Duration MIN_TIMEOUT = Duration.ofMillis(1);

  /** The longest timeout of an ask (60 s), the endpoints' cap. */
  Duration MAX_TIMEOUT = Duration.ofSeconds(60);

  /** The most bytes of a request's or an answer's JSON, as compact UTF-8 (64 KiB). */
  int MAX_JSON_BYTES = 65_536;

  /** The most asks outstanding from one asker to one service; the next is {@link ServiceFailure#BUSY}. */
  int MAX_OUTSTANDING = 64;

  /** The most {@code requestBytes} a service may declare (4 MiB). */
  int MAX_REQUEST_BYTES = 4 * 1024 * 1024;

  /** The most {@code answerBytes} a service may declare (16 MiB). */
  int MAX_ANSWER_BYTES = 16 * 1024 * 1024;

  /** The most services one plugin provides. */
  int MAX_PROVIDED = 16;

  /** The most services one plugin uses. */
  int MAX_USED = 32;

  /** The most characters of a refusal's reason, a failure's detail or a state's detail; longer ones are cut. */
  int MAX_REASON = 256;

  /**
   * Serves {@code name}, one of the plugin's own {@code serverServices.provides}: the service is up
   * from this call on, and {@code worker} gets each call as {@code toMessage}'s message (plugin
   * code: pure and non-blocking; ECore never runs it in the asker's worker).
   *
   * <ul>
   *   <li>{@link Cancellable#cancel()} takes the service down. Calls outstanding at the provider
   *       then get {@link ServiceFailure#STOPPED}, and later answers to them are dropped. The
   *       service is also down when the plugin stops or {@code worker} stops for good.
   *   <li>If {@code worker} restarts ({@code WorkerSpec.restartable}), the calls it held get {@link
   *       ServiceFailure#STOPPED} at once and the service stays up: a new handler cannot answer its
   *       old instance's calls (owner SQ2 A).
   *   <li>A call the worker's mailbox refuses, drops or replaces is {@link ServiceFailure#BUSY} to
   *       its asker.
   * </ul>
   *
   * @throws IllegalArgumentException if {@code name} is not in the plugin's {@code provides}, or is
   *     served already: a bug, not a state
   */
  <M extends Message> Cancellable serve(String name, WorkerRef<M> worker, Function<ServiceCall, ? extends M> toMessage);

  /**
   * Asks {@code service} (its full id, e.g. {@code terrain.heights}) with {@code request}. Exactly
   * one {@link ServiceResult} reaches {@code target} through {@code toMessage}, always delivered: the
   * answer, or a {@link ServiceResult.Failed} with its {@link ServiceFailure}. The ask counts among
   * the plugin's outstanding asks (CR-0005) until its result is delivered.
   *
   * @param timeout from {@link #MIN_TIMEOUT} to {@link #MAX_TIMEOUT}; the call's deadline is the
   *     ask's time plus it
   * @throws IllegalArgumentException if {@code service} is not a well-formed id ({@link #checkId})
   *     or {@code timeout} is outside its range ({@link #checkTimeout})
   */
  <M extends Message> void ask(String service, ServiceData request, Duration timeout, WorkerRef<M> target, Function<ServiceResult, ? extends M> toMessage);

  /**
   * Delivers {@code service}'s state at once, then each change, until {@link Cancellable#cancel()},
   * so an asker never polls. A state is always delivered, whatever the overflow policy; if several
   * changes come while one waits in the mailbox, only the newest is kept, so the asker always ends
   * with the current state.
   *
   * @throws IllegalArgumentException if {@code service} is not a well-formed id ({@link #checkId})
   */
  <M extends Message> Cancellable watch(String service, WorkerRef<M> target, Function<ServiceState, ? extends M> toMessage);

  /**
   * Checks a service's name, as the manifest's {@code $defs/serverService} does: lowercase letters
   * and digits, words joined by single hyphens, at most 64 characters, e.g. {@code heights}.
   *
   * @return {@code name}
   * @throws IllegalArgumentException if it is not a name
   */
  static String checkName(String name) {
    Objects.requireNonNull(name, "name");
    if (name.length() > 64 || !name.matches("[a-z][a-z0-9]*(-[a-z0-9]+)*")) {
      throw new IllegalArgumentException("not a server service name: " + name);
    }
    return name;
  }

  /**
   * Checks a service's id, as the manifest's {@code $defs/serverServiceId} does: a plugin id, one
   * dot and a name, e.g. {@code terrain.heights}; never {@code emc2.<name>}.
   *
   * @return {@code service}
   * @throws IllegalArgumentException if it is not an id
   */
  static String checkId(String service) {
    Objects.requireNonNull(service, "service");
    int dot = service.indexOf('.');
    boolean ok = dot > 0
        && dot <= 64
        && service.length() - dot - 1 <= 64
        && service.matches("[a-z][a-z0-9]*(-[a-z0-9]+)*\\.[a-z][a-z0-9]*(-[a-z0-9]+)*")
        && !service.startsWith("emc2.");
    if (!ok) {
      throw new IllegalArgumentException("not a server service id (<plugin-id>.<name>): " + service);
    }
    return service;
  }

  /**
   * Checks an ask's timeout: from {@link #MIN_TIMEOUT} to {@link #MAX_TIMEOUT}.
   *
   * @return {@code timeout}
   * @throws IllegalArgumentException if it is outside that range
   */
  static Duration checkTimeout(Duration timeout) {
    Objects.requireNonNull(timeout, "timeout");
    if (timeout.compareTo(MIN_TIMEOUT) < 0 || timeout.compareTo(MAX_TIMEOUT) > 0) {
      throw new IllegalArgumentException("a service ask's timeout is 1 ms to 60 s: " + timeout);
    }
    return timeout;
  }

  /** {@code text}, cut to {@link #MAX_REASON} characters (never inside a surrogate pair). */
  static String cut(String text) {
    if (text.length() <= MAX_REASON) {
      return text;
    }
    int end = Character.isHighSurrogate(text.charAt(MAX_REASON - 1)) ? MAX_REASON - 1 : MAX_REASON;
    return text.substring(0, end);
  }
}

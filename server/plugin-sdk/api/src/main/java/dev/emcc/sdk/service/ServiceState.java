package dev.emcc.sdk.service;

import java.util.Objects;

/**
 * SDK 1.14.0 (CR-0067 part 2; ADR-0071 point 6): whether a service an asker uses is up, as {@link
 * Services#watch} delivers it.
 *
 * <pre>{@code
 * switch (state) {
 *   case ServiceState.Up up -> askForGround();
 *   case ServiceState.Down down -> status.degraded(down.service() + ": " + down.detail());
 * }
 * }</pre>
 */
public sealed interface ServiceState {

  /** The service's id. */
  String service();

  /**
   * Up: the provider serves it, in {@code version}, which is in the asker's range.
   *
   * @param service the service's id
   * @param version the provider's declared version
   */
  record Up(String service, String version) implements ServiceState {
    public Up {
      Services.checkId(service);
      Objects.requireNonNull(version, "version");
    }
  }

  /**
   * Down, for {@code reason}: {@link ServiceFailure#NO_PROVIDER}, {@link ServiceFailure#VERSION} or
   * {@link ServiceFailure#NOT_DECLARED}, with the asker's status words as {@code detail}, e.g.
   * {@code not installed}, {@code not running} or {@code version 2.0.0 outside ^1.0.0}.
   *
   * @param service the service's id
   * @param reason why it is down
   * @param detail short English; at most {@link Services#MAX_REASON} characters, a longer one is cut
   */
  record Down(String service, ServiceFailure reason, String detail) implements ServiceState {
    public Down {
      Services.checkId(service);
      Objects.requireNonNull(reason, "reason");
      if (reason != ServiceFailure.NO_PROVIDER && reason != ServiceFailure.VERSION && reason != ServiceFailure.NOT_DECLARED) {
        throw new IllegalArgumentException("a service is down for NO_PROVIDER, VERSION or NOT_DECLARED, not " + reason);
      }
      detail = Services.cut(Objects.requireNonNull(detail, "detail"));
    }
  }
}

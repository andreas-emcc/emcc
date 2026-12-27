package dev.emcc.sdk.service;

/**
 * SDK 1.14.0 (CR-0067 part 3; ADR-0071 point 7): why an ask has no answer, in ADR-0071 point 7's
 * order. <b>Switch over it with a {@code default}</b>: a later version may add a reason, last, as
 * with {@code ChangeRejection.Code}.
 *
 * <pre>{@code
 * case ServiceResult.Failed f -> switch (f.reason()) {
 *   case TIMEOUT, BUSY -> retryLater();
 *   case NO_PROVIDER, STOPPED -> useFallback();
 *   default -> log.warn("terrain.heights: {} ({})", f.reason(), f.detail());
 * };
 * }</pre>
 */
public enum ServiceFailure {
  /** Not installed, left out, not started, stopped, or not serving. Delivered at once. */
  NO_PROVIDER,
  /**
   * The provider stopped, cancelled its {@code serve}, or its worker restarted, while the ask was
   * outstanding. Delivered at once.
   */
  STOPPED,
  /** No answer by the deadline. A later answer is dropped, and ECore counts the provider as slow. */
  TIMEOUT,
  /**
   * Over {@link Services#MAX_OUTSTANDING} from this asker to this service; the plugin's cap of
   * outstanding asks (CR-0005); or the provider's mailbox refused, dropped or replaced the call
   * (overflow, {@code DROP_OLDEST}, {@code COALESCE_BY_KEY}). Never a silent {@link #TIMEOUT}.
   * Delivered at once, or when the call is dropped.
   */
  BUSY,
  /**
   * The request breaks the provider's schema, {@link Services#MAX_JSON_BYTES} or {@code
   * requestBytes}. The provider never sees it. Delivered at once.
   */
  INVALID_REQUEST,
  /**
   * The provider's answer breaks its schema, {@link Services#MAX_JSON_BYTES} or {@code
   * answerBytes}. The provider's log gets the problem, at most once a minute per service, and the
   * Monitor counts it. Delivered when answered.
   */
  INVALID_ANSWER,
  /** The asker's manifest does not list the use in {@code serverServices.uses}. Delivered at once. */
  NOT_DECLARED,
  /** The provider's version is outside the asker's range. Delivered at once. */
  VERSION,
  /** The provider refused the call; the detail is its reason. Delivered when refused. */
  REFUSED
}

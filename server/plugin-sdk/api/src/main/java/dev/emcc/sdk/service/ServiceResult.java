package dev.emcc.sdk.service;

import java.util.Objects;

/**
 * SDK 1.14.0 (CR-0067 part 2): the single result of an ask, always delivered to its target.
 *
 * <pre>{@code
 * switch (result) {
 *   case ServiceResult.Answered a -> useHeights(a.answer());
 *   case ServiceResult.Failed f -> status.degraded("terrain.heights: " + f.reason() + " (" + f.detail() + ")");
 * }
 * }</pre>
 */
public sealed interface ServiceResult {

  /** The provider's answer, checked by ECore against the provider's {@code answer} schema and size. */
  record Answered(ServiceData answer) implements ServiceResult {
    public Answered {
      Objects.requireNonNull(answer, "answer");
    }
  }

  /**
   * No answer, for {@code reason}.
   *
   * @param reason why
   * @param detail short English, e.g. the first schema problem as {@code <JSON pointer>: <problem>},
   *     or the provider's refusal; at most {@link Services#MAX_REASON} characters, a longer one is cut
   */
  record Failed(ServiceFailure reason, String detail) implements ServiceResult {
    public Failed {
      Objects.requireNonNull(reason, "reason");
      detail = Services.cut(Objects.requireNonNull(detail, "detail"));
    }
  }
}

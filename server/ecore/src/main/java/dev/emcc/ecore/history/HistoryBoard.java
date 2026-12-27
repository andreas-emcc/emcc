package dev.emcc.ecore.history;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thinning's last {@link HistoryStatus}, for the Monitor (ADR-0073 point 11). The history worker
 * sets it; anyone may read it at any time without asking the worker. No lock: one immutable value,
 * published atomically, as {@code PictureHealthBoard}.
 */
public final class HistoryBoard {

  private final AtomicReference<HistoryStatus> current;

  public HistoryBoard(HistoryStatus initial) {
    current = new AtomicReference<>(Objects.requireNonNull(initial, "initial"));
  }

  public HistoryStatus current() {
    return current.get();
  }

  /** Called by the history worker only. */
  void set(HistoryStatus status) {
    current.set(Objects.requireNonNull(status, "status"));
  }
}
